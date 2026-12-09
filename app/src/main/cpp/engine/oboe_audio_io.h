#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>

#include "sui/recording_pipeline.h"

struct SpeexResamplerState_;

namespace sui {

/**
 * Oboe stream pair around `RecordingPipeline`.
 *
 * The input stream is opened for low-latency capture at 48 kHz mono. If the
 * device refuses that and runs at 44.1 kHz instead, the callback resamples with
 * SpeexDSP so the DSP chain and Opus encoder keep their fixed geometry. Nothing
 * in either callback allocates, locks, logs or enters the JVM.
 *
 * The output stream exists for headphone monitoring and as the far-end
 * reference for the echo canceller: what the monitor plays is exactly what the
 * microphone hears back. It is opened only when monitoring is requested.
 */
class OboeAudioIO : public oboe::AudioStreamDataCallback,
                    public oboe::AudioStreamErrorCallback {
public:
    explicit OboeAudioIO(RecordingPipeline& pipeline);
    ~OboeAudioIO() override;

    OboeAudioIO(const OboeAudioIO&) = delete;
    OboeAudioIO& operator=(const OboeAudioIO&) = delete;

    /// Opens and starts the streams. `monitor` also opens the output stream.
    bool start(oboe::InputPreset preset, bool monitor);

    void stop();

    [[nodiscard]] bool isRunning() const noexcept { return running_.load(); }
    [[nodiscard]] int deviceSampleRate() const noexcept { return deviceRate_; }
    [[nodiscard]] bool resampling() const noexcept { return resampler_ != nullptr; }
    [[nodiscard]] int inputPreset() const noexcept { return static_cast<int>(preset_); }
    [[nodiscard]] int restartCount() const noexcept { return restarts_.load(); }
    [[nodiscard]] int xrunCount() const;
    [[nodiscard]] std::string lastError() const;

    // --- oboe callbacks ----------------------------------------------------
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    static constexpr int kMaxBurst = 8192;
    static constexpr int kMaxResampled = kMaxBurst * 2;

    bool openInputLocked();
    bool openOutputLocked();
    void closeLocked();
    bool buildResamplerLocked(int deviceRate);
    void releaseResamplerLocked() noexcept;

    /// Converts interleaved device-format samples to mono int16 in `staging_`.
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

    int deviceRate_ = 0;
    int deviceChannels_ = 1;
    bool deviceFloat_ = false;

    SpeexResamplerState_* resampler_ = nullptr;

    // Preallocated callback scratch; the audio thread never touches the heap.
    std::int16_t staging_[kMaxBurst]{};
    std::int16_t resampled_[kMaxResampled]{};
};

} // namespace sui
