#pragma once

#include <cstdint>
#include <cstdio>
#include <string>

// Opaque handles. Keeping them out of the header means the playback engine's
// interface does not drag opusfile into every translation unit that touches it.
struct OggOpusFile;

namespace sui {

/**
 * Random-access decoder for the two containers Sui writes.
 *
 * Everything is converted to the engine's fixed geometry on the way out: mono
 * int16 at 48 kHz. That is the same clock the capture path uses, so the
 * playback graph needs no resampler, and a mono take costs nothing.
 *
 * `.opus` goes through opusfile, which owns Ogg page handling, pre-skip and
 * seeking; `.wav` is read directly. The platform decoders are deliberately not
 * involved: on devices without an Opus decoder Media3 could not play the file
 * at all, which is the device-dependent behaviour 0.2.0 removes.
 *
 * Not thread safe. The playback engine owns one instance and only touches it
 * from its decode thread.
 */
class PlaybackSource {
public:
    enum class Kind { None, Opus, Wav };

    PlaybackSource() = default;
    ~PlaybackSource();

    PlaybackSource(const PlaybackSource&) = delete;
    PlaybackSource& operator=(const PlaybackSource&) = delete;

    /// Opens `path`. On failure returns false and fills `error` if given.
    bool open(const std::string& path, std::string* error = nullptr);
    void close();

    [[nodiscard]] bool isOpen() const noexcept { return kind_ != Kind::None; }
    [[nodiscard]] Kind kind() const noexcept { return kind_; }

    /// Always 48000: other rates are refused rather than resampled.
    [[nodiscard]] int sampleRate() const noexcept { return 48000; }
    /// Channels as stored in the file (1 or 2); the output is always mono.
    [[nodiscard]] int fileChannels() const noexcept { return channels_; }
    [[nodiscard]] std::int64_t durationMs() const noexcept { return durationMs_; }
    [[nodiscard]] std::int64_t positionMs() const noexcept;

    /// Sample-accurate seek. Clamped into [0, duration].
    bool seekTo(std::int64_t ms);

    /**
     * Reads up to `frames` mono int16 samples at 48 kHz.
     *
     * @return frames written, 0 at end of file, -1 on a decode error
     */
    int read(std::int16_t* dst, int frames);

private:
    bool openOpus(const std::string& path, std::string* error);
    bool openWav(const std::string& path, std::string* error);
    void closeWav();

    Kind kind_ = Kind::None;
    OggOpusFile* opus_ = nullptr;

    // WAV state.
    std::FILE* file_ = nullptr;
    long dataOffset_ = 0;
    std::int64_t dataBytes_ = 0;
    int bits_ = 16;

    int channels_ = 1;
    std::int64_t totalFrames_ = 0;
    std::int64_t durationMs_ = 0;
    /// Frames handed to the caller since the last seek, at 48 kHz mono.
    std::int64_t framesRead_ = 0;
};

} // namespace sui
