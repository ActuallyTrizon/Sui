#include "sui/dsp_tuning.h"

#include <algorithm>
#include <cmath>

// The third-party headers are included here deliberately: this translation unit
// is the compile-time contract between Sui and the vendored audio libraries. If
// an upstream include path or API drifts, the build fails here rather than in
// the audio callback.
#include <opus.h>
#include <rnnoise.h>
#include <speex/speex_echo.h>
#include <speex/speex_preprocess.h>
#include <speex/speex_resampler.h>

namespace sui {
namespace {

const void* const kOpusEncoderCtor = reinterpret_cast<const void*>(&opus_encoder_create);
const void* const kRnnoiseCtor = reinterpret_cast<const void*>(&rnnoise_create);
const void* const kSpeexEchoCtor = reinterpret_cast<const void*>(&speex_echo_state_init);
const void* const kSpeexPreprocessCtor =
    reinterpret_cast<const void*>(&speex_preprocess_state_init);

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

    // Bypass and any stage toggle can coexist in the UI; bypass wins at runtime.
    return out;
}

bool isValid(const DspTuning& in) noexcept {
    return in.vadThreshold >= kVadThresholdMin && in.vadThreshold <= kVadThresholdMax &&
           in.aecTailMs >= kAecTailMsMin && in.aecTailMs <= kAecTailMsMax &&
           in.agcTargetDb >= kAgcTargetDbMin && in.agcTargetDb <= kAgcTargetDbMax &&
           in.noiseSuppression >= kNoiseSuppressionMin &&
           in.noiseSuppression <= kNoiseSuppressionMax &&
           std::isfinite(in.vadThreshold) && std::isfinite(in.agcTargetDb) &&
           std::isfinite(in.noiseSuppression);
}

int aecFilterLengthSamples(const DspTuning& in) noexcept {
    const DspTuning t = sanitize(in);
    const int samples = kSampleRate * t.aecTailMs / 1000;
    // SpeexDSP requires the tail to be a multiple of the frame size.
    const int frames = (samples + kFrameSize - 1) / kFrameSize;
    return frames * kFrameSize;
}

bool linksThirdPartyDsp() noexcept {
    return kOpusEncoderCtor != nullptr && kRnnoiseCtor != nullptr &&
           kSpeexEchoCtor != nullptr && kSpeexPreprocessCtor != nullptr;
}

} // namespace sui
