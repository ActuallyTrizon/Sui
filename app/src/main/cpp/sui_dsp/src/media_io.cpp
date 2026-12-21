#ifndef _FILE_OFFSET_BITS
#define _FILE_OFFSET_BITS 64
#endif

#include "sui/media_io.h"

#include <sys/types.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <limits>
#include <vector>

#include <opus.h>

#include "sui/dsp_chain.h"
#include "sui/ogg_muxer.h"
#include "sui/wav_writer.h"

namespace sui {
namespace {

constexpr std::uint16_t kMaxOpusPacket = 1276;
// Max Opus packet is 120 ms; two channels for stereo files.
constexpr int kOpusMaxFrameSamples = 5760;
constexpr std::size_t kProbeTailBytes = 128 * 1024;
constexpr std::size_t kMaxOggPacketBytes = 1024 * 1024;
constexpr std::int64_t kMaxTrackFrames = 48000LL * 60 * 60 * 24 * 365 * 10;

std::uint16_t le16(const std::uint8_t* p) {
    return static_cast<std::uint16_t>(p[0] | (p[1] << 8));
}

std::uint32_t le32(const std::uint8_t* p) {
    return static_cast<std::uint32_t>(p[0]) | (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) | (static_cast<std::uint32_t>(p[3]) << 24);
}

std::uint64_t le64(const std::uint8_t* p) {
    return static_cast<std::uint64_t>(le32(p)) |
           (static_cast<std::uint64_t>(le32(p + 4)) << 32);
}

std::int64_t framesToMs(std::int64_t frames) noexcept {
    if (frames <= 0) return 0;
    return (frames / kSampleRate) * 1000 + (frames % kSampleRate) * 1000 / kSampleRate;
}

constexpr std::array<std::uint32_t, 256> makeCrcTable() {
    std::array<std::uint32_t, 256> table{};
    for (std::uint32_t i = 0; i < 256; ++i) {
        std::uint32_t r = i << 24;
        for (int bit = 0; bit < 8; ++bit) {
            r = (r & 0x80000000u) ? ((r << 1) ^ 0x04C11DB7u) : (r << 1);
        }
        table[i] = r;
    }
    return table;
}

constexpr std::array<std::uint32_t, 256> kOggCrcTable = makeCrcTable();

std::uint32_t oggCrc(const std::uint8_t* data, std::size_t size) {
    std::uint32_t crc = 0;
    for (std::size_t i = 0; i < size; ++i) {
        crc = (crc << 8) ^ kOggCrcTable[((crc >> 24) ^ data[i]) & 0xFF];
    }
    return crc;
}

class File {
public:
    File() = default;
    explicit File(const std::string& path) : file_(std::fopen(path.c_str(), "rb")) {}
    ~File() { close(); }

    File(const File&) = delete;
    File& operator=(const File&) = delete;

    [[nodiscard]] bool isOpen() const noexcept { return file_ != nullptr; }
    [[nodiscard]] FILE* get() const noexcept { return file_ != nullptr ? file_ : nullptr; }

    bool open(const std::string& path) {
        close();
        file_ = std::fopen(path.c_str(), "rb");
        return file_ != nullptr;
    }

    void close() noexcept {
        if (file_ != nullptr) {
            std::fclose(file_);
            file_ = nullptr;
        }
    }

    [[nodiscard]] std::int64_t size() const {
        if (file_ == nullptr) return 0;
        const off_t here = ftello(file_);
        if (here < 0) return 0;
        if (fseeko(file_, 0, SEEK_END) != 0) return 0;
        const off_t end = ftello(file_);
        fseeko(file_, here, SEEK_SET);
        return end < 0 ? 0 : static_cast<std::int64_t>(end);
    }

private:
    FILE* file_ = nullptr;
};

struct WavFormat {
    int sampleRate = 0;
    int channels = 0;
    int bits = 0;
    std::int64_t dataOffset = 0;
    std::uint32_t dataSize = 0;

