#include "sui/media_io.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <vector>

#include <opus.h>

#include "sui/dsp_chain.h"
#include "sui/ogg_muxer.h"
#include "sui/wav_writer.h"

namespace sui {
namespace {

constexpr std::uint16_t kMaxOpusPacket = 1276;
// Opus packets can carry up to 120 ms (5760 samples at 48 kHz); two channels
// because the decoder always produces the channel count from `OpusHead`.
constexpr int kOpusMaxFrameSamples = 5760;
constexpr std::size_t kProbeTailBytes = 64 * 1024;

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

/// Owns a `FILE*` so every early return closes it.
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
        const long here = std::ftell(file_);
        if (here < 0) return 0;
        if (std::fseek(file_, 0, SEEK_END) != 0) return 0;
        const long end = std::ftell(file_);
        std::fseek(file_, here, SEEK_SET);
        return end < 0 ? 0 : static_cast<std::int64_t>(end);
    }

private:
    FILE* file_ = nullptr;
};

// ---------------------------------------------------------------------------
// WAV
// ---------------------------------------------------------------------------

struct WavFormat {
    int sampleRate = 0;
    int channels = 0;
    int bits = 0;
    long dataOffset = 0;
    std::uint32_t dataSize = 0;

    [[nodiscard]] std::uint32_t blockAlign() const {
        return static_cast<std::uint32_t>(channels * bits / 8);
    }
};

bool readWavFormat(FILE* file, WavFormat* out) {
    std::uint8_t riff[12];
    if (std::fseek(file, 0, SEEK_SET) != 0) return false;
    if (std::fread(riff, 1, sizeof(riff), file) != sizeof(riff)) return false;
    if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) return false;

    bool haveFormat = false;
    for (;;) {
        std::uint8_t chunk[8];
        if (std::fread(chunk, 1, sizeof(chunk), file) != sizeof(chunk)) return false;
        const std::uint32_t size = le32(chunk + 4);
        const long body = std::ftell(file);
        if (body < 0) return false;

        if (std::memcmp(chunk, "fmt ", 4) == 0) {
            std::uint8_t fmt[16];
            if (size < sizeof(fmt) || std::fread(fmt, 1, sizeof(fmt), file) != sizeof(fmt)) {
                return false;
            }
            const std::uint16_t audioFormat = le16(fmt);
            const std::uint16_t channels = le16(fmt + 2);
            const std::uint32_t rate = le32(fmt + 4);
            const std::uint16_t bits = le16(fmt + 14);
            // 1 = PCM, 0xFFFE = WAVE_FORMAT_EXTENSIBLE with a PCM sub-format;
            // both are what recorders produce for 16/24-bit integer audio.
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
            out->dataSize = size;
            return true;
        }

        // Chunks are word aligned: an odd size is followed by one pad byte.
        const long next = body + static_cast<long>(size) + static_cast<long>(size & 1u);
        if (std::fseek(file, next, SEEK_SET) != 0) return false;
    }
}

/// Streams 16/24-bit PCM as mono 48 kHz int16. Stereo is downmixed.
class WavSource {
public:
    bool open(const std::string& path) {
        if (!file_.open(path)) return false;
        if (!readWavFormat(file_.get(), &format_)) return false;
        if (format_.sampleRate != kSampleRate) return false;
        if (std::fseek(file_.get(), format_.dataOffset, SEEK_SET) != 0) return false;

        totalFrames_ = static_cast<std::int64_t>(format_.dataSize / format_.blockAlign());
        remaining_ = totalFrames_;
        return true;
    }

    [[nodiscard]] std::int64_t totalFrames() const noexcept { return totalFrames_; }
    [[nodiscard]] const WavFormat& format() const noexcept { return format_; }

