#pragma once

#include <cstdint>
#include <cstdio>
#include <string>

struct OggOpusFile;

namespace sui {

/**
 * Random-access decoder for Sui's Opus and WAV files. Output is always mono
 * int16 at 48 kHz. Not thread safe; used only by the decode thread.
 */
class PlaybackSource {
public:
    enum class Kind { None, Opus, Wav };

    PlaybackSource() = default;
    ~PlaybackSource();

    PlaybackSource(const PlaybackSource&) = delete;
    PlaybackSource& operator=(const PlaybackSource&) = delete;

    /// Opens `path`; fills `error` on failure.
    bool open(const std::string& path, std::string* error = nullptr);
    void close();

    [[nodiscard]] bool isOpen() const noexcept { return kind_ != Kind::None; }
    [[nodiscard]] Kind kind() const noexcept { return kind_; }

    [[nodiscard]] int sampleRate() const noexcept { return 48000; }
    /// Channels in the file; output is always mono.
    [[nodiscard]] int fileChannels() const noexcept { return channels_; }
    [[nodiscard]] std::int64_t durationMs() const noexcept { return durationMs_; }
    [[nodiscard]] std::int64_t positionMs() const noexcept;
    [[nodiscard]] std::int64_t positionFrames() const noexcept;

    bool seekTo(std::int64_t ms);

    /// Returns frames written, 0 at end of file, or -1 on decode error.
    int read(std::int16_t* dst, int frames);

private:
    bool openOpus(const std::string& path, std::string* error);
    bool openWav(const std::string& path, std::string* error);
    void closeWav();

    Kind kind_ = Kind::None;
    OggOpusFile* opus_ = nullptr;

    std::FILE* file_ = nullptr;
    std::int64_t dataOffset_ = 0;
    std::int64_t dataBytes_ = 0;
    std::int64_t bytesRemaining_ = 0;
    int bits_ = 16;

    int channels_ = 1;
    std::int64_t totalFrames_ = 0;
    std::int64_t durationMs_ = 0;
    std::int64_t framesRead_ = 0;
};

} // namespace sui
