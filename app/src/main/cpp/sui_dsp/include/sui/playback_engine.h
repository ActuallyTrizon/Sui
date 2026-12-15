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

// Sonic's own opaque handle, spelled here so sonic.h stays out of the header.
struct sonicStreamStruct;
typedef struct sonicStreamStruct* SonicStream;

namespace sui {

/// Playback speed range offered by the player UI.
inline constexpr float kMinPlaybackSpeed = 0.5f;
inline constexpr float kMaxPlaybackSpeed = 2.0f;

/**
 * Native playback engine: decode -> optional time stretch -> Oboe output.
 *
 * One decoder thread reads `kChunk` mono 48 kHz frames at a time, runs them
 * through Sonic when the speed is not 1.0, and pushes them into a lock-free
 * ring. Oboe's callback only drains that ring, so the real-time side never
 * decodes, allocates or locks.
 *
 * The ring is deliberately short (80 ms). It has to absorb decode jitter, and
 * whatever it holds when the playhead is moved or an A-B loop wraps is audio
 * that will be thrown away, so a long buffer would cost seek precision for no
 * benefit.
 *
 * Position is reported as "where the listener is", not "where the decoder is":
 * it advances with the samples that were actually handed to the output stream.
 * At a speed other than 1.0 the source advances faster than the output, which
 * is why the reported position is scaled by the speed.
 */
class PlaybackEngine {
public:
    PlaybackEngine();
    ~PlaybackEngine();

    PlaybackEngine(const PlaybackEngine&) = delete;
    PlaybackEngine& operator=(const PlaybackEngine&) = delete;

    /// Opens `path` and starts the decoder thread. Fails on an unsupported file.
    bool open(const std::string& path, std::string* error = nullptr);
    void close();

    [[nodiscard]] bool isOpen() const noexcept { return source_.isOpen(); }
    [[nodiscard]] std::int64_t durationMs() const noexcept { return source_.durationMs(); }

    void play();
    void pause();
    [[nodiscard]] bool isPlaying() const noexcept { return playing_.load(std::memory_order_relaxed); }
    [[nodiscard]] bool isEnded() const noexcept { return ended_.load(std::memory_order_relaxed); }

    /// Sample-accurate jump. Safe from any thread; the decoder performs it.
    bool seekTo(std::int64_t ms);

    /// 0.5x - 2.0x with the pitch preserved. Returns the value actually applied.
    float setSpeed(float speed);
    [[nodiscard]] float speed() const noexcept { return speed_.load(std::memory_order_relaxed); }

    /// A-B loop in milliseconds. `endMs <= startMs` or negatives clear the region.
    void setLoop(std::int64_t startMs, std::int64_t endMs);

    /// Where the listener is, in milliseconds.
    [[nodiscard]] std::int64_t positionMs() const noexcept;

    /// Smoothed RMS of what was played, normalised to [0, 1].
    [[nodiscard]] float amplitude() const noexcept {
        return amplitude_.load(std::memory_order_relaxed);
    }

    /// Frames waiting in the output ring, for the player's buffer indicator.
    [[nodiscard]] int bufferedMs() const noexcept {
        return static_cast<int>(out_.availableRead() * 1000 / kSampleRate);
    }

    /// Oboe output callback. Never allocates, locks or blocks.
    void pull(std::int16_t* dst, int frames) noexcept;

    [[nodiscard]] std::string lastError() const;

private:
    void decoderLoop();
    void drainSonic();
    void performSeek(std::int64_t ms);

    PlaybackSource source_;

    // 80 ms of look-ahead.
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
    // Only the decoder waits on this; the audio callback never touches it.
    std::mutex gateMutex_;
    std::condition_variable gate_;

    SonicStream sonic_ = nullptr;
    float sonicSpeed_ = 1.0f;

    mutable std::mutex errorMutex_;
    std::string error_;

    // Guards the position bookkeeping (seek base, played frames, speed) so a
    // speed change rebases the playhead atomically with respect to seeks.
    mutable std::mutex positionMutex_;
};

} // namespace sui
