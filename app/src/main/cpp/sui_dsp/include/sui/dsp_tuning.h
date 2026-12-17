#pragma once

#include <cstdint>

namespace sui {

// Fixed DSP geometry shared by WebRTC APM, RNNoise and Opus.
inline constexpr int kSampleRate = 48000;
inline constexpr int kFrameMs = 10;
inline constexpr int kFrameSize = kSampleRate * kFrameMs / 1000; // 480
inline constexpr int kBytesPerSample = 2;                        // 16-bit PCM on the wire

static_assert(kFrameSize == 480, "RNNoise requires exactly 480 samples (10 ms @ 48 kHz)");

// Bounds for tuning values that arrive over JNI.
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

/** DSP settings copied across threads as a value snapshot. */
struct DspTuning {
    bool voiceIsolation = true;   // RNNoise
    bool echoCancellation = false; // WebRTC AEC3
    bool autoGain = false;         // WebRTC AGC2
    bool rawBypass = false;        // pass audio through untouched

    float vadThreshold = 0.5f;
    int aecTailMs = kAecTailMsDefault;
    float agcTargetDb = kAgcTargetDbDefault;
    /// RNNoise blend: 0 = dry, 1 = fully cleaned.
    float noiseSuppression = 1.0f;
};

DspTuning sanitize(const DspTuning& in) noexcept;
bool isValid(const DspTuning& in) noexcept;
int aecFilterLengthSamples(const DspTuning& in) noexcept;
bool linksThirdPartyDsp() noexcept;

} // namespace sui
