#ifndef _FILE_OFFSET_BITS
#define _FILE_OFFSET_BITS 64
#endif

#include "sui/playback_source.h"

#include <sys/types.h>

#include <algorithm>
#include <cstring>

#include <opusfile.h>

#include "sui/dsp_tuning.h"

namespace sui {
namespace {

constexpr std::int64_t kMaxTrackFrames = 48000LL * 60 * 60 * 24 * 365 * 10;

std::uint16_t le16(const std::uint8_t* p) {
    return static_cast<std::uint16_t>(p[0] | (p[1] << 8));
}

std::uint32_t le32(const std::uint8_t* p) {
    return static_cast<std::uint32_t>(p[0]) | (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) | (static_cast<std::uint32_t>(p[3]) << 24);
}

std::int16_t from24(const std::uint8_t* p) {
    std::int32_t value = static_cast<std::int32_t>(static_cast<std::uint32_t>(p[0]) << 8 |
                                                   static_cast<std::uint32_t>(p[1]) << 16 |
                                                   static_cast<std::uint32_t>(p[2]) << 24);
    value >>= 8;
    return static_cast<std::int16_t>(std::clamp<std::int32_t>(value, -32768, 32767));
}

std::int64_t framesToMs(std::int64_t frames) noexcept {
    if (frames <= 0) return 0;
    return (frames / kSampleRate) * 1000 + (frames % kSampleRate) * 1000 / kSampleRate;
}

std::int64_t msToFrames(std::int64_t ms) noexcept {
    if (ms <= 0) return 0;
    return (ms / 1000) * kSampleRate + (ms % 1000) * kSampleRate / 1000;
}

} // namespace

PlaybackSource::~PlaybackSource() { close(); }

bool PlaybackSource::open(const std::string& path, std::string* error) {
    close();
    if (path.empty()) {
        if (error != nullptr) *error = "empty path";
        return false;
    }

    // Match the extension case-insensitively.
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
    bytesRemaining_ = 0;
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

    channels_ = std::max(1, op_channel_count(opus_, -1));
    if (channels_ > 2) {
        if (error != nullptr) *error = "more than two channels";
        return false;
    }
    const ogg_int64_t total = op_pcm_total(opus_, -1);
    if (total > kMaxTrackFrames) {
        if (error != nullptr) *error = "recording is too long";
        return false;
    }
    totalFrames_ = total > 0 ? static_cast<std::int64_t>(total) : 0;
    durationMs_ = framesToMs(totalFrames_);
    kind_ = Kind::Opus;
    return true;
}

bool PlaybackSource::openWav(const std::string& path, std::string* error) {
    file_ = std::fopen(path.c_str(), "rb");
    if (file_ == nullptr) {
        if (error != nullptr) *error = "cannot open file";
        return false;
    }

    if (fseeko(file_, 0, SEEK_END) != 0) {
        if (error != nullptr) *error = "cannot read file";
        return false;
    }
    const off_t end = ftello(file_);
    if (end < 12) {
        if (error != nullptr) *error = "not a WAV file";
        return false;
    }
    fseeko(file_, 0, SEEK_SET);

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
        const off_t body = ftello(file_);
        if (body < 0 || static_cast<std::int64_t>(body) > static_cast<std::int64_t>(end) - 8) {
            break;
        }
        const std::uint32_t size = le32(chunk + 4);
        const std::int64_t next =
            static_cast<std::int64_t>(body) + static_cast<std::int64_t>(size) + (size & 1u);

        if (std::memcmp(chunk, "fmt ", 4) == 0) {
            std::uint8_t fmt[16];
            if (size < sizeof(fmt) ||
                static_cast<std::int64_t>(body) + static_cast<std::int64_t>(sizeof(fmt)) >
                    static_cast<std::int64_t>(end) ||
                std::fread(fmt, 1, sizeof(fmt), file_) != sizeof(fmt)) {
                break;
            }
            const std::uint16_t format = le16(fmt);
            if (format != 1 && format != 0xFFFE) {
                if (error != nullptr) *error = "not PCM audio";
                return false;
            }
            const std::uint16_t channels = le16(fmt + 2);
            if (channels < 1 || channels > 2) {
                if (error != nullptr) *error = "only mono or stereo WAV files play";
                return false;
            }
            channels_ = static_cast<int>(channels);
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
            if (next > static_cast<std::int64_t>(end) || next <= static_cast<std::int64_t>(body)) {
                break;
            }
            if (fseeko(file_, static_cast<off_t>(next), SEEK_SET) != 0) break;
            continue;
        }

        if (std::memcmp(chunk, "data", 4) == 0) {
            if (!haveFormat) break;
            dataOffset_ = static_cast<std::int64_t>(body);
            const std::int64_t available =
                std::max<std::int64_t>(0, static_cast<std::int64_t>(end) - dataOffset_);
            dataBytes_ = std::min<std::int64_t>(static_cast<std::int64_t>(size), available);
            const std::int64_t bytesPerFrame =
                static_cast<std::int64_t>(channels_) * (bits_ / 8);
            totalFrames_ = bytesPerFrame > 0 ? dataBytes_ / bytesPerFrame : 0;
            if (totalFrames_ > kMaxTrackFrames) {
                if (error != nullptr) *error = "recording is too long";
                return false;
            }
            durationMs_ = framesToMs(totalFrames_);
            kind_ = Kind::Wav;
            framesRead_ = 0;
            bytesRemaining_ = dataBytes_;
            return seekTo(0);
        }

        if (next > static_cast<std::int64_t>(end) || next <= static_cast<std::int64_t>(body)) {
            break;
        }
        if (fseeko(file_, static_cast<off_t>(next), SEEK_SET) != 0) break;
    }

