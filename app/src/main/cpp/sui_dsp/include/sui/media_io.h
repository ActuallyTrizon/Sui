#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "sui/dsp_tuning.h"
#include "sui/recording_pipeline.h"

namespace sui {

/**
 * What a recording file says about itself, read from its container headers.
 *
 * `format` distinguishes the three containers Sui writes; `bitrateKbps` is the
 * average rate implied by the file size and duration rather than the encoder
 * target, which is what a library list wants to show.
 */
struct MediaInfo {
    bool valid = false;
    OutputFormat format = OutputFormat::OggOpus;
    std::int64_t durationMs = 0;
    int sampleRate = 0;
    int channels = 0;
    int bitrateKbps = 0;
};

/**
 * Reads container headers only: no decode, no allocation proportional to the
 * file. Returns an invalid `MediaInfo` for anything that is not an Ogg/Opus or
 * PCM WAV file.
 */
MediaInfo probe(const std::string& path);

/**
 * Decodes the file and returns a peak envelope of `buckets` values in [0, 1].
 *
 * Runs a full decode, so this is a background-thread operation: an hour of Opus
 * takes a few hundred milliseconds. Sources that are not 48 kHz are refused
 * (Sui's own outputs are 48 kHz; resampling for a preview is not worth the
 * code).
 */
bool analyse(const std::string& path, int buckets, std::vector<float>& peaks, MediaInfo* info = nullptr);

/**
 * Re-renders an existing take through the enhancement graph and re-encodes it.
 *
 * The input can be either container Sui writes: 48 kHz PCM WAV (16 or 24 bit,
 * mono or stereo) or an Ogg/Opus recording. `format` selects the output
 * container, so a take can be cleaned up into Opus or rewritten as WAV.
 *
 * @param error optional out-parameter describing the first failure
 */
bool render(const std::string& input, const std::string& output, OutputFormat format,
            int bitrateBps, bool voipApplication, const DspTuning& tuning, std::string* error = nullptr);

} // namespace sui
