#pragma once

#include <cstdint>
#include <mutex>

#include "sui/dsp_tuning.h"

// Opaque handles: the RNNoise struct tag is spelled here so no third-party
// header leaks into the pipeline's interface.
struct DenoiseState;

namespace webrtc {
class AudioProcessing;
}

namespace sui {

/**
 * Audio enhancement chain for one 480-sample frame at 48 kHz mono:
 * HPF + AEC3, RNNoise, VAD gate, then AGC2. AGC2 uses a second WebRTC
 * instance so it can run after RNNoise. `process()` does not allocate or lock
 * on the steady-state path. Tuning changes apply on the next frame.
 */
class DspChain {
public:
    DspChain();
    ~DspChain();

    DspChain(const DspChain&) = delete;
    DspChain& operator=(const DspChain&) = delete;

    /// Thread safe; lands at the next frame boundary.
    void setTuning(const DspTuning& tuning);
    void applyPendingTuning() noexcept;

    /// Enhances one frame in place and returns the RNNoise speech probability.
    float process(std::int16_t* frame, const std::int16_t* farEnd) noexcept;

    [[nodiscard]] const DspTuning& tuning() const noexcept { return active_; }
    [[nodiscard]] bool aecActive() const noexcept { return captureApm_ != nullptr; }

    /// Drops adaptive state without changing the configuration.
    void resetAdaptiveState();

    /// Schedules an adaptive reset for the next frame.
    void requestReset();

private:
    void releaseStages() noexcept;
    bool buildStages(const DspTuning& tuning) noexcept;

    std::mutex mutex_;
    DspTuning requested_{};
    DspTuning active_{};
    bool tuningDirty_ = false;
    bool resetRequested_ = false;

    webrtc::AudioProcessing* captureApm_ = nullptr;
    webrtc::AudioProcessing* gainApm_ = nullptr;
    DenoiseState* denoise_ = nullptr;

    // WebRTC uses [-1, 1] floats; RNNoise uses int16-scaled floats.
    float normalized_[kFrameSize]{};
    float render_[kFrameSize]{};
    float denoiseInput_[kFrameSize]{};
    float denoiseOutput_[kFrameSize]{};

    float gateGain_ = 1.0f;
    float lastVad_ = 0.0f;
};

} // namespace sui
