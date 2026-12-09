#pragma once

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>

namespace sui {

/**
 * Plain WAV sink for the `Wav16` / `Wav24` output formats.
 *
 * Written with a placeholder RIFF/data size that is patched on close, so the
 * file is always playable even if the recording is interrupted. Runs on the
 * writer thread only.
 */
class WavWriter {
public:
    WavWriter() = default;
    ~WavWriter() { close(); }

    WavWriter(const WavWriter&) = delete;
    WavWriter& operator=(const WavWriter&) = delete;

    /// @param bitsPerSample 16 or 24
    bool open(const std::string& path, std::uint32_t sampleRate, int channels,
              int bitsPerSample) {
        close();
        if (bitsPerSample != 16 && bitsPerSample != 24) return false;
        if (channels < 1 || channels > 2) return false;

        file_ = std::fopen(path.c_str(), "wb");
        if (file_ == nullptr) return false;

        sampleRate_ = sampleRate;
        channels_ = channels;
        bitsPerSample_ = bitsPerSample;
        bytesPerFrame_ = static_cast<std::uint32_t>(channels * bitsPerSample / 8);
        dataBytes_ = 0;

        return writeHeader();
    }

    bool writeFrames(const std::int16_t* interleaved, std::size_t frameCount) {
        if (file_ == nullptr) return false;
        if (bitsPerSample_ == 16) {
            const std::size_t bytes = frameCount * static_cast<std::size_t>(channels_) * 2;
            if (std::fwrite(interleaved, 1, bytes, file_) != bytes) return false;
            dataBytes_ += bytes;
            return true;
        }

        // 24-bit: widen in blocks instead of per byte so the writer thread stays
        // cheap. The frame size is fixed, so a stack block is enough.
        std::int32_t block[512 * 2];
        const std::size_t perBlock = sizeof(block) / sizeof(block[0]);
        std::size_t remaining = frameCount * static_cast<std::size_t>(channels_);
        const std::int16_t* src = interleaved;
        while (remaining > 0) {
            const std::size_t n = remaining < perBlock ? remaining : perBlock;
            for (std::size_t i = 0; i < n; ++i) block[i] = static_cast<std::int32_t>(src[i]) << 8;
            std::uint8_t bytes[512 * 2 * 3];
            for (std::size_t i = 0; i < n; ++i) {
                const std::int32_t v = block[i];
                bytes[i * 3 + 0] = static_cast<std::uint8_t>(v & 0xFF);
                bytes[i * 3 + 1] = static_cast<std::uint8_t>((v >> 8) & 0xFF);
                bytes[i * 3 + 2] = static_cast<std::uint8_t>((v >> 16) & 0xFF);
            }
            if (std::fwrite(bytes, 1, n * 3, file_) != n * 3) return false;
            dataBytes_ += n * 3;
            src += n;
            remaining -= n;
        }
        return true;
    }

    bool close() {
        if (file_ == nullptr) return true;

        bool ok = true;
        // Patch the two size fields now that the payload length is known.
        if (std::fseek(file_, 4, SEEK_SET) == 0) {
            const std::uint32_t riffSize = static_cast<std::uint32_t>(36 + dataBytes_);
            ok = writeLe32(riffSize) && ok;
        } else {
            ok = false;
        }
        if (std::fseek(file_, 40, SEEK_SET) == 0) {
            ok = writeLe32(static_cast<std::uint32_t>(dataBytes_)) && ok;
        } else {
            ok = false;
        }

        if (std::fflush(file_) != 0) ok = false;
        if (std::fclose(file_) != 0) ok = false;
        file_ = nullptr;
        return ok;
    }

    [[nodiscard]] bool isOpen() const noexcept { return file_ != nullptr; }
    [[nodiscard]] std::uint64_t bytesWritten() const noexcept { return dataBytes_; }

private:
    bool writeLe16(std::uint16_t v) {
        const std::uint8_t b[2] = {static_cast<std::uint8_t>(v & 0xFF),
                                   static_cast<std::uint8_t>((v >> 8) & 0xFF)};
        return std::fwrite(b, 1, 2, file_) == 2;
    }

    bool writeLe32(std::uint32_t v) {
        const std::uint8_t b[4] = {static_cast<std::uint8_t>(v & 0xFF),
                                   static_cast<std::uint8_t>((v >> 8) & 0xFF),
                                   static_cast<std::uint8_t>((v >> 16) & 0xFF),
                                   static_cast<std::uint8_t>((v >> 24) & 0xFF)};
        return std::fwrite(b, 1, 4, file_) == 4;
    }

    bool writeHeader() {
        const std::uint32_t byteRate = sampleRate_ * bytesPerFrame_;
        const std::uint16_t blockAlign = static_cast<std::uint16_t>(bytesPerFrame_);

        bool ok = std::fwrite("RIFF", 1, 4, file_) == 4;
        ok = writeLe32(0) && ok;                                    // patched on close
        ok = std::fwrite("WAVEfmt ", 1, 8, file_) == 8 && ok;
        ok = writeLe32(16) && ok;                                   // PCM chunk size
        ok = writeLe16(1) && ok;                                    // PCM
        ok = writeLe16(static_cast<std::uint16_t>(channels_)) && ok;
        ok = writeLe32(sampleRate_) && ok;
        ok = writeLe32(byteRate) && ok;
        ok = writeLe16(blockAlign) && ok;
        ok = writeLe16(static_cast<std::uint16_t>(bitsPerSample_)) && ok;
        ok = std::fwrite("data", 1, 4, file_) == 4 && ok;
        ok = writeLe32(0) && ok;                                    // patched on close
        return ok;
    }

    FILE* file_ = nullptr;
    std::uint32_t sampleRate_ = 48000;
    int channels_ = 1;
    int bitsPerSample_ = 16;
    std::uint32_t bytesPerFrame_ = 2;
    std::uint64_t dataBytes_ = 0;
};

} // namespace sui
