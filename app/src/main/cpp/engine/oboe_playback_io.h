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
 * Oboe output for the playback engine. The callback only copies decoded
 * samples from the engine ring and fills underruns with silence.
 */
class OboePlaybackIO : public oboe::AudioStreamDataCallback,
                       public oboe::AudioStreamErrorCallback {
public:
    explicit OboePlaybackIO(PlaybackEngine& engine);
    ~OboePlaybackIO() override;

    OboePlaybackIO(const OboePlaybackIO&) = delete;
    OboePlaybackIO& operator=(const OboePlaybackIO&) = delete;

    bool start();
    void stop();

    [[nodiscard]] bool isRunning() const noexcept { return running_.load(); }
    [[nodiscard]] int deviceSampleRate() const noexcept { return deviceRate_; }
    [[nodiscard]] int xrunCount() const;
    [[nodiscard]] std::string lastError() const;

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

    static constexpr int kMaxFrames = 4096;
    std::int16_t staging_[kMaxFrames]{};
};

} // namespace sui
