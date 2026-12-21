#include "engine/oboe_playback_io.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include <android/log.h>

#include "sui/dsp_tuning.h"

namespace sui {
namespace {

constexpr const char* kLogTag = "SuiPlayback";

void logW(const char* message) {
    __android_log_write(ANDROID_LOG_WARN, kLogTag, message);
}

} // namespace

OboePlaybackIO::OboePlaybackIO(PlaybackEngine& engine) : engine_(engine) {}

OboePlaybackIO::~OboePlaybackIO() { stop(); }

bool OboePlaybackIO::openLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::I16)
        ->setChannelCount(oboe::ChannelCount::Mono)
        ->setSampleRate(kSampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setDataCallback(this)
        ->setErrorCallback(this);

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK || stream_ == nullptr) {
        // Retry with power saving when low latency is refused.
        builder.setPerformanceMode(oboe::PerformanceMode::PowerSaving)
            ->setSharingMode(oboe::SharingMode::Shared);
        result = builder.openStream(stream_);
        if (result != oboe::Result::OK || stream_ == nullptr) {
            lastError_ = std::string("output open failed: ") + oboe::convertToText(result);
            stream_.reset();
            return false;
        }
        logW("low latency output unavailable; using power saving mode");
    }

    deviceRate_ = stream_->getSampleRate();
    deviceChannels_ = std::max(1, stream_->getChannelCount());
    deviceFloat_ = stream_->getFormat() == oboe::AudioFormat::Float;
    if (deviceRate_ != kSampleRate || deviceChannels_ != 1) {
        lastError_ = "output stream opened at " + std::to_string(deviceRate_) + " Hz, " +
                     std::to_string(deviceChannels_) + " channel(s)";
        closeLocked();
        return false;
    }
    return true;
}

void OboePlaybackIO::closeLocked() {
    if (stream_ != nullptr) {
        stream_->requestStop();
        stream_->close();
        stream_.reset();
    }
    deviceRate_ = 0;
}

bool OboePlaybackIO::start() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (running_.load()) return true;

    if (!openLocked()) {
        closeLocked();
        return false;
    }

    running_.store(true);
    if (stream_->requestStart() != oboe::Result::OK) {
        lastError_ = "output stream refused to start";
        running_.store(false);
        closeLocked();
        return false;
    }
    return true;
}

void OboePlaybackIO::stop() {
    std::lock_guard<std::mutex> lock(mutex_);
    running_.store(false);
    closeLocked();
}

oboe::DataCallbackResult OboePlaybackIO::onAudioReady(oboe::AudioStream* stream,
                                                      void* audioData, int32_t numFrames) {
    const bool geometryOk = stream->getSampleRate() == kSampleRate &&
                            stream->getChannelCount() == 1 && numFrames <= kMaxFrames;

    if (audioData == nullptr || numFrames <= 0 || !geometryOk) {
        if (audioData != nullptr && numFrames > 0) {
            const int bytes = stream->getFormat() == oboe::AudioFormat::Float
                                  ? static_cast<int>(sizeof(float))
                                  : static_cast<int>(sizeof(std::int16_t));
            std::memset(audioData, 0, static_cast<std::size_t>(bytes * numFrames));
        }
        return oboe::DataCallbackResult::Continue;
    }

    engine_.pull(staging_, numFrames);

    if (stream->getFormat() == oboe::AudioFormat::Float) {
        float* dst = static_cast<float*>(audioData);
        for (int i = 0; i < numFrames; ++i) {
            dst[i] = static_cast<float>(staging_[i]) / 32768.0f;
        }
    } else {
        std::memcpy(audioData, staging_, sizeof(std::int16_t) * static_cast<std::size_t>(numFrames));
    }

    return oboe::DataCallbackResult::Continue;
}

void OboePlaybackIO::onErrorAfterClose(oboe::AudioStream* /*stream*/, oboe::Result error) {
    if (!running_.load()) return;
    if (restarting_.exchange(true)) return;

    // Reopen after a route change, such as a headset unplug.
    std::string failure;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!running_.load()) {
            restarting_.store(false);
            return;
        }
        lastError_ = std::string("output closed: ") + oboe::convertToText(error);
        closeLocked();
        if (openLocked() && stream_->requestStart() == oboe::Result::OK) {
            running_.store(true);
        } else {
            running_.store(false);
            closeLocked();
            failure = lastError_.empty() ? std::string("audio output stopped") : lastError_;
        }
    }
    restarting_.store(false);
    if (!failure.empty()) engine_.reportOutputError(failure);
}

int OboePlaybackIO::xrunCount() const {
    std::lock_guard<std::mutex> lock(mutex_);
    if (stream_ == nullptr) return 0;
    const oboe::ResultWithValue<std::int32_t> count = stream_->getXRunCount();
    return count.error() == oboe::Result::OK ? count.value() : 0;
}

std::string OboePlaybackIO::lastError() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return lastError_;
}

} // namespace sui
