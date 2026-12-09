#pragma once

#include <cstdint>
#include <mutex>

#include "sui/dsp_tuning.h"

// Opaque handles. These match the struct tags the C headers actually declare
// (note the trailing underscores on SpeexDSP's) so no third-party header has to
// leak into the pipeline's interface.
struct SpeexEchoState_;
struct SpeexPreprocessState_;
struct DenoiseState;

namespace sui {

/**
 * One pass of the real-time enhancement graph over a single 480-sample frame.
 *
 * Order matters and is fixed:
 *   1. Acoustic echo cancellation (SpeexDSP MDF), fed a far-end reference.
 *   2. Neural noise suppression (RNNoise) with a wet/dry blend.
 *   3. VAD gate driven by RNNoise's speech probability.
 *   4. Automatic gain control (SpeexDSP preprocessor, AGC only).
 *
 * All of it operates in place on int16 PCM at 48 kHz with a 480-sample frame,
 * which is exactly RNNoise's native geometry. `process()` performs no
 * allocation, takes no lock on the steady-state path, and is safe to call from
 * the DSP worker thread.
 *
 * Reconfiguration is deferred: `setTuning()` only publishes the request, and the
 * worker applies it at a frame boundary inside `process()`. Changing the AEC
 * tail length reallocates the adaptive filter, which is why it must never
 * happen under the frame clock.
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
    [[nodiscard]] bool aecActive() const noexcept { return echo_ != nullptr; }

    /// Drops adaptive state without changing configuration (e.g. after pause).
    void resetAdaptiveState();

private:
    void releaseStages() noexcept;
    bool buildStages(const DspTuning& tuning) noexcept;

    std::mutex mutex_;
    DspTuning requested_{};
    DspTuning active_{};
    bool tuningDirty_ = false;

    SpeexEchoState_* echo_ = nullptr;
    SpeexPreprocessState_* preprocess_ = nullptr;
    DenoiseState* denoise_ = nullptr;

    // Scratch buffers are fixed size so the worker never allocates.
    std::int16_t aecOut_[kFrameSize]{};
    std::int16_t reference_[kFrameSize]{};
    float denoiseInput_[kFrameSize]{};
    float denoiseOutput_[kFrameSize]{};

    float gateGain_ = 1.0f;
    float lastVad_ = 0.0f;
};

} // namespace sui
