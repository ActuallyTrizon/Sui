#include "sui/playback_source.h"

#include <algorithm>
#include <cstring>

#include <opusfile.h>

#include "sui/dsp_tuning.h"

namespace sui {
namespace {

std::uint16_t le16(const std::uint8_t* p) {
    return static_cast<std::uint16_t>(p[0] | (p[1] << 8));
}

std::uint32_t le32(const std::uint8_t* p) {
    return static_cast<std::uint32_t>(p[0]) | (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) | (static_cast<std::uint32_t>(p[3]) << 24);
}

/// One mono 48 kHz sample from a 24-bit little endian triple.
std::int16_t from24(const std::uint8_t* p) {
    // Sign-extend from 24 to 32 bits, then keep the top 16 bits: a plain shift
    // would round toward negative infinity and add a DC bias to quiet material.
    std::int32_t value = static_cast<std::int32_t>(static_cast<std::uint32_t>(p[0]) << 8 |
                                                   static_cast<std::uint32_t>(p[1]) << 16 |
                                                   static_cast<std::uint32_t>(p[2]) << 24);
    value >>= 8;
    return static_cast<std::int16_t>(std::clamp<std::int32_t>(value, -32768, 32767));
}

} // namespace

PlaybackSource::~PlaybackSource() { close(); }

bool PlaybackSource::open(const std::string& path, std::string* error) {
    close();
    if (path.empty()) {
        if (error != nullptr) *error = "empty path";
        return false;
    }

    // The extension picks the reader; a wrong guess still fails cleanly because
    // both readers validate their magic bytes. Match case-insensitively so a
    // dropped-in `.WAV` still plays.
    bool wav = false;
    if (path.size() > 4) {
        const std::string ext = path.substr(path.size() - 4);
        wav = ext[0] == '.' &&
              (ext[1] == 'w' || ext[1] == 'W') &&
              (ext[2] == 'a' || ext[2] == 'A') &&
              (ext[3] == 'v' || ext[3] == 'V');
    }
    const bool ok = wav ? openWav(path, error) : openOpus(path, error);
    if (!ok) close();
    return ok;
}

void PlaybackSource::close() {
    if (opus_ != nullptr) {
        op_free(opus_);
        opus_ = nullptr;
    }
    closeWav();
    kind_ = Kind::None;
    channels_ = 1;
    totalFrames_ = 0;
    durationMs_ = 0;
    framesRead_ = 0;
    bits_ = 16;
}

void PlaybackSource::closeWav() {
    if (file_ != nullptr) {
        std::fclose(file_);
        file_ = nullptr;
    }
}

bool PlaybackSource::openOpus(const std::string& path, std::string* error) {
    int opusError = 0;
    opus_ = op_open_file(path.c_str(), &opusError);
    if (opus_ == nullptr) {
        if (error != nullptr) *error = opusError == OP_ENOTFORMAT ? "not an Ogg/Opus file"
                                                                  : opusError == OP_EBADHEADER
                                                                        ? "damaged Opus header"
                                                                        : "cannot open file";
        return false;
    }

    // Opus always decodes at 48 kHz; the header's input rate is informational.
    channels_ = std::max(1, op_channel_count(opus_, -1));
    if (channels_ > 2) {
        // The downmix below is written for mono and stereo only, and Sui never
        // writes more than two channels.
        if (error != nullptr) *error = "more than two channels";
        return false;
    }
    const ogg_int64_t total = op_pcm_total(opus_, -1);
    totalFrames_ = total > 0 ? static_cast<std::int64_t>(total) : 0;
    durationMs_ = totalFrames_ * 1000 / kSampleRate;
    kind_ = Kind::Opus;
    return true;
}

bool PlaybackSource::openWav(const std::string& path, std::string* error) {
    file_ = std::fopen(path.c_str(), "rb");
    if (file_ == nullptr) {
        if (error != nullptr) *error = "cannot open file";
        return false;
    }

    std::uint8_t header[12];
    if (std::fread(header, 1, sizeof(header), file_) != sizeof(header) ||
        std::memcmp(header, "RIFF", 4) != 0 || std::memcmp(header + 8, "WAVE", 4) != 0) {
        if (error != nullptr) *error = "not a WAV file";
        return false;
    }

    bool haveFormat = false;
    for (;;) {
        std::uint8_t chunk[8];
        if (std::fread(chunk, 1, sizeof(chunk), file_) != sizeof(chunk)) break;
        const std::uint32_t size = le32(chunk + 4);
        const long body = std::ftell(file_);

        if (std::memcmp(chunk, "fmt ", 4) == 0) {
            std::uint8_t fmt[16];
            if (size < sizeof(fmt) || std::fread(fmt, 1, sizeof(fmt), file_) != sizeof(fmt)) break;
            const std::uint16_t format = le16(fmt);
            if (format != 1 && format != 0xFFFE) {
                if (error != nullptr) *error = "not PCM audio";
                return false;
            }
            channels_ = std::max(1, static_cast<int>(le16(fmt + 2)));
            const std::uint32_t rate = le32(fmt + 4);
            bits_ = static_cast<int>(le16(fmt + 14));
            if (rate != static_cast<std::uint32_t>(kSampleRate)) {
                if (error != nullptr) *error = "only 48 kHz WAV files play";
                return false;
            }
            if (bits_ != 16 && bits_ != 24) {
                if (error != nullptr) *error = "only 16 or 24 bit WAV files play";
                return false;
            }
            haveFormat = true;
            // Chunks are word aligned: an odd size is followed by one pad byte.
            std::fseek(file_, body + static_cast<long>(size + (size & 1)), SEEK_SET);
            continue;
        }

        if (std::memcmp(chunk, "data", 4) == 0) {
            if (!haveFormat) break;
            dataOffset_ = std::ftell(file_);
            if (dataOffset_ < 0) break;
            std::fseek(file_, 0, SEEK_END);
            const long end = std::ftell(file_);
            if (end < 0) break;
            dataBytes_ = std::min<std::int64_t>(size, end - dataOffset_);
            totalFrames_ = dataBytes_ / (static_cast<std::int64_t>(channels_) * (bits_ / 8));
            durationMs_ = totalFrames_ * 1000 / kSampleRate;
            kind_ = Kind::Wav;
            framesRead_ = 0;
            return seekTo(0);
        }

        // Unknown chunk (LIST, bext...): skip its body.
        std::fseek(file_, body + static_cast<long>(size + (size & 1)), SEEK_SET);
    }

    if (error != nullptr) *error = "WAV has no audio data";
    return false;
}

std::int64_t PlaybackSource::positionMs() const noexcept {
    return framesRead_ * 1000 / kSampleRate;
}

bool PlaybackSource::seekTo(std::int64_t ms) {
    const std::int64_t clamped = std::clamp<std::int64_t>(ms, 0, durationMs_);
    const std::int64_t frames = clamped * kSampleRate / 1000;

    if (kind_ == Kind::Opus) {
        if (opus_ == nullptr) return false;
        // op_pcm_seek is sample accurate and handles the pre-skip for us.
        if (op_pcm_seek(opus_, static_cast<ogg_int64_t>(frames)) != 0) return false;
        framesRead_ = frames;
        return true;
    }

    if (kind_ == Kind::Wav) {
        if (file_ == nullptr) return false;
        const std::int64_t offset = dataOffset_ + frames * channels_ * (bits_ / 8);
        if (std::fseek(file_, static_cast<long>(offset), SEEK_SET) != 0) return false;
        framesRead_ = frames;
        return true;
    }

    return false;
}

int PlaybackSource::read(std::int16_t* dst, int frames) {
    if (dst == nullptr || frames <= 0) return 0;

    if (kind_ == Kind::Opus) {
        if (opus_ == nullptr) return -1;
        // op_read wants a buffer that is a whole number of frames, and returns
        // the count for all channels together.
        std::int16_t scratch[kFrameSize * 2];
        int produced = 0;
        while (produced < frames) {
            const int want = std::min(kFrameSize, frames - produced);
            const int got = op_read(opus_, scratch, want * channels_, nullptr);
            if (got < 0) return produced > 0 ? produced : -1;
            if (got == 0) break;

            const int gotFrames = got / channels_;
            if (channels_ == 1) {
                std::memcpy(dst + produced, scratch, sizeof(std::int16_t) * gotFrames);
            } else {
                for (int i = 0; i < gotFrames; ++i) {
                    // Downmix by averaging: Sui records mono, but a stereo file
                    // dropped into the folder still has to play.
                    const int left = scratch[2 * i];
                    const int right = scratch[2 * i + 1];
                    dst[produced + i] = static_cast<std::int16_t>((left + right) / 2);
                }
            }
            produced += gotFrames;
        }
        framesRead_ += produced;
        return produced;
    }

    if (kind_ == Kind::Wav) {
        if (file_ == nullptr) return -1;
        const int bytesPerSample = bits_ / 8;
        const int bytesPerFrame = bytesPerSample * channels_;
        if (bytesPerFrame <= 0) return -1;

        // Read in chunks so a request larger than the scratch buffer is still
        // served in full; callers ask for whatever their buffer holds.
        std::uint8_t buffer[kFrameSize * 2 * 3];
        const int capacity = static_cast<int>(sizeof(buffer)) / bytesPerFrame;
        int produced = 0;
        while (produced < frames) {
            const int want = std::min(frames - produced, capacity);
            const std::size_t gotBytes =
                std::fread(buffer, 1, static_cast<std::size_t>(want * bytesPerFrame), file_);
            const int gotFrames = static_cast<int>(gotBytes) / bytesPerFrame;
            if (gotFrames <= 0) break;

            for (int i = 0; i < gotFrames; ++i) {
                const std::uint8_t* frame = buffer + static_cast<std::size_t>(i) * bytesPerFrame;
                if (channels_ == 1) {
                    dst[produced + i] =
                        bits_ == 24
                            ? from24(frame)
                            : static_cast<std::int16_t>(static_cast<std::uint16_t>(frame[0] |
                                                                                  (frame[1] << 8)));
                } else {
                    int sum = 0;
                    for (int c = 0; c < channels_; ++c) {
                        const std::uint8_t* sample =
                            frame + static_cast<std::size_t>(c) * bytesPerSample;
                        sum += bits_ == 24
                                   ? from24(sample)
                                   : static_cast<std::int16_t>(static_cast<std::uint16_t>(
                                         sample[0] | (sample[1] << 8)));
                    }
                    dst[produced + i] = static_cast<std::int16_t>(sum / channels_);
                }
            }
            produced += gotFrames;
            if (gotFrames < want) break; // short read: end of file
        }
        framesRead_ += produced;
        return produced;
    }

    return 0;
}

} // namespace sui
