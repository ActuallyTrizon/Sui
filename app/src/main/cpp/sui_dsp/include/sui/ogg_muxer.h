#pragma once

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

namespace sui {

/**
 * Ogg writer for a single Opus stream: OpusHead, OpusTags, audio pages and
 * an EOS page. Runs on the writer thread; not thread safe.
 */
class OggOpusWriter {
public:
    OggOpusWriter() = default;
    ~OggOpusWriter();

    OggOpusWriter(const OggOpusWriter&) = delete;
    OggOpusWriter& operator=(const OggOpusWriter&) = delete;

    /// Creates `path` and writes the two header pages.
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
