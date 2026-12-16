#include "sui/playback_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <vector>

#include <sonic.h>

namespace sui {
namespace {

using namespace std::chrono_literals;

constexpr int kChunk = kFrameSize;
constexpr int kSonicBuffer = 4096;

float clampSpeed(float speed) noexcept {
    if (!std::isfinite(speed)) return 1.0f;
    return std::min(std::max(speed, kMinPlaybackSpeed), kMaxPlaybackSpeed);
}

} // namespace

PlaybackEngine::PlaybackEngine() = default;

PlaybackEngine::~PlaybackEngine() { close(); }

bool PlaybackEngine::open(const std::string& path, std::string* error) {
    close();

    std::string reason;
    if (!source_.open(path, &reason)) {
        {
            std::lock_guard<std::mutex> lock(errorMutex_);
            error_ = reason;
        }
        if (error != nullptr) *error = reason;
        return false;
    }

    sonic_ = sonicCreateStream(kSampleRate, 1);
    if (sonic_ == nullptr) {
        source_.close();
        {
            std::lock_guard<std::mutex> lock(errorMutex_);
            error_ = "cannot create the time stretcher";
        }
        if (error != nullptr) *error = "cannot create the time stretcher";
        return false;
    }

    sonicSpeed_ = 1.0f;
    sonicSetSpeed(sonic_, 1.0f);
    sonicSetPitch(sonic_, 1.0f);

    {
        std::lock_guard<std::mutex> lock(positionMutex_);
        out_.reset();
        seekBaseMs_.store(0);
        outputFramesPlayed_.store(0);
    }

    ended_.store(false);
    eof_.store(false);
    playing_.store(false);
    speed_.store(1.0f);
    amplitude_.store(0.0f);
    seekRequestMs_.store(-1);
    seekBaseMs_.store(0);
    loopStartMs_.store(-1);
    loopEndMs_.store(-1);
    {
        std::lock_guard<std::mutex> lock(errorMutex_);
        error_.clear();
    }

    running_.store(true);
    decoder_ = std::thread(&PlaybackEngine::decoderLoop, this);
    return true;
}

void PlaybackEngine::close() {
    if (!running_.exchange(false)) {
        // Nothing was running; still release the source so a failed open leaves
        // no handle behind.
        source_.close();
        if (sonic_ != nullptr) {
            sonicDestroyStream(sonic_);
            sonic_ = nullptr;
        }
        return;
    }

    {
        std::lock_guard<std::mutex> lock(gateMutex_);
        playing_.store(false);
    }
    gate_.notify_all();

    if (decoder_.joinable()) decoder_.join();

    source_.close();
    if (sonic_ != nullptr) {
        sonicDestroyStream(sonic_);
        sonic_ = nullptr;
    }
    out_.reset();
    playing_.store(false);
    ended_.store(false);
    eof_.store(false);
    amplitude_.store(0.0f);
}

void PlaybackEngine::play() {
    if (!source_.isOpen()) return;
    if (ended_.exchange(false)) {
        // Replaying a finished take starts from the beginning rather than from
        // the silent tail.
        seekTo(0);
    }
    playing_.store(true);
    gate_.notify_all();
}

void PlaybackEngine::pause() {
    playing_.store(false);
    amplitude_.store(0.0f);
}

bool PlaybackEngine::seekTo(std::int64_t ms) {
    if (!source_.isOpen()) return false;
    seekRequestMs_.store(std::max<std::int64_t>(0, ms));
    ended_.store(false);
    eof_.store(false);
    gate_.notify_all();
    return true;
}

float PlaybackEngine::setSpeed(float speed) {
    const float clamped = clampSpeed(speed);
    {
        std::lock_guard<std::mutex> lock(positionMutex_);
        const float old = speed_.load(std::memory_order_relaxed);
        if (clamped != old) {
            // Rebase the listener position at the old speed before switching, so
            // changing speed never rescales the part already played.
            const double played =
                static_cast<double>(outputFramesPlayed_.load(std::memory_order_relaxed));
            const double base = static_cast<double>(seekBaseMs_.load(std::memory_order_relaxed));
            const double currentMs = base + played * old * 1000.0 / kSampleRate;
            seekBaseMs_.store(static_cast<std::int64_t>(currentMs));
            outputFramesPlayed_.store(0);
            speed_.store(clamped);
        }
    }
    gate_.notify_all();
    return clamped;
}

void PlaybackEngine::setLoop(std::int64_t startMs, std::int64_t endMs) {
    if (startMs < 0 || endMs <= startMs) {
        loopStartMs_.store(-1);
        loopEndMs_.store(-1);
        return;
    }
    loopStartMs_.store(startMs);
    loopEndMs_.store(endMs);
}

std::int64_t PlaybackEngine::positionMs() const noexcept {
    if (!source_.isOpen()) return 0;
    double played = 0.0;
    double base = 0.0;
    double speed = 1.0;
    {
        std::lock_guard<std::mutex> lock(positionMutex_);
        played = static_cast<double>(outputFramesPlayed_.load(std::memory_order_relaxed));
        base = static_cast<double>(seekBaseMs_.load(std::memory_order_relaxed));
        speed = static_cast<double>(speed_.load(std::memory_order_relaxed));
    }
    // Output frames are slowed down or sped up by Sonic, so the source position
    // advances by (played * speed) from the last seek or speed change.
    const double sourceMs = base + played * speed * 1000.0 / kSampleRate;
    const double duration = static_cast<double>(source_.durationMs());
    return static_cast<std::int64_t>(std::min(sourceMs, duration));
}

std::string PlaybackEngine::lastError() const {
    std::lock_guard<std::mutex> lock(errorMutex_);
    return error_;
}

void PlaybackEngine::performSeek(std::int64_t ms) {
    // Ask the output callback to drop what is buffered, then wait (briefly) for
    // it to do so. Without the handshake the ring would replay up to 80 ms of
    // the audio the listener just skipped past.
    discardPending_.store(true);
    discardRequested_.store(true);

    // The callback runs every few milliseconds, so this is a very short wait in
    // practice; the timeout only protects against a stream that never ticks.
    const auto deadline = std::chrono::steady_clock::now() + 60ms;
    while (discardPending_.load() && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(1ms);
    }

    if (!source_.seekTo(ms)) {
        std::lock_guard<std::mutex> lock(errorMutex_);
        error_ = "seek failed";
    }
    if (sonic_ != nullptr) sonicFlushStream(sonic_);

    {
        std::lock_guard<std::mutex> lock(positionMutex_);
        seekBaseMs_.store(std::max<std::int64_t>(0, ms));
        outputFramesPlayed_.store(0);
    }
    ended_.store(false);
    eof_.store(false);
}

void PlaybackEngine::drainSonic() {
    std::int16_t buffer[kSonicBuffer];
    for (;;) {
        const int available = sonicSamplesAvailable(sonic_);
        if (available <= 0) return;
        // Only move what the ring can take, so Sonic's own buffer applies the
        // back pressure instead of the ring silently dropping audio.
        const std::size_t free = out_.availableWrite();
        if (free == 0) return;
        const int take = static_cast<int>(
            std::min<std::size_t>(static_cast<std::size_t>(available),
                                  std::min<std::size_t>(free, sizeof(buffer) / sizeof(buffer[0]))));
        if (take <= 0) return;
        const int got = sonicReadShortFromStream(sonic_, buffer, take);
        if (got <= 0) return;
        out_.write(buffer, static_cast<std::size_t>(got));
    }
}

void PlaybackEngine::decoderLoop() {
    std::int16_t chunk[kChunk];

    while (running_.load(std::memory_order_relaxed)) {
        // Seek requests are served whether or not the engine is playing, so the
        // playhead can be moved while paused without a stale position.
        const std::int64_t requested = seekRequestMs_.exchange(-1);
        if (requested >= 0) {
            performSeek(requested);
            continue;
        }

        if (!playing_.load(std::memory_order_relaxed)) {
            std::unique_lock<std::mutex> lock(gateMutex_);
            gate_.wait_for(lock, 20ms);
            continue;
        }

        const float speed = speed_.load(std::memory_order_relaxed);
        if (speed != sonicSpeed_ && sonic_ != nullptr) {
            sonicSetSpeed(sonic_, speed);
            sonicSpeed_ = speed;
        }

        // A-B loop: wrap before reading past the B point.
        const std::int64_t loopStart = loopStartMs_.load(std::memory_order_relaxed);
        const std::int64_t loopEnd = loopEndMs_.load(std::memory_order_relaxed);
        if (loopStart >= 0 && loopEnd > loopStart && source_.positionMs() >= loopEnd) {
            performSeek(loopStart);
            continue;
        }

        // End of file: let Sonic's buffered tail and the ring finish draining
        // before reporting ended, so the last frames are actually played.
        if (eof_.load(std::memory_order_relaxed)) {
            if (sonic_ != nullptr) drainSonic();
            const bool sonicEmpty =
                sonic_ == nullptr || sonicSamplesAvailable(sonic_) <= 0;
            if (sonicEmpty && out_.availableRead() == 0) {
                playing_.store(false);
                ended_.store(true);
            } else {
                std::this_thread::sleep_for(2ms);
            }
            continue;
        }

        // Keep the ring topped up without spinning.
        if (out_.availableWrite() < static_cast<std::size_t>(kChunk)) {
            std::this_thread::sleep_for(2ms);
            continue;
        }

        const int read = source_.read(chunk, kChunk);
        if (read < 0) {
            std::lock_guard<std::mutex> lock(errorMutex_);
            error_ = "decode error";
            playing_.store(false);
            continue;
        }
        if (read == 0) {
            // Source exhausted: flush Sonic's buffered tail and let the loop
            // above drain the ring before reporting ended.
            eof_.store(true);
            if (sonic_ != nullptr) sonicFlushStream(sonic_);
            continue;
        }

        if (speed == 1.0f || sonic_ == nullptr) {
            out_.write(chunk, static_cast<std::size_t>(read));
        } else {
            sonicWriteShortToStream(sonic_, chunk, read);
            drainSonic();
        }
    }
}

void PlaybackEngine::pull(std::int16_t* dst, int frames) noexcept {
    if (dst == nullptr || frames <= 0) return;

    if (discardRequested_.exchange(false)) {
        // Consumer side of the seek handshake: drop everything buffered.
        std::int16_t sink[512];
        while (out_.read(sink, sizeof(sink) / sizeof(sink[0])) > 0) {
        }
        discardPending_.store(false);
    }

    const std::size_t got = out_.read(dst, static_cast<std::size_t>(frames));
    if (got < static_cast<std::size_t>(frames)) {
        // Underrun: silence, never a repeat of stale audio.
        std::memset(dst + got, 0, sizeof(std::int16_t) * (static_cast<std::size_t>(frames) - got));
    }

    if (got > 0) {
        outputFramesPlayed_.fetch_add(got, std::memory_order_relaxed);
        float sumSquares = 0.0f;
        for (std::size_t i = 0; i < got; ++i) {
            const float v = static_cast<float>(dst[i]);
            sumSquares += v * v;
        }
        const float rms = std::sqrt(sumSquares / static_cast<float>(got)) / 32768.0f;
        const float previous = amplitude_.load(std::memory_order_relaxed);
        amplitude_.store(previous + (rms - previous) * 0.4f, std::memory_order_relaxed);
    } else {
        amplitude_.store(0.0f, std::memory_order_relaxed);
    }
}

} // namespace sui
