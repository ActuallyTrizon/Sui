#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>

#include "sui/dsp_tuning.h"
#include "sui/playback_source.h"
#include "sui/ring_buffer.h"

struct sonicStreamStruct;
typedef struct sonicStreamStruct* SonicStream;

namespace sui {

/// Playback speed range offered by the player UI.
inline constexpr float kMinPlaybackSpeed = 0.5f;
inline constexpr float kMaxPlaybackSpeed = 2.0f;

/**
 * Decodes on a worker thread, applies Sonic time stretch, and feeds an
 * 80 ms lock-free ring. The Oboe callback only drains the ring.
 * Position follows the frames handed to the output stream.
 */
class PlaybackEngine {
public:
    PlaybackEngine();
    ~PlaybackEngine();

    PlaybackEngine(const PlaybackEngine&) = delete;
    PlaybackEngine& operator=(const PlaybackEngine&) = delete;

    /// Opens `path` and starts the decoder thread.
    bool open(const std::string& path, std::string* error = nullptr);
    void close();

    [[nodiscard]] bool isOpen() const noexcept { return source_.isOpen(); }
    [[nodiscard]] std::int64_t durationMs() const noexcept { return source_.durationMs(); }

    void play();
    void pause();
    [[nodiscard]] bool isPlaying() const noexcept { return playing_.load(std::memory_order_relaxed); }
    [[nodiscard]] bool isEnded() const noexcept { return ended_.load(std::memory_order_relaxed); }

    /// Thread safe; the decoder performs the seek.
    bool seekTo(std::int64_t ms);

    /// 0.5x to 2.0x with pitch preserved. Returns the applied speed.
    float setSpeed(float speed);
    [[nodiscard]] float speed() const noexcept { return speed_.load(std::memory_order_relaxed); }

    /// A-B loop in ms; end <= start or negative clears it.
    void setLoop(std::int64_t startMs, std::int64_t endMs);

    [[nodiscard]] std::int64_t positionMs() const noexcept;

    [[nodiscard]] float amplitude() const noexcept {
        return amplitude_.load(std::memory_order_relaxed);
    }

    [[nodiscard]] int bufferedMs() const noexcept {
        return static_cast<int>(out_.availableRead() * 1000 / kSampleRate);
    }

    /// Oboe output callback. Does not allocate, lock or block.
    void pull(std::int16_t* dst, int frames) noexcept;

    [[nodiscard]] std::string lastError() const;

    /// Reports an audio output failure and pauses the decoder.
    void reportOutputError(const std::string& message);

private:
    void decoderLoop();
    void drainSonic();
    void performSeek(std::int64_t ms);

    PlaybackSource source_;

    SpscRingBuffer<std::int16_t, kFrameSize * 8> out_{};

    std::atomic<bool> running_{false};
    std::atomic<bool> playing_{false};
    std::atomic<bool> ended_{false};
    std::atomic<bool> eof_{false};
    std::atomic<bool> discardRequested_{false};
    std::atomic<bool> discardPending_{false};
    std::atomic<float> speed_{1.0f};
    std::atomic<float> amplitude_{0.0f};

    std::atomic<std::int64_t> seekRequestMs_{-1};
    std::atomic<std::int64_t> seekBaseMs_{0};
    std::atomic<std::int64_t> loopStartMs_{-1};
    std::atomic<std::int64_t> loopEndMs_{-1};
    std::atomic<std::uint64_t> outputFramesPlayed_{0};

    std::thread decoder_;
    std::mutex gateMutex_;
    std::condition_variable gate_;

    SonicStream sonic_ = nullptr;
    float sonicSpeed_ = 1.0f;

    mutable std::mutex errorMutex_;
    std::string error_;

    mutable std::mutex positionMutex_;
};

} // namespace sui
