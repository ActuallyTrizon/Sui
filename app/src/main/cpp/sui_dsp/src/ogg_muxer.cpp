#include "sui/ogg_muxer.h"

#include <array>
#include <cstring>

namespace sui {
namespace {

// Ogg CRC-32: polynomial 0x04C11DB7, MSB first, no input/output reflection,
// initial value 0, no final XOR. This is not the zlib CRC, and getting it wrong
// produces files that every decoder rejects, so it is spelled out here.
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

constexpr std::array<std::uint32_t, 256> kCrcTable = makeCrcTable();

std::uint32_t oggCrc(const std::uint8_t* data, std::size_t size) {
    std::uint32_t crc = 0;
    for (std::size_t i = 0; i < size; ++i) {
        crc = (crc << 8) ^ kCrcTable[((crc >> 24) ^ data[i]) & 0xFF];
    }
    return crc;
}

constexpr std::uint8_t kFlagBos = 0x02;
constexpr std::uint8_t kFlagEos = 0x04;

/// Flush a page once it reaches this many payload bytes. Small enough that a
/// crash loses at most a fraction of a second, large enough that the 27-byte
/// page header does not dominate a 32 kbps stream.
constexpr std::size_t kTargetPageBytes = 4096;

void putLe32(std::uint8_t* dst, std::uint32_t value) {
    dst[0] = static_cast<std::uint8_t>(value & 0xFF);
    dst[1] = static_cast<std::uint8_t>((value >> 8) & 0xFF);
    dst[2] = static_cast<std::uint8_t>((value >> 16) & 0xFF);
    dst[3] = static_cast<std::uint8_t>((value >> 24) & 0xFF);
}

void putLe64(std::uint8_t* dst, std::uint64_t value) {
    for (int i = 0; i < 8; ++i) {
        dst[i] = static_cast<std::uint8_t>((value >> (8 * i)) & 0xFF);
    }
}

std::size_t lacingCount(std::size_t packetSize) {
    // A packet whose size is an exact multiple of 255 still needs a zero
    // terminator segment, otherwise the next packet is glued onto it.
    return packetSize / 255 + 1;
}

constexpr char kOpusHeadMagic[8] = {'O', 'p', 'u', 's', 'H', 'e', 'a', 'd'};
constexpr char kOpusTagsMagic[8] = {'O', 'p', 'u', 's', 'T', 'a', 'g', 's'};

} // namespace

OggOpusWriter::~OggOpusWriter() {
    if (file_ != nullptr) {
        close();
    }
}

bool OggOpusWriter::open(const std::string& path, int channels, std::uint32_t sampleRate,
                         std::int32_t preSkip, std::uint32_t serial) {
    close();

    file_ = std::fopen(path.c_str(), "wb");
    if (file_ == nullptr) {
        return false;
    }

    channels_ = channels;
    serial_ = serial;
    sequence_ = 0;
    granulePos_ = preSkip > 0 ? preSkip : 0;
    packetSamples_ = 0;
    bytesWritten_ = 0;
    packetsWritten_ = 0;
    pending_.clear();
    pendingBytes_ = 0;

    // --- OpusHead (RFC 7845 §5.1) -----------------------------------------
    std::uint8_t head[19];
    std::memcpy(head, kOpusHeadMagic, 8);
    head[8] = 1; // version
    head[9] = static_cast<std::uint8_t>(channels);
    putLe32(&head[10], static_cast<std::uint32_t>(preSkip < 0 ? 0 : preSkip));
    putLe32(&head[14], sampleRate);
    head[18] = 0; // output gain, Q7.8 dB

    const std::uint8_t headLacing[1] = {sizeof(head)};
    if (!writePage(kFlagBos, 0, headLacing, 1, head, sizeof(head))) {
        close();
        return false;
    }

    // --- OpusTags ----------------------------------------------------------
    static const char kEncoderVendor[] = "Sui";
    std::vector<std::uint8_t> tags;
    const std::size_t tagsSize = 8 + 4 + sizeof(kEncoderVendor) + 4;
    tags.resize(tagsSize);
    std::memcpy(&tags[0], kOpusTagsMagic, 8);
    putLe32(&tags[8], static_cast<std::uint32_t>(sizeof(kEncoderVendor)));
    std::memcpy(&tags[12], kEncoderVendor, sizeof(kEncoderVendor));
    putLe32(&tags[12 + sizeof(kEncoderVendor)], 0); // user comment count

    const std::size_t tagSegments = lacingCount(tags.size());
    std::vector<std::uint8_t> tagLacing(tagSegments);
    for (std::size_t i = 0; i < tagSegments; ++i) {
        tagLacing[i] = static_cast<std::uint8_t>(i + 1 == tagSegments ? tags.size() % 255 : 255);
    }
    if (!writePage(0, 0, tagLacing.data(), tagLacing.size(), tags.data(), tags.size())) {
        close();
        return false;
    }

    return true;
}

bool OggOpusWriter::writePacket(const void* data, std::size_t size, int samples) {
    if (file_ == nullptr || size == 0 || size > 8192 || samples <= 0) {
        return false;
    }

    // Keep the page's segment table within the 255 entries the format allows.
    std::size_t segments = 0;
    for (const PendingPacket& p : pending_) {
        segments += lacingCount(p.bytes.size());
    }
    if (!pending_.empty() &&
        (pendingBytes_ + size > kTargetPageBytes || segments + lacingCount(size) > 255)) {
        if (!flushPage(false)) {
            return false;
        }
    }

    PendingPacket packet;
    packet.bytes.resize(size);
    std::memcpy(packet.bytes.data(), data, size);
    packet.samples = samples;
    pending_.push_back(std::move(packet));
    pendingBytes_ += size;

    ++packetsWritten_;
    packetSamples_ += static_cast<std::uint64_t>(samples);
    return true;
}

bool OggOpusWriter::flushPage(bool endOfStream) {
    if (file_ == nullptr) {
        return false;
    }
    if (pending_.empty()) {
        if (!endOfStream) return true;
        // A recording stopped before any audio was encoded still needs a valid
        // EOS page so decoders do not treat the file as truncated.
        return writePage(kFlagEos, granulePos_, nullptr, 0, nullptr, 0);
    }

    std::vector<std::uint8_t> lacing;
    lacing.reserve(pendingBytes_ / 255 + pending_.size());
    std::vector<std::uint8_t> payload;
    payload.reserve(pendingBytes_);

    for (const PendingPacket& packet : pending_) {
        const std::size_t count = lacingCount(packet.bytes.size());
        for (std::size_t i = 0; i < count; ++i) {
            const std::size_t remaining = packet.bytes.size() - i * 255;
            lacing.push_back(static_cast<std::uint8_t>(remaining >= 255 ? 255 : remaining));
        }
        payload.insert(payload.end(), packet.bytes.begin(), packet.bytes.end());
    }

    granulePos_ += static_cast<std::int64_t>(packetSamples_);
    const std::uint8_t flags = endOfStream ? kFlagEos : 0;

    const bool ok = writePage(flags, granulePos_, lacing.data(), lacing.size(), payload.data(),
                              payload.size());
    pending_.clear();
    pendingBytes_ = 0;
    packetSamples_ = 0;
    return ok;
}

bool OggOpusWriter::writePage(std::uint8_t headerType, std::int64_t granulePos,
                              const std::uint8_t* lacing, std::size_t lacingCount,
                              const std::uint8_t* payload, std::size_t payloadSize) {
    if (file_ == nullptr || lacingCount > 255) {
        return false;
    }

    std::vector<std::uint8_t> page;
    page.resize(27 + lacingCount + payloadSize);
    std::uint8_t* p = page.data();

    std::memcpy(p, "OggS", 4);
    p[4] = 0; // stream structure version
    p[5] = headerType;
    putLe64(&p[6], static_cast<std::uint64_t>(granulePos));
    putLe32(&p[14], serial_);
    putLe32(&p[18], sequence_);
    putLe32(&p[22], 0); // checksum placeholder
    p[26] = static_cast<std::uint8_t>(lacingCount);
    if (lacingCount > 0) std::memcpy(&p[27], lacing, lacingCount);
    if (payloadSize > 0) std::memcpy(&p[27 + lacingCount], payload, payloadSize);

    putLe32(&p[22], oggCrc(page.data(), page.size()));

    const std::size_t written = std::fwrite(page.data(), 1, page.size(), file_);
    if (written != page.size()) {
        return false;
    }
    bytesWritten_ += written;
    ++sequence_;
    return true;
}

bool OggOpusWriter::close() {
    if (file_ == nullptr) {
        return true;
    }

    bool ok = flushPage(true);

    if (std::fflush(file_) != 0) ok = false;
    if (std::fclose(file_) != 0) ok = false;
    file_ = nullptr;
    pending_.clear();
    pendingBytes_ = 0;
    return ok;
}

} // namespace sui
