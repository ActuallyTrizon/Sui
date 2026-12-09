#pragma once

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

namespace sui {

/**
 * Minimal Ogg container writer for a single Opus logical stream.
 *
 * The project deliberately does not vendor libogg: an Ogg muxer for one
 * elementary stream is a few hundred lines, and pulling in another dependency
 * for it would add more surface than it removes. This writes exactly what a
 * player needs to see: an `OpusHead` page with the BOS flag, an `OpusTags` page,
 * and audio pages carrying one or more packets each, closed with an EOS page.
 *
 * Everything here runs on the writer thread, never in the audio callback, so
 * allocation is allowed. The writer is not thread safe.
 */
class OggOpusWriter {
public:
    OggOpusWriter() = default;
    ~OggOpusWriter();

    OggOpusWriter(const OggOpusWriter&) = delete;
    OggOpusWriter& operator=(const OggOpusWriter&) = delete;

    /**
     * Creates (truncates) `path` and writes the two header pages.
     *
     * @param preSkip  encoder delay in 48 kHz samples, from opus_encoder_ctl
     * @param channels 1 for mono, 2 for stereo
     * @return false when the file cannot be opened or headers cannot be written
     */
    bool open(const std::string& path, int channels, std::uint32_t sampleRate,
              std::int32_t preSkip, std::uint32_t serial);

    /// Appends one encoded Opus packet. `samples` is its duration at 48 kHz.
    bool writePacket(const void* data, std::size_t size, int samples);

    /// Flushes buffered packets and writes the end-of-stream page.
    bool close();

    [[nodiscard]] bool isOpen() const noexcept { return file_ != nullptr; }
    [[nodiscard]] std::uint64_t bytesWritten() const noexcept { return bytesWritten_; }
    [[nodiscard]] std::uint64_t packetsWritten() const noexcept { return packetsWritten_; }

private:
    bool writePage(std::uint8_t headerType, std::int64_t granulePos,
                   const std::uint8_t* lacing, std::size_t lacingCount,
                   const std::uint8_t* payload, std::size_t payloadSize);
    bool flushPage(bool endOfStream);

    struct PendingPacket {
        std::vector<std::uint8_t> bytes;
        int samples;
    };

    FILE* file_ = nullptr;
    std::uint32_t serial_ = 0;
    std::uint32_t sequence_ = 0;
    std::int64_t granulePos_ = 0;
    std::uint64_t bytesWritten_ = 0;
    std::uint64_t packetsWritten_ = 0;
    std::uint64_t packetSamples_ = 0;
    std::vector<PendingPacket> pending_;
    std::size_t pendingBytes_ = 0;
    int channels_ = 1;
};

} // namespace sui