    /// Reads up to `frames` mono samples; returns how many were produced.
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
                    // Sign-extend the 24-bit sample before scaling to 16-bit;
                    // without this, a negative sample reads as a large positive
                    // value and mixed-sign stereo sums clip.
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

// ---------------------------------------------------------------------------
// Ogg / Opus
// ---------------------------------------------------------------------------

struct OpusStreamInfo {
    int channels = 0;
    std::uint32_t preSkip = 0;
    std::int64_t totalFrames = 0; // granule position minus pre-skip
};

/// Last granule position in the file, read from the tail rather than by
/// walking every page.
std::int64_t lastGranulePosition(FILE* file) {
    const std::int64_t size = [&] {
        const long here = std::ftell(file);
        if (here < 0) return static_cast<std::int64_t>(0);
        std::fseek(file, 0, SEEK_END);
        const long end = std::ftell(file);
        std::fseek(file, here, SEEK_SET);
        return end < 0 ? static_cast<std::int64_t>(0) : static_cast<std::int64_t>(end);
    }();
    if (size < 27) return -1;

    const std::int64_t start = size > static_cast<std::int64_t>(kProbeTailBytes)
                                   ? size - static_cast<std::int64_t>(kProbeTailBytes)
                                   : 0;
    std::vector<std::uint8_t> tail(static_cast<std::size_t>(size - start));
    if (std::fseek(file, static_cast<long>(start), SEEK_SET) != 0) return -1;
    if (std::fread(tail.data(), 1, tail.size(), file) != tail.size()) return -1;

    for (std::int64_t i = static_cast<std::int64_t>(tail.size()) - 27; i >= 0; --i) {
        if (std::memcmp(tail.data() + i, "OggS", 4) == 0) {
            return static_cast<std::int64_t>(le64(tail.data() + i + 6));
        }
    }
    return -1;
}

/// Reads the first packet (`OpusHead`) of the stream.
bool readOpusHead(FILE* file, OpusStreamInfo* out) {
    if (std::fseek(file, 0, SEEK_SET) != 0) return false;

    std::uint8_t header[27];
    if (std::fread(header, 1, sizeof(header), file) != sizeof(header)) return false;
    if (std::memcmp(header, "OggS", 4) != 0) return false;

    const std::uint8_t segments = header[26];
    std::array<std::uint8_t, 255> lacing{};
    if (std::fread(lacing.data(), 1, segments, file) != segments) return false;

    std::vector<std::uint8_t> packet;
    std::size_t index = 0;
    while (index < segments) {
        const std::uint8_t length = lacing[index++];
        const std::size_t at = packet.size();
        packet.resize(at + length);
        if (length > 0 && std::fread(packet.data() + at, 1, length, file) != length) return false;
        if (length < 255) break;
    }

    if (packet.size() < 19 || std::memcmp(packet.data(), "OpusHead", 8) != 0) return false;
    const int version = packet[8];
    if (version > 15) return false; // 0..15 per RFC 7845
    out->channels = packet[9];
    out->preSkip = le16(packet.data() + 10);
    if (out->channels < 1 || out->channels > 2) return false;
    return true;
}

bool readOpusInfo(const std::string& path, OpusStreamInfo* out) {
    File file(path);
    if (!file.isOpen()) return false;
    if (!readOpusHead(file.get(), out)) return false;
    const std::int64_t granule = lastGranulePosition(file.get());
    if (granule <= 0) return false;
    out->totalFrames = std::max<std::int64_t>(0, granule - static_cast<std::int64_t>(out->preSkip));
    return true;
}

/// Walks pages and hands out complete Opus packets, which are then decoded.
class OpusSource {
public:
    bool open(const std::string& path) {
        if (!file_.open(path)) return false;
        if (!readOpusHead(file_.get(), &info_)) return false;

        int error = OPUS_OK;
        decoder_ = opus_decoder_create(kSampleRate, info_.channels, &error);
        if (error != OPUS_OK || decoder_ == nullptr) return false;

        const std::int64_t granule = lastGranulePosition(file_.get());
        if (granule <= 0) return false;
        info_.totalFrames = std::max<std::int64_t>(0, granule - static_cast<std::int64_t>(info_.preSkip));
        totalFrames_ = info_.totalFrames;
        remainingFrames_ = totalFrames_;
        skipRemaining_ = static_cast<std::int64_t>(info_.preSkip);

        // The header packet was consumed while reading `OpusHead`; restart the
        // page walk from the beginning and skip header packets by name.
        if (std::fseek(file_.get(), 0, SEEK_SET) != 0) return false;
        segmentIndex_ = 0;
        segmentCount_ = 0;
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
    bool readPageHeader() {
        std::uint8_t header[27];
        if (std::fread(header, 1, sizeof(header), file_.get()) != sizeof(header)) return false;
        if (std::memcmp(header, "OggS", 4) != 0) return false;
        const std::uint8_t segments = header[26];
        if (std::fread(lacing_.data(), 1, segments, file_.get()) != segments) return false;
        segmentCount_ = segments;
        segmentIndex_ = 0;
        return true;
    }

    /// Assembles the next packet payload. Returns false at end of stream.
    bool nextPacket() {
        packet_.clear();
        for (;;) {
            if (segmentIndex_ >= segmentCount_ && !readPageHeader()) return false;
            while (segmentIndex_ < segmentCount_) {
                const std::uint8_t length = lacing_[segmentIndex_++];
                const std::size_t at = packet_.size();
                packet_.resize(at + length);
                if (length > 0 &&
                    std::fread(packet_.data() + at, 1, length, file_.get()) != length) {
                    return false;
                }
                if (length < 255) return !packet_.empty();
            }
            // Page ended mid-packet: continue on the next page.
        }
    }

    bool decodeNextPacket() {
        if (remainingFrames_ <= 0) return false;
        for (;;) {
            if (!nextPacket()) return false;
            // `OpusHead` and `OpusTags` are not audio.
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
            // Drop the encoder lookahead (`preSkip`) so the decoded timeline
            // matches the source.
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
            // Stop at the final granule position rather than the last packet.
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
    OpusStreamInfo info_{};
    OpusDecoder* decoder_ = nullptr;
    std::array<std::uint8_t, 255> lacing_{};
    int segmentCount_ = 0;
    int segmentIndex_ = 0;
    std::vector<std::uint8_t> packet_;
    std::array<std::int16_t, kOpusMaxFrameSamples * 2> pcm_{};
    std::size_t pendingIndex_ = 0;
    std::size_t pendingCount_ = 0;
    std::int64_t totalFrames_ = 0;
    std::int64_t remainingFrames_ = 0;
    std::int64_t skipRemaining_ = 0;
};

/// Durations / rates without a decode. Used for both the early rejection path
/// and the library metadata.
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
        info.durationMs = frames * 1000 / format.sampleRate;
    } else if (std::memcmp(magic, "OggS", 4) == 0) {
        OpusStreamInfo stream;
        if (!readOpusInfo(path, &stream)) return info;
        info.valid = true;
        info.format = OutputFormat::OggOpus;
        info.sampleRate = kSampleRate;
        info.channels = stream.channels;
        info.durationMs = stream.totalFrames * 1000 / kSampleRate;
    } else {
        return info;
    }

    const std::int64_t bytes = file.size();
    if (bytes > 0 && info.durationMs > 0) {
        const double seconds = static_cast<double>(info.durationMs) / 1000.0;
        info.bitrateKbps = static_cast<int>(std::lround(static_cast<double>(bytes) * 8.0 / seconds / 1000.0));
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

    // Both of Sui's own containers can be a source: a WAV take or an Opus
    // recording, decoded back to mono 48 kHz PCM before the enhancement graph.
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

        opus_encoder_ctl(encoder, OPUS_SET_BITRATE(bitrateBps));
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
        // The final partial frame is padded rather than dropped: an offline
        // render has no live clock to stay aligned with.
        if (got < frame.size()) {
            std::fill(frame.begin() + static_cast<std::ptrdiff_t>(got), frame.end(), 0);
        }

        chain.process(frame.data(), nullptr);

        if (useOgg) {
            const int bytes = opus_encode(encoder, frame.data(), static_cast<int>(frame.size()),
                                          packet.data(), static_cast<opus_int32>(packet.size()));
            if (bytes < 0 || !ogg.writePacket(packet.data(), static_cast<std::size_t>(bytes),
                                              static_cast<int>(frame.size()))) {
                ok = false;
                break;
            }
        } else if (!wav.writeFrames(frame.data(), frame.size())) {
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
