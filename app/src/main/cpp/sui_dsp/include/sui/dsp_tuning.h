#pragma once

#include <cstdint>

namespace sui {

// ---------------------------------------------------------------------------
// Hard DSP contract. These are not preferences: every stage in the native graph
// (RNNoise, SpeexDSP AEC/AGC, Opus) is configured for this clock and frame.
// ---------------------------------------------------------------------------
inline constexpr int kSampleRate = 48000;
inline constexpr int kFrameMs = 10;
inline constexpr int kFrameSize = kSampleRate * kFrameMs / 1000; // 480
inline constexpr int kBytesPerSample = 2;                        // 16-bit PCM on the wire

static_assert(kFrameSize == 480, "RNNoise requires exactly 480 samples (10 ms @ 48 kHz)");

// ---------------------------------------------------------------------------
// Bounds for the tuning knobs surfaced in the UI. Values arriving over JNI are
// clamped to these ranges so a misbehaving preference can never divide by zero
// or size an absurd filter on the audio thread.
// ---------------------------------------------------------------------------
inline constexpr float kVadThresholdMin = 0.0f;
inline constexpr float kVadThresholdMax = 1.0f;

inline constexpr int kAecTailMsMin = 20;
inline constexpr int kAecTailMsMax = 500;
inline constexpr int kAecTailMsDefault = 120;

inline constexpr float kAgcTargetDbMin = -40.0f;
inline constexpr float kAgcTargetDbMax = 0.0f;
inline constexpr float kAgcTargetDbDefault = -3.0f;

inline constexpr float kNoiseSuppressionMin = 0.0f;
inline constexpr float kNoiseSuppressionMax = 1.0f;

/**
 * Real-time DSP settings.
 *
 * This is a plain value type on purpose: it is copied between the UI thread,
 * the JNI boundary and the audio thread, and every consumer reads a snapshot
 * rather than sharing mutable state.
 */
struct DspTuning {
    bool voiceIsolation = true;   // RNNoise
    bool echoCancellation = false; // SpeexDSP MDF
    bool autoGain = false;         // SpeexDSP AGC
    bool rawBypass = false;        // pass audio through untouched

    /// VAD probability below which RNNoise output is treated as silence.
    float vadThreshold = 0.5f;
    /// AEC filter tail length in milliseconds (converted to samples internally).
    int aecTailMs = kAecTailMsDefault;
    /// Target level for the AGC stage.
    float agcTargetDb = kAgcTargetDbDefault;
    /// Wet/dry blend applied to the denoised signal, 0 = dry, 1 = fully clean.
    float noiseSuppression = 1.0f;
};

/// Clamps every field into its supported range.
DspTuning sanitize(const DspTuning& in) noexcept;

/// True when no field needed clamping.
bool isValid(const DspTuning& in) noexcept;

/// AEC filter length in samples for the current tuning (frame aligned).
int aecFilterLengthSamples(const DspTuning& in) noexcept;

/// True when the graph can be configured as requested.
bool linksThirdPartyDsp() noexcept;

} // namespace sui
