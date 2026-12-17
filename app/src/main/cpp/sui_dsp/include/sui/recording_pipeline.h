#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "sui/dsp_chain.h"
#include "sui/dsp_tuning.h"
#include "sui/ogg_muxer.h"
#include "sui/peak_envelope.h"
#include "sui/ring_buffer.h"
#include "sui/wav_writer.h"

typedef struct OpusEncoder OpusEncoder;

namespace sui {

enum class OutputFormat {
    OggOpus,
    Wav16,
    Wav24,
};

struct RecordingConfig {
    int channels = 1;
    int bitrateBps = 32000;
    bool voipApplication = true;
    OutputFormat format = OutputFormat::OggOpus;
};

struct PipelineStats {
    std::uint64_t framesProcessed = 0;
    std::uint64_t packetsEncoded = 0;
    std::uint64_t bytesWritten = 0;
    std::uint64_t captureSamplesDropped = 0;
    std::uint64_t packetsDropped = 0;
};

/**
 * Recording core: capture in, Opus/Ogg or WAV out.
 * The Oboe callback pushes to a lock-free ring. A DSP thread processes
 * 480-sample frames and a writer thread owns all file I/O.
 */
class RecordingPipeline {
public:
    RecordingPipeline();
    ~RecordingPipeline();

    RecordingPipeline(const RecordingPipeline&) = delete;
    RecordingPipeline& operator=(const RecordingPipeline&) = delete;

    bool start(const std::string& path, const RecordingConfig& config,
               const DspTuning& tuning);

    /// Stops the threads and finalises the container. Idempotent.
    bool stop();

    void pause();
    void resume();
    [[nodiscard]] bool isPaused() const noexcept { return paused_.load(); }
    [[nodiscard]] bool isActive() const noexcept { return running_.load(); }

    /// Thread safe; applies on the next DSP frame.
    void setTuning(const DspTuning& tuning);

    /// Oboe callback; returns the number of samples accepted.
    std::size_t pushCapture(const std::int16_t* samples, std::size_t count) noexcept;

    void pushFarEnd(const std::int16_t* samples, std::size_t count) noexcept;

    /// Routes the processed signal to the monitor output.
    void setMonitorEnabled(bool enabled) noexcept {
        monitorEnabled_.store(enabled, std::memory_order_relaxed);
    }
    [[nodiscard]] bool monitorEnabled() const noexcept { return monitorEnabled_.load(); }

    std::size_t readMonitor(std::int16_t* dst, std::size_t count) noexcept {
        return monitor_.read(dst, count);
    }

    [[nodiscard]] float amplitude() const noexcept {
        return amplitude_.load(std::memory_order_relaxed);
    }
    [[nodiscard]] float peak() const noexcept { return peak_.load(std::memory_order_relaxed); }
    [[nodiscard]] float speechProbability() const noexcept { return vad_.load(std::memory_order_relaxed); }

    [[nodiscard]] PipelineStats stats() const;

    /// Empty while recording; valid after `stop()`.
    [[nodiscard]] std::vector<float> peaks();

    [[nodiscard]] std::uint64_t framesWritten() const noexcept {
        return samplesEncoded_.load(std::memory_order_relaxed) / kFrameSize;
    }

private:
    struct EncodedPacket {
        std::uint32_t size = 0;
        std::uint32_t samples = 0;
        std::uint8_t data[1276]{};
    };

    void dspLoop();
    void writerLoop();
    bool openEncoder(const RecordingConfig& config);
    void closeEncoder() noexcept;

    bool encodeFrame(const std::int16_t* frame, int frameSamples, EncodedPacket& out) noexcept;
    bool writePacket(const EncodedPacket& packet);

    SpscRingBuffer<std::int16_t, 480 * 160> capture_;
    SpscRingBuffer<std::int16_t, 480 * 8> farEnd_;
    SpscRingBuffer<std::int16_t, 480 * 8> monitor_;
    std::atomic<bool> monitorEnabled_{false};
    SpscRingBuffer<EncodedPacket, 256> packets_;

    std::atomic<bool> running_{false};
    std::atomic<bool> paused_{false};
    std::atomic<bool> writerDone_{false};

    std::thread dspThread_;
    std::thread writerThread_;

    std::mutex writerMutex_;
    std::condition_variable writerCv_;

    DspChain chain_;
    PeakEnvelope envelope_;
    OpusEncoder* encoder_ = nullptr;
    RecordingConfig config_{};

    OggOpusWriter ogg_;
    WavWriter wav_;
    bool useOgg_ = true;

    std::atomic<float> amplitude_{0.0f};
    std::atomic<float> peak_{0.0f};
    std::atomic<float> vad_{0.0f};
    std::atomic<std::uint64_t> samplesEncoded_{0};

    std::atomic<std::uint64_t> framesProcessed_{0};
    std::atomic<std::uint64_t> packetsEncoded_{0};
    std::atomic<std::uint64_t> bytesWritten_{0};
    std::atomic<std::uint64_t> captureSamplesDropped_{0};
    std::atomic<std::uint64_t> packetsDropped_{0};

    std::string path_;
};

} // namespace sui