    [[nodiscard]] std::uint32_t blockAlign() const {
        return static_cast<std::uint32_t>(channels * bits / 8);
    }
};

bool readWavFormat(FILE* file, WavFormat* out) {
    if (fseeko(file, 0, SEEK_END) != 0) return false;
    const off_t endOff = ftello(file);
    if (endOff < 12) return false;
    const std::int64_t fileSize = static_cast<std::int64_t>(endOff);
    if (fseeko(file, 0, SEEK_SET) != 0) return false;

    std::uint8_t riff[12];
    if (std::fread(riff, 1, sizeof(riff), file) != sizeof(riff)) return false;
    if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) return false;

    bool haveFormat = false;
    std::int64_t pos = 12;
    while (pos + 8 <= fileSize) {
        if (fseeko(file, static_cast<off_t>(pos), SEEK_SET) != 0) return false;
        std::uint8_t chunk[8];
        if (std::fread(chunk, 1, sizeof(chunk), file) != sizeof(chunk)) return false;
        const std::uint32_t size = le32(chunk + 4);
        const std::int64_t body = pos + 8;
        if (body < pos || body > fileSize) return false;

        if (std::memcmp(chunk, "fmt ", 4) == 0) {
            std::uint8_t fmt[16];
            if (size < sizeof(fmt) || body + static_cast<std::int64_t>(sizeof(fmt)) > fileSize ||
                std::fread(fmt, 1, sizeof(fmt), file) != sizeof(fmt)) {
                return false;
            }
            const std::uint16_t audioFormat = le16(fmt);
            const std::uint16_t channels = le16(fmt + 2);
            const std::uint32_t rate = le32(fmt + 4);
            const std::uint16_t bits = le16(fmt + 14);
            if (audioFormat != 1 && audioFormat != 0xFFFE) return false;
            if (channels < 1 || channels > 2) return false;
            if (rate < 8000 || rate > 192000) return false;
            if (bits != 16 && bits != 24) return false;
            out->sampleRate = static_cast<int>(rate);
            out->channels = static_cast<int>(channels);
            out->bits = static_cast<int>(bits);
            haveFormat = true;
        } else if (std::memcmp(chunk, "data", 4) == 0) {
            if (!haveFormat) return false;
            out->dataOffset = body;
            const std::int64_t available = std::max<std::int64_t>(0, fileSize - body);
            out->dataSize = static_cast<std::uint32_t>(
                std::min<std::int64_t>(static_cast<std::int64_t>(size), available));
            return true;
        }

        const std::int64_t next =
            body + static_cast<std::int64_t>(size) + static_cast<std::int64_t>(size & 1u);
        if (next <= pos || next > fileSize) return false;
        pos = next;
    }
    return false;
}

/// Reads 16/24-bit PCM as mono 48 kHz int16.
class WavSource {
public:
    bool open(const std::string& path) {
        if (!file_.open(path)) return false;
        if (!readWavFormat(file_.get(), &format_)) return false;
        if (format_.sampleRate != kSampleRate) return false;
        if (fseeko(file_.get(), static_cast<off_t>(format_.dataOffset), SEEK_SET) != 0) return false;

        totalFrames_ = static_cast<std::int64_t>(format_.dataSize / format_.blockAlign());
        if (totalFrames_ > kMaxTrackFrames) return false;
        remaining_ = totalFrames_;
        return true;
    }

    [[nodiscard]] std::int64_t totalFrames() const noexcept { return totalFrames_; }
    [[nodiscard]] const WavFormat& format() const noexcept { return format_; }

