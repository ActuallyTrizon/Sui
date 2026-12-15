#include "engine/oboe_audio_io.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include <android/log.h>

namespace sui {
namespace {

constexpr const char* kLogTag = "SuiAudio";

void logW(const char* message) {
    __android_log_write(ANDROID_LOG_WARN, kLogTag, message);
}

std::int16_t clampToInt16(float value) noexcept {
    if (value > 1.0f) return 32767;
    if (value < -1.0f) return -32768;
    return static_cast<std::int16_t>(std::lround(value * 32767.0f));
}

} // namespace

OboeAudioIO::OboeAudioIO(RecordingPipeline& pipeline) : pipeline_(pipeline) {}

OboeAudioIO::~OboeAudioIO() {
    stop();
}

bool OboeAudioIO::start(oboe::InputPreset preset, bool monitor) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (running_.load()) return true;

    preset_ = preset;
    monitor_ = monitor;
    if (!openInputLocked()) {
        closeLocked();
        return false;
    }
    if (monitor_ && !openOutputLocked()) {
        // Monitoring is a convenience: losing it must not lose the recording.
        logW("monitor output unavailable, continuing capture only");
        monitor_ = false;
    }

    running_.store(true);
    if (input_->requestStart() != oboe::Result::OK) {
        lastError_ = "input stream refused to start";
        running_.store(false);
        closeLocked();
        return false;
    }
    if (output_ != nullptr && output_->requestStart() != oboe::Result::OK) {
        logW("monitor output failed to start; capturing without monitoring");
        output_->close();
        output_.reset();
        monitor_ = false;
    }
    pipeline_.setMonitorEnabled(output_ != nullptr);
    return true;
}

bool OboeAudioIO::setInputDeviceId(int deviceId) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (deviceId < 0) deviceId = 0;
    deviceId_ = deviceId;

    // Not running: the value is picked up by the next start().
    if (!running_.load()) return true;

    // Running: move the stream to the new endpoint. The capture ring keeps the
    // audio that was already queued, so the seam is a few milliseconds wide.
    if (input_ != nullptr) {
        input_->requestStop();
        input_->close();
        input_.reset();
    }
    if (!openInputLocked() || input_ == nullptr ||
        input_->requestStart() != oboe::Result::OK) {
        lastError_ = "could not reopen capture on the selected input";
        running_.store(false);
        closeLocked();
        return false;
    }
    return true;
}

void OboeAudioIO::stop() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!running_.exchange(false)) {
        closeLocked();
        return;
    }
    pipeline_.setMonitorEnabled(false);
    closeLocked();
}

void OboeAudioIO::closeLocked() {
    if (input_ != nullptr) {
        input_->requestStop();
        input_->close();
        input_.reset();
    }
    if (output_ != nullptr) {
        output_->requestStop();
        output_->close();
        output_.reset();
    }
    deviceRate_ = 0;
}

bool OboeAudioIO::openInputLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Input)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::I16)
        ->setChannelCount(oboe::ChannelCount::Mono)
        ->setSampleRate(kSampleRate)
        // The graph is hard-wired to 48 kHz, so let AAudio do the rate
        // conversion when the device runs at 44.1 kHz instead.
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        // The DSP graph does its own voice processing, so ask the platform for an
        // unprocessed capture path where one exists. VoiceRecognition is the
        // closest preset that does not enable the vendor AGC/AEC.
        ->setInputPreset(preset_)
        ->setDataCallback(this)
        ->setErrorCallback(this);

    // 0 is Oboe's "default endpoint", which is what an unset selection means.
    if (deviceId_ > 0) builder.setDeviceId(deviceId_);

    const oboe::Result result = builder.openStream(input_);
    if (result != oboe::Result::OK || input_ == nullptr) {
        lastError_ = std::string("input open failed: ") + oboe::convertToText(result);
        input_.reset();
        return false;
    }

    deviceRate_ = input_->getSampleRate();
    deviceChannels_ = std::max(1, input_->getChannelCount());
    deviceFloat_ = input_->getFormat() == oboe::AudioFormat::Float;

    if (deviceRate_ != kSampleRate) {
        lastError_ = "capture opened at " + std::to_string(deviceRate_) + " Hz, need 48000";
        input_->close();
        input_.reset();
        return false;
    }
    return true;
}

