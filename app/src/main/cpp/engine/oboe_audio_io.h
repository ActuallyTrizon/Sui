#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>

#include "sui/recording_pipeline.h"

namespace sui {

/**
 * Oboe input and monitor output around `RecordingPipeline`.
 * Callbacks do not allocate, lock, log or enter the JVM.
 */
class OboeAudioIO : public oboe::AudioStreamDataCallback,
                    public oboe::AudioStreamErrorCallback {
public:
    explicit OboeAudioIO(RecordingPipeline& pipeline);
    ~OboeAudioIO() override;

    OboeAudioIO(const OboeAudioIO&) = delete;
    OboeAudioIO& operator=(const OboeAudioIO&) = delete;

    bool start(oboe::InputPreset preset, bool monitor);

    void stop();

    /// Selects an input device id; 0 lets the platform choose. Reopens a running stream.
    bool setInputDeviceId(int deviceId);

    [[nodiscard]] int inputDeviceId() const noexcept { return deviceId_; }
    [[nodiscard]] bool isRunning() const noexcept { return running_.load(); }
    [[nodiscard]] int deviceSampleRate() const noexcept { return deviceRate_; }
    [[nodiscard]] int inputPreset() const noexcept { return static_cast<int>(preset_); }
    [[nodiscard]] int restartCount() const noexcept { return restarts_.load(); }
    [[nodiscard]] int xrunCount() const;
    [[nodiscard]] std::string lastError() const;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    static constexpr int kMaxBurst = 8192;

    bool openInputLocked();
    bool openOutputLocked();
    void closeLocked();

    int toMonoStaging(oboe::AudioStream* stream, const void* audioData, int32_t numFrames);

    RecordingPipeline& pipeline_;

    std::shared_ptr<oboe::AudioStream> input_;
    std::shared_ptr<oboe::AudioStream> output_;

    mutable std::mutex mutex_;
    std::atomic<bool> running_{false};
    std::atomic<bool> restarting_{false};
    std::atomic<int> restarts_{0};
    std::string lastError_;

    oboe::InputPreset preset_ = oboe::InputPreset::VoiceRecognition;
    bool monitor_ = false;
    int deviceId_ = 0;

    int deviceRate_ = 0;
    int deviceChannels_ = 1;
    bool deviceFloat_ = false;

    std::int16_t staging_[kMaxBurst]{};
};

} // namespace sui