    std::size_t read(std::int16_t* dst, std::size_t frames) {
        if (file_.get() == nullptr || remaining_ <= 0) return 0;
        const std::size_t want = static_cast<std::size_t>(
            std::min<std::int64_t>(static_cast<std::int64_t>(frames), remaining_));
        const std::size_t perSample = static_cast<std::size_t>(format_.bits / 8);
        const std::size_t bytes = want * static_cast<std::size_t>(format_.channels) * perSample;

        std::array<std::uint8_t, kFrameSize * 2 * 3> buffer{};
        const std::size_t got = std::fread(buffer.data(), 1, bytes, file_.get());
        const std::size_t produced = got / (perSample * static_cast<std::size_t>(format_.channels));

        for (std::size_t i = 0; i < produced; ++i) {
            std::int32_t sum = 0;
            for (int channel = 0; channel < format_.channels; ++channel) {
                const std::uint8_t* sample =
                    buffer.data() + ((i * static_cast<std::size_t>(format_.channels)) +
                                     static_cast<std::size_t>(channel)) * perSample;
                if (format_.bits == 24) {
                    const std::uint32_t raw =
                        static_cast<std::uint32_t>(sample[0]) |
                        (static_cast<std::uint32_t>(sample[1]) << 8) |
                        (static_cast<std::uint32_t>(sample[2]) << 16);
                    sum += static_cast<std::int32_t>(raw << 8) >> 16;
                } else {
                    sum += static_cast<std::int16_t>(le16(sample));
                }
            }
            dst[i] = static_cast<std::int16_t>(sum / format_.channels);
        }

        remaining_ -= static_cast<std::int64_t>(produced);
        return produced;
    }

private:
    File file_;
    WavFormat format_{};
    std::int64_t totalFrames_ = 0;
    std::int64_t remaining_ = 0;
};

struct OpusStreamInfo {
    int channels = 0;
    std::uint32_t preSkip = 0;
    std::int64_t totalFrames = 0; // granule position minus pre-skip
};

struct OggPage {
    std::uint8_t headerType = 0;
    std::uint64_t granule = 0;
    std::uint32_t serial = 0;
    std::uint32_t sequence = 0;
    std::vector<std::uint8_t> lacing;
    std::vector<std::uint8_t> payload;
};

bool readOggPage(FILE* file, std::int64_t fileSize, OggPage* out) {
    const off_t here = ftello(file);
    if (here < 0 || static_cast<std::int64_t>(here) + 27 > fileSize) return false;

    std::uint8_t header[27];
    if (std::fread(header, 1, sizeof(header), file) != sizeof(header)) return false;
    if (std::memcmp(header, "OggS", 4) != 0 || header[4] != 0 || (header[5] & ~0x07u) != 0) {
        return false;
    }
    const std::uint8_t segments = header[26];
    if (static_cast<std::int64_t>(here) + 27 + segments > fileSize) return false;

    std::array<std::uint8_t, 255> lacing{};
    if (segments > 0 && std::fread(lacing.data(), 1, segments, file) != segments) return false;

    std::size_t payloadSize = 0;
    for (std::uint8_t i = 0; i < segments; ++i) payloadSize += lacing[i];
    if (payloadSize > 255u * 255u ||
        static_cast<std::int64_t>(here) + 27 + segments + static_cast<std::int64_t>(payloadSize) >
            fileSize) {
        return false;
    }

    std::vector<std::uint8_t> page(27 + segments + payloadSize);
    std::memcpy(page.data(), header, 27);
    if (segments > 0) std::memcpy(page.data() + 27, lacing.data(), segments);
    if (payloadSize > 0 &&
        std::fread(page.data() + 27 + segments, 1, payloadSize, file) != payloadSize) {
        return false;
    }

    const std::uint32_t storedCrc = le32(header + 22);
    page[22] = 0;
    page[23] = 0;
    page[24] = 0;
    page[25] = 0;
    if (oggCrc(page.data(), page.size()) != storedCrc) return false;

    out->headerType = header[5];
    out->granule = le64(header + 6);
    out->serial = le32(header + 14);
    out->sequence = le32(header + 18);
    out->lacing.assign(lacing.begin(), lacing.begin() + segments);
    out->payload.assign(page.begin() + 27 + segments, page.end());
    return true;
}

bool lastGranulePosition(FILE* file, std::uint64_t* out) {
    const off_t here = ftello(file);
    if (here < 0) return false;
    if (fseeko(file, 0, SEEK_END) != 0) return false;
    const off_t endOff = ftello(file);
    if (endOff < 27) return false;
    const std::int64_t size = static_cast<std::int64_t>(endOff);

    const std::int64_t start = size > static_cast<std::int64_t>(kProbeTailBytes)
                                   ? size - static_cast<std::int64_t>(kProbeTailBytes)
                                   : 0;
    std::vector<std::uint8_t> tail(static_cast<std::size_t>(size - start));
    if (fseeko(file, static_cast<off_t>(start), SEEK_SET) != 0) return false;
    if (std::fread(tail.data(), 1, tail.size(), file) != tail.size()) return false;
    fseeko(file, here, SEEK_SET);

    for (std::int64_t i = static_cast<std::int64_t>(tail.size()) - 27; i >= 0; --i) {
        const std::uint8_t* p = tail.data() + i;
        if (std::memcmp(p, "OggS", 4) != 0) continue;
        if (p[4] != 0 || (p[5] & ~0x07u) != 0) continue;
        const std::uint8_t segments = p[26];
        if (i + 27 + segments > static_cast<std::int64_t>(tail.size())) continue;
        std::size_t payloadSize = 0;
        for (std::uint8_t s = 0; s < segments; ++s) payloadSize += p[27 + s];
        const std::int64_t pageSize = 27 + segments + static_cast<std::int64_t>(payloadSize);
        if (payloadSize > 255u * 255u || i + pageSize > static_cast<std::int64_t>(tail.size())) {
            continue;
        }
        const std::uint32_t storedCrc = le32(p + 22);
        std::uint32_t crc = 0;
        for (std::int64_t j = 0; j < pageSize; ++j) {
            const std::uint8_t byte = (j >= 22 && j < 26) ? 0 : p[j];
            crc = (crc << 8) ^ kOggCrcTable[((crc >> 24) ^ byte) & 0xFF];
        }
        if (crc != storedCrc) continue;
        *out = le64(p + 6);
        return true;
    }
    return false;
}

bool readOpusHead(FILE* file, OpusStreamInfo* out) {
    if (fseeko(file, 0, SEEK_END) != 0) return false;
    const off_t endOff = ftello(file);
    if (endOff < 27) return false;
    const std::int64_t fileSize = static_cast<std::int64_t>(endOff);
    if (fseeko(file, 0, SEEK_SET) != 0) return false;

    OggPage page;
    if (!readOggPage(file, fileSize, &page)) return false;
    if (page.payload.size() < 19 || std::memcmp(page.payload.data(), "OpusHead", 8) != 0) {
        return false;
    }
    const std::int64_t available = static_cast<std::int64_t>(page.payload.size());
    const int version = page.payload[8];
    if (version > 15) return false; // 0..15 per RFC 7845
    out->channels = page.payload[9];
    out->preSkip = le16(page.payload.data() + 10);
    if (out->channels < 1 || out->channels > 2) return false;
    const int mappingFamily = page.payload[18];
    if (mappingFamily != 0) {
        if (available < 21 + out->channels) return false;
    }
    return true;
}

bool readOpusInfo(const std::string& path, OpusStreamInfo* out) {
    File file(path);
    if (!file.isOpen()) return false;
    if (!readOpusHead(file.get(), out)) return false;
    std::uint64_t granule = 0;
    if (!lastGranulePosition(file.get(), &granule)) return false;
    if (granule == 0 || granule > static_cast<std::uint64_t>(std::numeric_limits<std::int64_t>::max())) {
        return false;
    }
    const std::int64_t signedGranule = static_cast<std::int64_t>(granule);
    if (signedGranule < static_cast<std::int64_t>(out->preSkip)) return false;
    out->totalFrames = signedGranule - static_cast<std::int64_t>(out->preSkip);
    if (out->totalFrames > kMaxTrackFrames) return false;
    return true;
}

/// Reads and decodes Opus packets.
class OpusSource {
public:
    bool open(const std::string& path) {
        if (!file_.open(path)) return false;
        fileSize_ = file_.size();
        if (fileSize_ < 27) return false;
        if (!readOpusHead(file_.get(), &info_)) return false;

        int error = OPUS_OK;
        decoder_ = opus_decoder_create(kSampleRate, info_.channels, &error);
        if (error != OPUS_OK || decoder_ == nullptr) return false;

        std::uint64_t granule = 0;
        if (!lastGranulePosition(file_.get(), &granule)) return false;
        if (granule == 0 ||
            granule > static_cast<std::uint64_t>(std::numeric_limits<std::int64_t>::max())) {
            return false;
        }
        const std::int64_t signedGranule = static_cast<std::int64_t>(granule);
        if (signedGranule < static_cast<std::int64_t>(info_.preSkip)) return false;
        info_.totalFrames = signedGranule - static_cast<std::int64_t>(info_.preSkip);
        if (info_.totalFrames > kMaxTrackFrames) return false;
        totalFrames_ = info_.totalFrames;
        remainingFrames_ = totalFrames_;
        skipRemaining_ = static_cast<std::int64_t>(info_.preSkip);

        // Restart the page walk and skip the header packets.
        if (fseeko(file_.get(), 0, SEEK_SET) != 0) return false;
        havePage_ = false;
        segmentIndex_ = 0;
        payloadOffset_ = 0;
        return true;
    }

