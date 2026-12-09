#include "sui/dsp_chain.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include <rnnoise.h>
#include <speex/speex_echo.h>
#include <speex/speex_preprocess.h>

namespace sui {
namespace {

std::int16_t toInt16(float value) noexcept {
    if (value > 32767.0f) return 32767;
    if (value < -32768.0f) return -32768;
    // RNNoise emits fractional samples; round instead of truncating toward zero
    // so low level material does not pick up a DC-ish bias.
    return static_cast<std::int16_t>(std::lround(value));
}

/// SpeexDSP expresses the AGC target as a linear amplitude against full scale,
/// while the UI speaks dBFS.
int agcTargetLinear(float targetDb) noexcept {
    const float linear = 32767.0f * std::pow(10.0f, targetDb / 20.0f);
    if (linear < 1.0f) return 1;
    if (linear > 32767.0f) return 32767;
    return static_cast<int>(linear);
}

void ctlInt(SpeexPreprocessState_* state, int request, int value) {
    // SpeexDSP dereferences this pointer unconditionally; passing null is a
    // segfault, not a no-op.
    speex_preprocess_ctl(state, request, &value);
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
        if (!tuningDirty_) return;
        next = requested_;
        tuningDirty_ = false;
    }

    // Rebuilding is the only way to change the AEC tail length, and it also
    // picks up stage toggles. It allocates, so it happens here on the worker
    // thread between frames, never in Oboe's callback.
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

    if (tuning.echoCancellation) {
        echo_ = speex_echo_state_init(kFrameSize, aecFilterLengthSamples(tuning));
        if (echo_ == nullptr) return false;
        int rate = kSampleRate;
        speex_echo_ctl(echo_, SPEEX_ECHO_SET_SAMPLING_RATE, &rate);
    }

    if (tuning.autoGain) {
        preprocess_ = speex_preprocess_state_init(kFrameSize, kSampleRate);
        if (preprocess_ == nullptr) return false;
        ctlInt(preprocess_, SPEEX_PREPROCESS_SET_AGC, 1);
        ctlInt(preprocess_, SPEEX_PREPROCESS_SET_AGC_TARGET, agcTargetLinear(tuning.agcTargetDb));
        // RNNoise owns noise suppression; leaving Speex's own denoiser on would
        // stack two noise estimators and hollow out the signal.
        ctlInt(preprocess_, SPEEX_PREPROCESS_SET_DENOISE, 0);
        ctlInt(preprocess_, SPEEX_PREPROCESS_SET_DEREVERB, 0);
        if (echo_ != nullptr) {
            speex_preprocess_ctl(preprocess_, SPEEX_PREPROCESS_SET_ECHO_STATE, echo_);
        }
    }

    if (tuning.voiceIsolation) {
        denoise_ = rnnoise_create(nullptr);
        if (denoise_ == nullptr) return false;
    }

    return true;
}

void DspChain::releaseStages() noexcept {
    if (preprocess_ != nullptr) {
        speex_preprocess_state_destroy(preprocess_);
        preprocess_ = nullptr;
    }
    if (echo_ != nullptr) {
        speex_echo_state_destroy(echo_);
        echo_ = nullptr;
    }
    if (denoise_ != nullptr) {
        rnnoise_destroy(denoise_);
        denoise_ = nullptr;
    }
}

void DspChain::resetAdaptiveState() {
    // Cheapest correct reset: rebuild from the active configuration.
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

    const std::int16_t* source = frame;

    if (echo_ != nullptr) {
        if (farEnd != nullptr) {
            std::memcpy(reference_, farEnd, sizeof(reference_));
        } else {
            std::memset(reference_, 0, sizeof(reference_));
        }
        speex_echo_cancellation(echo_, frame, reference_, aecOut_);
        source = aecOut_;
    }

    float vad = 0.0f;
    const bool denoiseEnabled = denoise_ != nullptr;

    if (denoiseEnabled) {
        for (int i = 0; i < kFrameSize; ++i) {
            denoiseInput_[i] = static_cast<float>(source[i]);
        }
        vad = rnnoise_process_frame(denoise_, denoiseOutput_, denoiseInput_);

        // Wet/dry blend against the pre-denoise signal.
        const float wet = active_.noiseSuppression;
        const float dry = 1.0f - wet;
        for (int i = 0; i < kFrameSize; ++i) {
            const float mixed = dry * static_cast<float>(source[i]) + wet * denoiseOutput_[i];
            frame[i] = toInt16(mixed);
        }
    } else if (source != frame) {
        std::memcpy(frame, source, sizeof(std::int16_t) * kFrameSize);
    }

    // --- VAD gate ---------------------------------------------------------
    // A hard mute at the threshold clicks audibly, so the gate is smoothed: it
    // opens quickly and closes slowly, which reads as silence without the
    // pumping artefacts of a per-frame switch.
    if (denoiseEnabled) {
        const float target = vad >= active_.vadThreshold ? 1.0f : 0.0f;
        const float coeff = target > gateGain_ ? 0.6f : 0.15f;
        gateGain_ += (target - gateGain_) * coeff;
        if (gateGain_ < 0.999f) {
            for (int i = 0; i < kFrameSize; ++i) {
                frame[i] = toInt16(static_cast<float>(frame[i]) * gateGain_);
            }
        }
    } else {
        gateGain_ = 1.0f;
    }

    // --- AGC --------------------------------------------------------------
    if (preprocess_ != nullptr) {
        const int speexVad = speex_preprocess_run(preprocess_, frame);
        if (!denoiseEnabled) vad = speexVad != 0 ? 1.0f : 0.0f;
    }

    lastVad_ = vad;
    return vad;
}

} // namespace sui
