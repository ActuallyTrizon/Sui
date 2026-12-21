#include "sui/dsp_tuning.h"

#include <algorithm>
#include <cmath>

// Include third-party headers here so API drift fails this build, not the audio callback.
#include <opus.h>
#include <opusfile.h>
#include <rnnoise.h>
#include <sonic.h>
#include "wrapper/webrtc_apm_wrapper.h"

namespace sui {
namespace {

const void* const kOpusEncoderCtor = reinterpret_cast<const void*>(&opus_encoder_create);
const void* const kRnnoiseCtor = reinterpret_cast<const void*>(&rnnoise_create);
const void* const kApmCtor = reinterpret_cast<const void*>(&webrtc_apm_create);
const void* const kOpusfileOpen = reinterpret_cast<const void*>(&op_open_file);
const void* const kSonicCtor = reinterpret_cast<const void*>(&sonicCreateStream);

template <typename T>
float clampValue(T value, T lo, T hi) noexcept {
    return static_cast<float>(std::min(std::max(value, lo), hi));
}

} // namespace

DspTuning sanitize(const DspTuning& in) noexcept {
    DspTuning out = in;

    if (!std::isfinite(out.vadThreshold)) out.vadThreshold = 0.5f;
    out.vadThreshold = clampValue(out.vadThreshold, kVadThresholdMin, kVadThresholdMax);

    if (out.aecTailMs < kAecTailMsMin) out.aecTailMs = kAecTailMsMin;
    if (out.aecTailMs > kAecTailMsMax) out.aecTailMs = kAecTailMsMax;

    if (!std::isfinite(out.agcTargetDb)) out.agcTargetDb = kAgcTargetDbDefault;
    out.agcTargetDb = clampValue(out.agcTargetDb, kAgcTargetDbMin, kAgcTargetDbMax);

    if (!std::isfinite(out.noiseSuppression)) out.noiseSuppression = 1.0f;
    out.noiseSuppression =
        clampValue(out.noiseSuppression, kNoiseSuppressionMin, kNoiseSuppressionMax);

    // Bypass wins over other stage toggles.
    return out;
}

int aecFilterLengthSamples(const DspTuning& in) noexcept {
    const DspTuning t = sanitize(in);
    const int samples = kSampleRate * t.aecTailMs / 1000;
    // Keep frame-aligned for the UI echo-tail value.
    const int frames = (samples + kFrameSize - 1) / kFrameSize;
    return frames * kFrameSize;
}

bool linksThirdPartyDsp() noexcept {
    return kOpusEncoderCtor != nullptr && kRnnoiseCtor != nullptr &&
           kApmCtor != nullptr && kOpusfileOpen != nullptr && kSonicCtor != nullptr;
}

} // namespace sui