    ~OpusSource() {
        if (decoder_ != nullptr) opus_decoder_destroy(decoder_);
    }

    OpusSource() = default;
    OpusSource(const OpusSource&) = delete;
    OpusSource& operator=(const OpusSource&) = delete;

    [[nodiscard]] std::int64_t totalFrames() const noexcept { return totalFrames_; }

    std::size_t read(std::int16_t* dst, std::size_t frames) {
        std::size_t produced = 0;
        while (produced < frames) {
            if (pendingIndex_ < pendingCount_) {
                const std::size_t take = std::min(frames - produced, pendingCount_ - pendingIndex_);
                std::memcpy(dst + produced, pcm_.data() + pendingIndex_, take * sizeof(std::int16_t));
                pendingIndex_ += take;
                produced += take;
                continue;
            }
            if (!decodeNextPacket()) break;
        }
        return produced;
    }

private:
    bool readNextPage() {
        if (!readOggPage(file_.get(), fileSize_, &page_)) return false;
        havePage_ = true;
        segmentIndex_ = 0;
        payloadOffset_ = 0;
        return true;
    }

    bool nextPacket() {
        packet_.clear();
        for (;;) {
            if (!havePage_ || segmentIndex_ >= page_.lacing.size()) {
                if (!readNextPage()) return false;
                continue;
            }
            while (segmentIndex_ < page_.lacing.size()) {
                const std::uint8_t length = page_.lacing[segmentIndex_++];
                if (payloadOffset_ > page_.payload.size() ||
                    length > page_.payload.size() - payloadOffset_) {
                    return false;
                }
                if (packet_.size() + length > kMaxOggPacketBytes) return false;
                packet_.insert(packet_.end(),
                               page_.payload.begin() +
                                   static_cast<std::ptrdiff_t>(payloadOffset_),
                               page_.payload.begin() +
                                   static_cast<std::ptrdiff_t>(payloadOffset_ + length));
                payloadOffset_ += length;
                if (length < 255) return !packet_.empty();
            }
        }
    }

