#include "sui/dsp_chain.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include <rnnoise.h>
#include <modules/audio_processing/include/audio_processing.h>

namespace sui {
namespace {

constexpr float kInt16ToFloat = 1.0f / 32768.0f;
constexpr float kFloatToInt16 = 32768.0f;

std::int16_t toInt16(float value) noexcept {
    if (value > 32767.0f) return 32767;
    if (value < -32768.0f) return -32768;
    return static_cast<std::int16_t>(std::lround(value));
}

/// Returns null when a stage cannot start; the caller treats it as off.
webrtc::AudioProcessing* makeApm(const webrtc::AudioProcessing::Config& config) noexcept {
    webrtc::AudioProcessing* apm = webrtc::AudioProcessingBuilder().Create();
    if (apm == nullptr) return nullptr;
    apm->ApplyConfig(config);
    if (apm->Initialize() != 0) {
        apm->Release();
        return nullptr;
    }
    return apm;
}

} // namespace

DspChain::DspChain() {
    active_ = sanitize(DspTuning{});
    requested_ = active_;
    buildStages(active_);
}

DspChain::~DspChain() { releaseStages(); }

void DspChain::setTuning(const DspTuning& tuning) {
    const DspTuning clean = sanitize(tuning);
    std::lock_guard<std::mutex> lock(mutex_);
    requested_ = clean;
    tuningDirty_ = true;
}

void DspChain::applyPendingTuning() noexcept {
    DspTuning next;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!tuningDirty_ && !resetRequested_) return;
        next = requested_;
        tuningDirty_ = false;
        resetRequested_ = false;
    }

    // Rebuild on the worker thread between frames.
    releaseStages();
    active_ = next;
    gateGain_ = 1.0f;
    lastVad_ = 0.0f;
    buildStages(active_);
}

bool DspChain::buildStages(const DspTuning& tuning) noexcept {
    if (tuning.rawBypass) {
        return true;
    }

    {
        webrtc::AudioProcessing::Config config;
        config.pipeline.maximum_internal_processing_rate = kSampleRate;
        config.high_pass_filter.enabled = true;
        config.echo_canceller.enabled = tuning.echoCancellation;
        config.echo_canceller.mobile_mode = false;
        captureApm_ = makeApm(config);
    }

    if (tuning.autoGain) {
        webrtc::AudioProcessing::Config config;
        config.pipeline.maximum_internal_processing_rate = kSampleRate;
        config.gain_controller2.enabled = true;
        config.gain_controller2.adaptive_digital.enabled = true;
        config.gain_controller2.adaptive_digital.use_saturation_protector = true;
        config.gain_controller2.adaptive_digital.max_output_noise_level_dbfs = -50.0f;
        // Use the UI target as makeup gain.
        config.gain_controller2.fixed_digital.gain_db = -tuning.agcTargetDb;
        gainApm_ = makeApm(config);
    }

    if (tuning.voiceIsolation) {
        denoise_ = rnnoise_create(nullptr);
        if (denoise_ == nullptr) return false;
    }

    return true;
}

void DspChain::releaseStages() noexcept {
    if (gainApm_ != nullptr) {
        gainApm_->Release();
        gainApm_ = nullptr;
    }
    if (captureApm_ != nullptr) {
        captureApm_->Release();
        captureApm_ = nullptr;
    }
    if (denoise_ != nullptr) {
        rnnoise_destroy(denoise_);
        denoise_ = nullptr;
    }
}

void DspChain::requestReset() {
    std::lock_guard<std::mutex> lock(mutex_);
    resetRequested_ = true;
    tuningDirty_ = true;
}

void DspChain::resetAdaptiveState() {
    DspTuning current;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        current = active_;
    }
    releaseStages();
    gateGain_ = 1.0f;
    lastVad_ = 0.0f;
    buildStages(current);
}

float DspChain::process(std::int16_t* frame, const std::int16_t* farEnd) noexcept {
    applyPendingTuning();

    if (frame == nullptr) return 0.0f;
    if (active_.rawBypass) {
        lastVad_ = 0.0f;
        return 0.0f;
    }

    for (int i = 0; i < kFrameSize; ++i) {
        normalized_[i] = static_cast<float>(frame[i]) * kInt16ToFloat;
    }

    if (captureApm_ != nullptr) {
        const webrtc::StreamConfig config(kSampleRate, 1);
        float* capture[1] = {normalized_};

        if (active_.echoCancellation) {
            if (farEnd != nullptr) {
                for (int i = 0; i < kFrameSize; ++i) {
                    render_[i] = static_cast<float>(farEnd[i]) * kInt16ToFloat;
                }
            } else {
                std::memset(render_, 0, sizeof(render_));
            }
            float* render[1] = {render_};
            captureApm_->ProcessReverseStream(render, config, config, render);
        }

        captureApm_->ProcessStream(capture, config, config, capture);
    }

    float vad = 0.0f;
    if (denoise_ != nullptr) {
        for (int i = 0; i < kFrameSize; ++i) {
            denoiseInput_[i] = normalized_[i] * kFloatToInt16;
        }
        vad = rnnoise_process_frame(denoise_, denoiseOutput_, denoiseInput_);

        const float wet = active_.noiseSuppression;
        const float dry = 1.0f - wet;
        for (int i = 0; i < kFrameSize; ++i) {
            const float cleaned = denoiseOutput_[i] * kInt16ToFloat;
            normalized_[i] = dry * normalized_[i] + wet * cleaned;
        }
    }

    // Smooth gate: fast open, slow close, to avoid clicks.
    if (denoise_ != nullptr) {
        const float target = vad >= active_.vadThreshold ? 1.0f : 0.0f;
        const float coeff = target > gateGain_ ? 0.6f : 0.15f;
        gateGain_ += (target - gateGain_) * coeff;
        if (gateGain_ < 0.999f) {
            for (int i = 0; i < kFrameSize; ++i) {
                normalized_[i] *= gateGain_;
            }
        }
    } else {
        gateGain_ = 1.0f;
    }

    if (gainApm_ != nullptr) {
        const webrtc::StreamConfig config(kSampleRate, 1);
        float* capture[1] = {normalized_};
        gainApm_->ProcessStream(capture, config, config, capture);
    }

    for (int i = 0; i < kFrameSize; ++i) {
        frame[i] = toInt16(normalized_[i] * kFloatToInt16);
    }

    lastVad_ = vad;
    return vad;
}

} // namespace sui
