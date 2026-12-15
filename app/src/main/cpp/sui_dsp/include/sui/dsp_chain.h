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
 * One pass of the real-time enhancement graph over a single 480-sample frame.
 *
 * Order matters and is fixed (v0.2.0):
 *   1. High-pass filter at 80 Hz and acoustic echo cancellation (WebRTC AEC3),
 *      fed a far-end reference.
 *   2. Neural noise suppression (RNNoise) with a wet/dry blend.
 *   3. VAD gate driven by RNNoise's speech probability.
 *   4. Automatic gain control (WebRTC AGC2: adaptive digital gain + limiter).
 *
 * AGC2 runs in a second AudioProcessing instance because the WebRTC module
 * applies its own stages in a fixed internal order; splitting the graph in two
 * is what puts RNNoise between echo cancellation and gain control.
 *
 * All of it operates on int16 PCM at 48 kHz with a 480-sample frame, which is
 * exactly RNNoise's native geometry. `process()` performs no allocation, takes
 * no lock on the steady-state path, and is safe to call from the DSP worker
 * thread.
 *
 * Reconfiguration is deferred: `setTuning()` only publishes the request, and the
 * worker applies it at a frame boundary inside `process()`. Rebuilding an
 * AudioProcessing instance allocates, which is why it must never happen under
 * the frame clock.
 */
class DspChain {
public:
    DspChain();
    ~DspChain();

    DspChain(const DspChain&) = delete;
    DspChain& operator=(const DspChain&) = delete;

    /// Control thread. Thread safe; the change lands at the next frame.
    void setTuning(const DspTuning& tuning);

    /// Worker thread. Rebuilds stages if the tuning changed since the last frame.
    void applyPendingTuning() noexcept;

    /**
     * Enhances one frame in place.
     *
     * @param frame  exactly kFrameSize interleaved samples
     * @param farEnd optional kFrameSize reference samples (what the speaker is
     *               playing); null is treated as silence
     * @return RNNoise speech probability in [0, 1]
     */
    float process(std::int16_t* frame, const std::int16_t* farEnd) noexcept;

    [[nodiscard]] const DspTuning& tuning() const noexcept { return active_; }
    [[nodiscard]] bool aecActive() const noexcept { return captureApm_ != nullptr; }

    /// Drops adaptive state without changing configuration (e.g. after pause).
    void resetAdaptiveState();

    /// Control thread: schedules the same reset for the next frame, so it
    /// never races the DSP thread that owns the stages.
    void requestReset();

private:
    void releaseStages() noexcept;
    bool buildStages(const DspTuning& tuning) noexcept;

    std::mutex mutex_;
    DspTuning requested_{};
    DspTuning active_{};
    bool tuningDirty_ = false;
    bool resetRequested_ = false;

    /// High-pass filter + AEC3. Always present unless the graph is bypassed.
    webrtc::AudioProcessing* captureApm_ = nullptr;
    /// AGC2 (adaptive digital gain and limiter).
    webrtc::AudioProcessing* gainApm_ = nullptr;
    DenoiseState* denoise_ = nullptr;

    // Scratch buffers are fixed size so the worker never allocates. WebRTC
    // processes normalised floats; RNNoise wants int16-scaled floats.
    float normalized_[kFrameSize]{};
    float render_[kFrameSize]{};
    float denoiseInput_[kFrameSize]{};
    float denoiseOutput_[kFrameSize]{};

    float gateGain_ = 1.0f;
    float lastVad_ = 0.0f;
};

} // namespace sui