    bool decodeNextPacket() {
        if (remainingFrames_ <= 0) return false;
        for (;;) {
            if (!nextPacket()) return false;
            if (packet_.size() >= 8 &&
                (std::memcmp(packet_.data(), "OpusHead", 8) == 0 ||
                 std::memcmp(packet_.data(), "OpusTags", 8) == 0)) {
                continue;
            }

            const int decoded = opus_decode(decoder_, packet_.data(),
                                            static_cast<opus_int32>(packet_.size()),
                                            pcm_.data(), kOpusMaxFrameSamples, 0);
            if (decoded <= 0) continue; // skip a corrupt packet instead of failing the take

            if (info_.channels != 1) {
                for (int i = 0; i < decoded; ++i) {
                    const int sum = static_cast<int>(pcm_[i * 2]) + static_cast<int>(pcm_[i * 2 + 1]);
                    pcm_[static_cast<std::size_t>(i)] = static_cast<std::int16_t>(sum / 2);
                }
            }

            std::size_t frames = static_cast<std::size_t>(decoded);
            // Drop encoder lookahead.
            if (skipRemaining_ > 0 && frames > 0) {
                const std::size_t skip = std::min<std::size_t>(
                    frames, static_cast<std::size_t>(skipRemaining_));
                if (skip < frames) {
                    std::memmove(pcm_.data(), pcm_.data() + skip,
                                 (frames - skip) * sizeof(std::int16_t));
                }
                frames -= skip;
                skipRemaining_ -= static_cast<std::int64_t>(skip);
            }
            if (frames > static_cast<std::size_t>(remainingFrames_)) {
                frames = static_cast<std::size_t>(remainingFrames_);
            }
            remainingFrames_ -= static_cast<std::int64_t>(frames);
            pendingIndex_ = 0;
            pendingCount_ = frames;
            return true;
        }
    }

