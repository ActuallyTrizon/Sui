#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "sui/dsp_tuning.h"
#include "sui/recording_pipeline.h"

namespace sui {

/** Container metadata read from a recording file. */
struct MediaInfo {
    bool valid = false;
    OutputFormat format = OutputFormat::OggOpus;
    std::int64_t durationMs = 0;
    int sampleRate = 0;
    int channels = 0;
    int bitrateKbps = 0;
};

/** Reads container headers only. Returns invalid info for unknown files. */
MediaInfo probe(const std::string& path);

/** Full decode into a peak envelope; use a background thread. Refuses non-48 kHz input. */
bool analyse(const std::string& path, int buckets, std::vector<float>& peaks, MediaInfo* info = nullptr);

/** Re-renders a 48 kHz WAV or Ogg/Opus take through the enhancement chain. */
bool render(const std::string& input, const std::string& output, OutputFormat format,
            int bitrateBps, bool voipApplication, const DspTuning& tuning, std::string* error = nullptr);

} // namespace sui
