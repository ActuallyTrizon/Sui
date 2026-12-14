#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>

#include "sui/playback_engine.h"

namespace sui {

/**
 * Oboe output stream for the native playback engine.
 *
 * The callback does exactly one thing: copy up to one buffer of already
 * decoded audio out of the engine's ring, and fill any shortfall with silence.
 * Decoding, seeking and time stretching all happen on the engine's own thread.
 *
 * Low latency is requested first; a device that refuses it gets a power-saving
 * stream instead, because a player must not fail just because an exclusive
 * low-latency path is unavailable.
 */
class OboePlaybackIO : public oboe::AudioStreamDataCallback,
                       public oboe::AudioStreamErrorCallback {
public:
    explicit OboePlaybackIO(PlaybackEngine& engine);
    ~OboePlaybackIO() override;

    OboePlaybackIO(const OboePlaybackIO&) = delete;
    OboePlaybackIO& operator=(const OboePlaybackIO&) = delete;

    /// Opens and starts the output stream. Idempotent while running.
    bool start();
    void stop();

    [[nodiscard]] bool isRunning() const noexcept { return running_.load(); }
    [[nodiscard]] int deviceSampleRate() const noexcept { return deviceRate_; }
    [[nodiscard]] int xrunCount() const;
    [[nodiscard]] std::string lastError() const;

    // --- oboe callbacks ----------------------------------------------------
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    bool openLocked();
    void closeLocked();

    PlaybackEngine& engine_;

    std::shared_ptr<oboe::AudioStream> stream_;

    mutable std::mutex mutex_;
    std::atomic<bool> running_{false};
    std::atomic<bool> restarting_{false};
    std::string lastError_;

    int deviceRate_ = 0;
    int deviceChannels_ = 1;
    bool deviceFloat_ = false;

    // Preallocated scratch for the float-to-int16 conversion path.
    static constexpr int kMaxFrames = 4096;
    std::int16_t staging_[kMaxFrames]{};
};

} // namespace sui