    File file_;
    std::int64_t fileSize_ = 0;
    OpusStreamInfo info_{};
    OpusDecoder* decoder_ = nullptr;
    OggPage page_;
    bool havePage_ = false;
    std::size_t segmentIndex_ = 0;
    std::size_t payloadOffset_ = 0;
    std::vector<std::uint8_t> packet_;
    std::array<std::int16_t, kOpusMaxFrameSamples * 2> pcm_{};
    std::size_t pendingIndex_ = 0;
    std::size_t pendingCount_ = 0;
    std::int64_t totalFrames_ = 0;
    std::int64_t remainingFrames_ = 0;
    std::int64_t skipRemaining_ = 0;
};

/// Durations and rates without a decode.
MediaInfo probeImpl(const std::string& path) {
    MediaInfo info;

    File file(path);
    if (!file.isOpen()) return info;

    std::uint8_t magic[4];
    if (std::fread(magic, 1, sizeof(magic), file.get()) != sizeof(magic)) return info;

    if (std::memcmp(magic, "RIFF", 4) == 0) {
        WavFormat format;
        if (!readWavFormat(file.get(), &format)) return info;
        info.valid = true;
        info.format = format.bits == 24 ? OutputFormat::Wav24 : OutputFormat::Wav16;
        info.sampleRate = format.sampleRate;
        info.channels = format.channels;
        const std::int64_t frames = static_cast<std::int64_t>(format.dataSize / format.blockAlign());
        if (frames > kMaxTrackFrames) return info;
        info.durationMs = framesToMs(frames);
    } else if (std::memcmp(magic, "OggS", 4) == 0) {
        OpusStreamInfo stream;
        if (!readOpusInfo(path, &stream)) return info;
        info.valid = true;
        info.format = OutputFormat::OggOpus;
        info.sampleRate = kSampleRate;
        info.channels = stream.channels;
        info.durationMs = framesToMs(stream.totalFrames);
    } else {
        return info;
    }

    const std::int64_t bytes = file.size();
    if (bytes > 0 && info.durationMs > 0) {
        const double seconds = static_cast<double>(info.durationMs) / 1000.0;
        const double kbps = static_cast<double>(bytes) * 8.0 / seconds / 1000.0;
        info.bitrateKbps =
            static_cast<int>(std::lround(std::clamp(kbps, 0.0, 2147483647.0)));
    }
    return info;
}

} // namespace

MediaInfo probe(const std::string& path) { return probeImpl(path); }

bool analyse(const std::string& path, int buckets, std::vector<float>& peaks, MediaInfo* info) {
    peaks.clear();
    const MediaInfo meta = probeImpl(path);
    if (info != nullptr) *info = meta;
    if (!meta.valid || meta.sampleRate != kSampleRate) return false;

    const int count = std::clamp(buckets, 8, 1024);
    peaks.assign(static_cast<std::size_t>(count), 0.0f);

    std::int64_t total = 0;
    WavSource wav;
    OpusSource opus;
    const bool isWav = meta.format != OutputFormat::OggOpus;
    if (isWav) {
        if (!wav.open(path)) return false;
        total = wav.totalFrames();
    } else {
        if (!opus.open(path)) return false;
        total = opus.totalFrames();
    }
    if (total <= 0) return false;

    std::array<std::int16_t, kFrameSize> frame{};
    std::int64_t position = 0;
    for (;;) {
        const std::size_t got = isWav ? wav.read(frame.data(), frame.size())
                                      : opus.read(frame.data(), frame.size());
        if (got == 0) break;
        for (std::size_t i = 0; i < got; ++i, ++position) {
            const std::size_t bucket = static_cast<std::size_t>(
                (position * count) / (total > 0 ? total : 1));
            if (bucket >= peaks.size()) continue;
            const float value =
                std::fabs(static_cast<float>(frame[i]) / 32768.0f);
            peaks[bucket] = std::max(peaks[bucket], value);
        }
    }
    return position > 0;
}