bool OboeAudioIO::openOutputLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::I16)
        ->setChannelCount(oboe::ChannelCount::Mono)
        ->setSampleRate(kSampleRate)
        ->setDataCallback(this)
        ->setErrorCallback(this);

    const oboe::Result result = builder.openStream(output_);
    if (result != oboe::Result::OK || output_ == nullptr) {
        output_.reset();
        return false;
    }

    // The monitor tap is produced at 48 kHz; a device that insists on another
    // output rate would play it at the wrong speed, so monitoring is dropped
    // instead of being silently pitch shifted.
    if (output_->getSampleRate() != kSampleRate ||
        output_->getChannelCount() != 1 ||
        output_->getFormat() != oboe::AudioFormat::I16) {
        output_->close();
        output_.reset();
        return false;
    }
    return true;
}

int OboeAudioIO::toMonoStaging(oboe::AudioStream* stream, const void* audioData,
                               int32_t numFrames) {
    const int frames = std::min<int>(numFrames, kMaxBurst);
    const int channels = std::max(1, stream->getChannelCount());

    if (stream->getFormat() == oboe::AudioFormat::Float) {
        const float* src = static_cast<const float*>(audioData);
        for (int i = 0; i < frames; ++i) {
            float sum = 0.0f;
            for (int c = 0; c < channels; ++c) {
                sum += src[static_cast<std::size_t>(i) * channels + c];
            }
            staging_[i] = clampToInt16(sum / static_cast<float>(channels));
        }
        return frames;
    }

    const std::int16_t* src = static_cast<const std::int16_t*>(audioData);
    if (channels == 1) {
        std::memcpy(staging_, src, sizeof(std::int16_t) * static_cast<std::size_t>(frames));
    } else {
        for (int i = 0; i < frames; ++i) {
            int sum = 0;
            for (int c = 0; c < channels; ++c) {
                sum += src[static_cast<std::size_t>(i) * channels + c];
            }
            staging_[i] = static_cast<std::int16_t>(sum / channels);
        }
    }
    return frames;
}

oboe::DataCallbackResult OboeAudioIO::onAudioReady(oboe::AudioStream* stream, void* audioData,
                                                   int32_t numFrames) {
    if (audioData == nullptr || numFrames <= 0) {
        return oboe::DataCallbackResult::Continue;
    }

    if (stream->getDirection() == oboe::Direction::Input) {
        const int frames = toMonoStaging(stream, audioData, numFrames);
        pipeline_.pushCapture(staging_, static_cast<std::size_t>(frames));
        return oboe::DataCallbackResult::Continue;
    }

    // --- monitor output ---------------------------------------------------
    if (stream->getFormat() != oboe::AudioFormat::I16 || stream->getChannelCount() != 1) {
        std::memset(audioData, 0, sizeof(std::int16_t) * static_cast<std::size_t>(numFrames));
        return oboe::DataCallbackResult::Continue;
    }

    std::int16_t* dst = static_cast<std::int16_t*>(audioData);
    const std::size_t wanted = static_cast<std::size_t>(numFrames);
    const std::size_t got = pipeline_.readMonitor(dst, wanted);
    if (got < wanted) {
        // Underrun: play silence rather than repeat stale audio.
        std::memset(dst + got, 0, sizeof(std::int16_t) * (wanted - got));
    }

    // What the speaker just played is exactly the far-end echo path.
    pipeline_.pushFarEnd(dst, wanted);
    return oboe::DataCallbackResult::Continue;
}

void OboeAudioIO::onErrorAfterClose(oboe::AudioStream* /*stream*/, oboe::Result error) {
    if (!running_.load()) return;

    // A route change (headset unplugged, Bluetooth connected) closes the stream.
    // Reopening from here is supported and keeps the session alive; the ring
    // buffers absorb the few milliseconds of silence at the seam.
    if (restarting_.exchange(true)) return;

    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!running_.load()) {
            restarting_.store(false);
            return;
        }
        lastError_ = std::string("stream closed: ") + oboe::convertToText(error);
        closeLocked();
        if (openInputLocked()) {
            if (monitor_ && output_ == nullptr) openOutputLocked();
            if (input_->requestStart() == oboe::Result::OK) {
                if (output_ != nullptr) output_->requestStart();
                pipeline_.setMonitorEnabled(output_ != nullptr);
                restarts_.fetch_add(1);
            } else {
                running_.store(false);
                closeLocked();
            }
        } else {
            running_.store(false);
        }
    }
    restarting_.store(false);
}

int OboeAudioIO::xrunCount() const {
    std::lock_guard<std::mutex> lock(mutex_);
    if (input_ == nullptr) return 0;
    const oboe::ResultWithValue<std::int32_t> count = input_->getXRunCount();
    return count.error() == oboe::Result::OK ? count.value() : 0;
}

std::string OboeAudioIO::lastError() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return lastError_;
}

} // namespace sui
