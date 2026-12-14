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

/// Container/codec pair for a recording.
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

/// Counters surfaced to diagnostics; all monotonic for the session.
struct PipelineStats {
    std::uint64_t framesProcessed = 0;
    std::uint64_t packetsEncoded = 0;
    std::uint64_t bytesWritten = 0;
    std::uint64_t captureSamplesDropped = 0;
    std::uint64_t packetsDropped = 0;
};

/**
 * The recording core: capture in, Opus/Ogg (or WAV) out.
 *
 * Threads and ownership:
 *   * `pushCapture()` is called by Oboe's real-time callback. It only copies
 *     into a lock-free SPSC ring and returns; no allocation, no locks, no JNI,
 *     no file I/O.
 *   * The DSP thread drains that ring, re-blocks the arbitrary stream into
 *     exact 480-sample frames, runs `DspChain`, and hands packets to the writer
 *     ring. It is the only caller of the DSP chain and the encoder.
 *   * The writer thread owns the container writer and does all file I/O, so a
 *     slow filesystem can never stall the DSP or the audio callback.
 */
class RecordingPipeline {
public:
    RecordingPipeline();
    ~RecordingPipeline();

    RecordingPipeline(const RecordingPipeline&) = delete;
    RecordingPipeline& operator=(const RecordingPipeline&) = delete;

    /// Opens `path` and starts the threads. False if already recording, if the
    /// encoder cannot be created, or if the file cannot be opened.
    bool start(const std::string& path, const RecordingConfig& config,
               const DspTuning& tuning);

    /// Stops capture consumption and finalises the container. Idempotent.
    bool stop();

    void pause();
    void resume();
    [[nodiscard]] bool isPaused() const noexcept { return paused_.load(); }
    [[nodiscard]] bool isActive() const noexcept { return running_.load(); }

    /// Thread safe; lands at the next DSP frame boundary.
    void setTuning(const DspTuning& tuning);

    /// Oboe callback. Returns how many samples were accepted.
    std::size_t pushCapture(const std::int16_t* samples, std::size_t count) noexcept;

    /// Far-end reference for AEC, pushed from the monitor output callback.
    void pushFarEnd(const std::int16_t* samples, std::size_t count) noexcept;

    /**
     * Headphone monitoring. When enabled the processed signal is offered to the
     * output stream, which also feeds it back as the AEC far-end reference.
     */
    void setMonitorEnabled(bool enabled) noexcept {
        // The ring is deliberately not reset here: the output callback may be
        // reading it, and indices may only be rewound while both sides are
        // stopped. Stale audio drains at once when the tap stops being written.
        monitorEnabled_.store(enabled, std::memory_order_relaxed);
    }
    [[nodiscard]] bool monitorEnabled() const noexcept { return monitorEnabled_.load(); }

    /// Output-callback side: drains the monitor tap, returns samples read.
    std::size_t readMonitor(std::int16_t* dst, std::size_t count) noexcept {
        return monitor_.read(dst, count);
    }

    /// Smoothed RMS of the last processed frames, normalised to [0, 1].
    [[nodiscard]] float amplitude() const noexcept {
        return amplitude_.load(std::memory_order_relaxed);
    }
    [[nodiscard]] float peak() const noexcept { return peak_.load(std::memory_order_relaxed); }
    [[nodiscard]] float speechProbability() const noexcept { return vad_.load(std::memory_order_relaxed); }

    [[nodiscard]] PipelineStats stats() const;

    /**
     * Waveform envelope of the take that was just captured, one value per bucket
     * in [0, 1], built on the DSP thread while recording.
     *
     * Only valid after `stop()`: during capture the DSP thread is still writing
     * to it. Returns an empty vector while a session is running.
     */
    [[nodiscard]] std::vector<float> peaks();

    /// Total frames delivered to the container, for duration display.
    [[nodiscard]] std::uint64_t framesWritten() const noexcept {
        return samplesEncoded_.load(std::memory_order_relaxed) / kFrameSize;
    }

private:
    struct EncodedPacket {
        std::uint32_t size = 0;   // bytes of payload
        std::uint32_t samples = 0; // duration at 48 kHz
        std::uint8_t data[1276]{}; // one Opus packet, upper bound for 20 ms
    };

    void dspLoop();
    void writerLoop();
    bool openEncoder(const RecordingConfig& config);
    void closeEncoder() noexcept;

    bool encodeFrame(const std::int16_t* frame, int frameSamples, EncodedPacket& out) noexcept;
    bool writePacket(const EncodedPacket& packet);

    // ---- real-time transport ---------------------------------------------
    // 1.6 s of headroom: an occasional scheduling hiccup on the DSP thread is
    // absorbed instead of losing audio.
    SpscRingBuffer<std::int16_t, 480 * 160> capture_;
    SpscRingBuffer<std::int16_t, 480 * 8> farEnd_;
    // 80 ms of monitoring latency budget: enough to absorb scheduling jitter on
    // a Bluetooth or USB output path without drifting.
    SpscRingBuffer<std::int16_t, 480 * 8> monitor_;
    std::atomic<bool> monitorEnabled_{false};
    SpscRingBuffer<EncodedPacket, 256> packets_;

    std::atomic<bool> running_{false};
    std::atomic<bool> paused_{false};
    std::atomic<bool> writerDone_{false};

    std::thread dspThread_;
    std::thread writerThread_;

    // Writer handshake only; never touched by the audio callback.
    std::mutex writerMutex_;
    std::condition_variable writerCv_;

    DspChain chain_;
    PeakEnvelope envelope_;
    OpusEncoder* encoder_ = nullptr;
    RecordingConfig config_{};

    // Sink, owned by the writer thread.
    OggOpusWriter ogg_;
    WavWriter wav_;
    bool useOgg_ = true;

    std::atomic<float> amplitude_{0.0f};
    std::atomic<float> peak_{0.0f};
    std::atomic<float> vad_{0.0f};
    std::atomic<std::uint64_t> samplesEncoded_{0};

    // Written by the DSP and writer threads, read by the UI thread; atomics keep
    // the counters race free without dragging a lock into the worker loops.
    std::atomic<std::uint64_t> framesProcessed_{0};
    std::atomic<std::uint64_t> packetsEncoded_{0};
    std::atomic<std::uint64_t> bytesWritten_{0};
    std::atomic<std::uint64_t> captureSamplesDropped_{0};
    std::atomic<std::uint64_t> packetsDropped_{0};

    std::string path_;
};

} // namespace sui