bool render(const std::string& input, const std::string& output, OutputFormat format,
            int bitrateBps, bool voipApplication, const DspTuning& tuning, std::string* error) {
    const auto fail = [error](const std::string& message) {
        if (error != nullptr) *error = message;
        return false;
    };

    const MediaInfo meta = probeImpl(input);
    if (!meta.valid) return fail("not a WAV or Ogg/Opus file");
    if (meta.sampleRate != kSampleRate) {
        return fail("offline re-render needs a 48 kHz source");
    }

    const bool isWav = meta.format != OutputFormat::OggOpus;
    WavSource wavSource;
    OpusSource opusSource;
    if (isWav) {
        if (!wavSource.open(input)) return fail("could not read the source WAV");
    } else {
        if (!opusSource.open(input)) return fail("could not read the source Opus stream");
    }

    DspChain chain;
    chain.setTuning(sanitize(tuning));
    chain.applyPendingTuning();

    const bool useOgg = format == OutputFormat::OggOpus;
    OpusEncoder* encoder = nullptr;
    OggOpusWriter ogg;
    WavWriter wav;

    if (useOgg) {
        int opusError = OPUS_OK;
        encoder = opus_encoder_create(kSampleRate, 1,
                                      voipApplication ? OPUS_APPLICATION_VOIP : OPUS_APPLICATION_AUDIO,
                                      &opusError);
        if (opusError != OPUS_OK || encoder == nullptr) return fail("could not open the Opus encoder");

        opus_encoder_ctl(encoder, OPUS_SET_BITRATE(std::clamp(bitrateBps, 6000, 510000)));
        opus_encoder_ctl(encoder, OPUS_SET_VBR(1));
        opus_encoder_ctl(encoder, OPUS_SET_COMPLEXITY(10));
        opus_encoder_ctl(encoder, OPUS_SET_SIGNAL(voipApplication ? OPUS_SIGNAL_VOICE : OPUS_SIGNAL_MUSIC));

        int lookahead = 0;
        opus_encoder_ctl(encoder, OPUS_GET_LOOKAHEAD(&lookahead));
        if (!ogg.open(output, 1, kSampleRate, lookahead, 0x53756901u)) {
            opus_encoder_destroy(encoder);
            return fail("could not open the output container");
        }
    } else {
        const int bits = format == OutputFormat::Wav24 ? 24 : 16;
        if (!wav.open(output, kSampleRate, 1, bits)) return fail("could not open the output WAV");
    }

    std::array<std::int16_t, kFrameSize> frame{};
    std::array<unsigned char, kMaxOpusPacket> packet{};
    bool ok = true;

    for (;;) {
        const std::size_t got = isWav ? wavSource.read(frame.data(), frame.size())
                                      : opusSource.read(frame.data(), frame.size());
        if (got == 0) break;
        // DSP works on fixed 480-sample frames; only real samples reach the output.
        if (got < frame.size()) {
            std::fill(frame.begin() + static_cast<std::ptrdiff_t>(got), frame.end(), 0);
        }

        chain.process(frame.data(), nullptr);

        if (useOgg) {
            const int bytes = opus_encode(encoder, frame.data(), static_cast<int>(frame.size()),
                                          packet.data(), static_cast<opus_int32>(packet.size()));
            // The final partial frame is trimmed by the Ogg granule position.
            const int samples = static_cast<int>(got);
            if (bytes < 0 || !ogg.writePacket(packet.data(), static_cast<std::size_t>(bytes), samples)) {
                ok = false;
                break;
            }
        } else if (!wav.writeFrames(frame.data(), got)) {
            ok = false;
            break;
        }
    }

    if (useOgg) {
        ogg.close();
        if (encoder != nullptr) opus_encoder_destroy(encoder);
    } else {
        wav.close();
    }

    if (!ok) return fail("encoding failed part way through");
    return true;
}

} // namespace sui
