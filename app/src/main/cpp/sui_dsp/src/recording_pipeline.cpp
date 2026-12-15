#include "sui/recording_pipeline.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

#include <opus.h>

namespace sui {
namespace {

constexpr std::uint16_t kMaxOpusPacket = 1276;

std::uint32_t nextStreamSerial() noexcept {
    // Just needs to differ between files; the low bits keep it recognisable in
    // a hex dump without pretending to be a random number generator.
    const auto now = std::chrono::system_clock::now().time_since_epoch();
    return 0x53756900u ^ static_cast<std::uint32_t>(
                              std::chrono::duration_cast<std::chrono::milliseconds>(now).count());
}

} // namespace

RecordingPipeline::RecordingPipeline() = default;

RecordingPipeline::~RecordingPipeline() {
    stop();
}

bool RecordingPipeline::start(const std::string& path, const RecordingConfig& config,
                              const DspTuning& tuning) {
    if (running_.load()) return false;
    if (path.empty() || config.channels < 1 || config.channels > 2) return false;

    config_ = config;
    useOgg_ = config.format == OutputFormat::OggOpus;
    path_ = path;

    DspTuning clean = sanitize(tuning);
    chain_.setTuning(clean);
    chain_.applyPendingTuning();

    capture_.reset();
    farEnd_.reset();
    monitor_.reset();
    packets_.reset();
    framesProcessed_.store(0);
    packetsEncoded_.store(0);
    bytesWritten_.store(0);
    captureSamplesDropped_.store(0);
    packetsDropped_.store(0);
    amplitude_.store(0.0f);
    peak_.store(0.0f);
    vad_.store(0.0f);
    samplesEncoded_.store(0);
    writerDone_.store(false);
    paused_.store(false);
    envelope_.reset();

    if (useOgg_) {
        if (!openEncoder(config)) {
            closeEncoder();
            return false;
        }
    }

    // The sink is opened here on the control thread, but used only by the
    // writer thread after it starts, so there is no sharing to synchronise.
    bool opened = false;
    if (useOgg_) {
        int lookahead = 0;
        opus_encoder_ctl(encoder_, OPUS_GET_LOOKAHEAD(&lookahead));
        opened = ogg_.open(path_, config.channels, kSampleRate, lookahead, nextStreamSerial());
    } else {
        const int bits = config.format == OutputFormat::Wav24 ? 24 : 16;
        opened = wav_.open(path_, kSampleRate, config.channels, bits);
    }
    if (!opened) {
        closeEncoder();
        return false;
    }

    running_.store(true);
    dspThread_ = std::thread(&RecordingPipeline::dspLoop, this);
    writerThread_ = std::thread(&RecordingPipeline::writerLoop, this);
    return true;
}

bool RecordingPipeline::stop() {
    if (!running_.load()) {
        // Still drain a sink that was opened but never started.
        if (!useOgg_) wav_.close();
        return true;
    }

    running_.store(false);
    if (dspThread_.joinable()) dspThread_.join();

    {
        std::lock_guard<std::mutex> lock(writerMutex_);
        writerDone_.store(true);
    }
    writerCv_.notify_all();
    if (writerThread_.joinable()) writerThread_.join();

    closeEncoder();
    paused_.store(false);
    amplitude_.store(0.0f);
    peak_.store(0.0f);
    return true;
}

void RecordingPipeline::pause() { paused_.store(true); }

void RecordingPipeline::resume() {
    if (paused_.exchange(false)) {
        // Adaptive filters ran on discarded audio while paused; start clean.
        // The reset is deferred to the DSP thread so it cannot race process().
        chain_.requestReset();
    }
}

void RecordingPipeline::setTuning(const DspTuning& tuning) { chain_.setTuning(tuning); }

std::size_t RecordingPipeline::pushCapture(const std::int16_t* samples,
                                           std::size_t count) noexcept {
    if (!running_.load(std::memory_order_relaxed) || samples == nullptr || count == 0) {
        return 0;
    }
    const std::size_t written = capture_.write(samples, count);
    if (written < count) {
        // The DSP thread is behind; drop the excess rather than block the
        // audio callback. Losing a few milliseconds beats an xrun.
        captureSamplesDropped_.fetch_add(count - written, std::memory_order_relaxed);
    }
    return written;
}

void RecordingPipeline::pushFarEnd(const std::int16_t* samples, std::size_t count) noexcept {
    if (samples == nullptr || count == 0) return;
    farEnd_.write(samples, count); // loss of reference audio only degrades AEC
}

bool RecordingPipeline::openEncoder(const RecordingConfig& config) {
    closeEncoder();
    int error = OPUS_OK;
    const int application = config.voipApplication ? OPUS_APPLICATION_VOIP : OPUS_APPLICATION_AUDIO;
    encoder_ = opus_encoder_create(kSampleRate, config.channels, application, &error);
    if (error != OPUS_OK || encoder_ == nullptr) {
        closeEncoder();
        return false;
    }

    opus_encoder_ctl(encoder_, OPUS_SET_BITRATE(config.bitrateBps));
    opus_encoder_ctl(encoder_, OPUS_SET_VBR(1));
    opus_encoder_ctl(encoder_, OPUS_SET_COMPLEXITY(10));
    opus_encoder_ctl(encoder_, OPUS_SET_SIGNAL(config.voipApplication ? OPUS_SIGNAL_VOICE
                                                                     : OPUS_SIGNAL_MUSIC));
    // Redundancy only pays off over a lossy transport; recordings go to a file.
    opus_encoder_ctl(encoder_, OPUS_SET_INBAND_FEC(0));
    return true;
}

void RecordingPipeline::closeEncoder() noexcept {
    if (encoder_ != nullptr) {
        opus_encoder_destroy(encoder_);
        encoder_ = nullptr;
    }
}

bool RecordingPipeline::encodeFrame(const std::int16_t* frame, int frameSamples,
                                    EncodedPacket& out) noexcept {
    if (encoder_ == nullptr) return false;
    const int bytes = opus_encode(encoder_, frame, frameSamples, out.data, kMaxOpusPacket);
    if (bytes < 0) return false;
    out.size = static_cast<std::uint32_t>(bytes);
    out.samples = static_cast<std::uint32_t>(frameSamples);
    return true;
}

void RecordingPipeline::dspLoop() {
    std::int16_t frame[kFrameSize];
    std::int16_t reference[kFrameSize];
    int filled = 0;

    for (;;) {
        const bool active = running_.load(std::memory_order_relaxed);
        const std::size_t got = capture_.read(frame + filled,
                                              static_cast<std::size_t>(kFrameSize - filled));
        if (got == 0) {
            // On stop, everything already queued is still encoded; only then does
            // the loop exit, so `stop()` does not truncate the tail of a take.
            if (!active) break;
            // Nothing yet: Oboe delivers in bursts, usually every few ms. The
            // wait is short enough not to add audible latency and keeps this
            // thread off the CPU when the stream is idle.
            std::this_thread::sleep_for(std::chrono::microseconds(500));
            continue;
        }
        filled += static_cast<int>(got);
        if (filled < kFrameSize) {
            // A trailing partial frame below 480 samples cannot be encoded at the
            // fixed geometry; it is dropped rather than padded into artificial
            // silence.
            if (!active) break;
            continue;
        }
        filled = 0;

        // Capture is mono; the reference is whatever the monitor stream played.
        const std::size_t refRead = farEnd_.read(reference, kFrameSize);
        if (refRead < static_cast<std::size_t>(kFrameSize)) {
            std::memset(reference + refRead, 0,
                        sizeof(std::int16_t) * (kFrameSize - refRead));
        }

        framesProcessed_.fetch_add(1, std::memory_order_relaxed);

        if (paused_.load(std::memory_order_relaxed)) {
            amplitude_.store(0.0f, std::memory_order_relaxed);
            peak_.store(0.0f, std::memory_order_relaxed);
            vad_.store(0.0f, std::memory_order_relaxed);
            continue;
        }

        const float speech = chain_.process(frame, reference);

        if (monitorEnabled_.load(std::memory_order_relaxed)) {
            monitor_.write(frame, kFrameSize);
        }

        // The Library's waveform is built here, from the samples that were just
        // encoded, so opening the Library never has to decode a file again.
        envelope_.pushFrame(frame, kFrameSize);

        // Level metering: RMS normalised to full scale, with a light
        // exponential smoothing so the visualiser does not twitch per frame.
        float sumSquares = 0.0f;
        float maxAbs = 0.0f;
        for (int i = 0; i < kFrameSize; ++i) {
            const float v = static_cast<float>(frame[i]);
            sumSquares += v * v;
            maxAbs = std::max(maxAbs, std::fabs(v));
        }
        const float rms = std::sqrt(sumSquares / kFrameSize) / 32768.0f;
        const float previous = amplitude_.load(std::memory_order_relaxed);
        amplitude_.store(previous + (rms - previous) * 0.4f, std::memory_order_relaxed);
        peak_.store(maxAbs / 32768.0f, std::memory_order_relaxed);
        vad_.store(speech, std::memory_order_relaxed);

        if (useOgg_) {
            EncodedPacket packet;
            if (!encodeFrame(frame, kFrameSize, packet)) continue;
            if (packets_.write(&packet, 1) == 0) {
                packetsDropped_.fetch_add(1, std::memory_order_relaxed);
            } else {
                packetsEncoded_.fetch_add(1, std::memory_order_relaxed);
                samplesEncoded_.fetch_add(kFrameSize, std::memory_order_relaxed);
            }
            writerCv_.notify_one();
        } else {
            // WAV is a straight passthrough: 24-bit stereo frames do not fit the
            // Opus packet bound, so they go straight from here to the sink. This
            // thread is already off the audio callback, and WAV is the
            // compatibility format rather than the low-latency path.
            if (wav_.writeFrames(frame, static_cast<std::size_t>(kFrameSize))) {
                bytesWritten_.fetch_add(
                    static_cast<std::uint64_t>(kFrameSize) *
                        static_cast<std::uint64_t>(kBytesPerSample) *
                        static_cast<std::uint64_t>(config_.channels),
                    std::memory_order_relaxed);
                samplesEncoded_.fetch_add(kFrameSize, std::memory_order_relaxed);
            }
        }
    }
}

bool RecordingPipeline::writePacket(const EncodedPacket& packet) {
    if (!ogg_.writePacket(packet.data, packet.size, static_cast<int>(packet.samples))) {
        return false;
    }
    bytesWritten_.store(ogg_.bytesWritten(), std::memory_order_relaxed);
    return true;
}

void RecordingPipeline::writerLoop() {
    using namespace std::chrono_literals;
    for (;;) {
        EncodedPacket packet;
        if (packets_.read(&packet, 1) == 1) {
            writePacket(packet);
            continue;
        }
        if (writerDone_.load() && packets_.empty()) break;

        std::unique_lock<std::mutex> lock(writerMutex_);
        writerCv_.wait_for(lock, 10ms);
    }

    if (useOgg_) {
        ogg_.close();
        bytesWritten_.store(ogg_.bytesWritten(), std::memory_order_relaxed);
    } else {
        wav_.close();
    }
}

std::vector<float> RecordingPipeline::peaks() {
    std::vector<float> out;
    // Reading the envelope while capture is running would race with the DSP
    // thread that fills it; the caller only asks once the take is saved.
    if (running_.load(std::memory_order_relaxed)) return out;

    envelope_.finish();
    const int count = envelope_.size();
    out.assign(envelope_.data(), envelope_.data() + count);
    return out;
}

PipelineStats RecordingPipeline::stats() const {
    PipelineStats out;
    out.framesProcessed = framesProcessed_.load(std::memory_order_relaxed);
    out.packetsEncoded = packetsEncoded_.load(std::memory_order_relaxed);
    out.bytesWritten = bytesWritten_.load(std::memory_order_relaxed);
    out.captureSamplesDropped = captureSamplesDropped_.load(std::memory_order_relaxed);
    out.packetsDropped = packetsDropped_.load(std::memory_order_relaxed);
    return out;
}

} // namespace sui