    if (error != nullptr) *error = "WAV has no audio data";
    return false;
}

std::int64_t PlaybackSource::positionMs() const noexcept {
    return std::min(framesToMs(framesRead_), durationMs_);
}

std::int64_t PlaybackSource::positionFrames() const noexcept { return framesRead_; }

bool PlaybackSource::seekTo(std::int64_t ms) {
    const std::int64_t clamped = std::clamp<std::int64_t>(ms, 0, durationMs_);
    const std::int64_t frames = std::min(msToFrames(clamped), totalFrames_);

    if (kind_ == Kind::Opus) {
        if (opus_ == nullptr) return false;
        if (op_pcm_seek(opus_, static_cast<ogg_int64_t>(frames)) != 0) return false;
        framesRead_ = frames;
        return true;
    }

    if (kind_ == Kind::Wav) {
        if (file_ == nullptr) return false;
        const std::int64_t bytesPerFrame =
            static_cast<std::int64_t>(channels_) * (bits_ / 8);
        const std::int64_t byteOffset = frames * bytesPerFrame;
        const std::int64_t offset = dataOffset_ + byteOffset;
        if (fseeko(file_, static_cast<off_t>(offset), SEEK_SET) != 0) return false;
        framesRead_ = frames;
        bytesRemaining_ = std::max<std::int64_t>(0, dataBytes_ - byteOffset);
        return true;
    }

    return false;
}

int PlaybackSource::read(std::int16_t* dst, int frames) {
    if (dst == nullptr || frames <= 0) return 0;

    if (kind_ == Kind::Opus) {
        if (opus_ == nullptr) return -1;
        std::int16_t scratch[kFrameSize * 2];
        int produced = 0;
        while (produced < frames) {
            const int want = std::min(kFrameSize, frames - produced);
            const int got = op_read(opus_, scratch, want * channels_, nullptr);
            if (got < 0) return produced > 0 ? produced : -1;
            if (got == 0) break;

            // op_read() returns frames per channel, not interleaved samples.
            const int gotFrames = std::min(got, want);
            if (channels_ == 1) {
                std::memcpy(dst + produced, scratch, sizeof(std::int16_t) * gotFrames);
            } else {
                for (int i = 0; i < gotFrames; ++i) {
                    // Average channels to mono.
                    const int left = scratch[2 * i];
                    const int right = scratch[2 * i + 1];
                    dst[produced + i] = static_cast<std::int16_t>((left + right) / 2);
                }
            }
            produced += gotFrames;
            if (gotFrames < want) break;
        }
        framesRead_ += produced;
        return produced;
    }

    if (kind_ == Kind::Wav) {
        if (file_ == nullptr) return -1;
        const int bytesPerSample = bits_ / 8;
        const int bytesPerFrame = bytesPerSample * channels_;
        if (bytesPerFrame <= 0 || bytesRemaining_ <= 0) return 0;

        std::uint8_t buffer[kFrameSize * 2 * 3];
        const int capacity = static_cast<int>(sizeof(buffer)) / bytesPerFrame;
        int produced = 0;
        while (produced < frames && bytesRemaining_ > 0) {
            const int byData = static_cast<int>(
                std::min<std::int64_t>(bytesRemaining_ / bytesPerFrame, frames - produced));
            if (byData <= 0) break;
            const int want = std::min(std::min(frames - produced, capacity), byData);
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
            bytesRemaining_ -= static_cast<std::int64_t>(gotFrames) * bytesPerFrame;
            if (gotFrames < want) break; // short read: end of file
        }
        framesRead_ += produced;
        return produced;
    }

    return 0;
}

} // namespace sui
