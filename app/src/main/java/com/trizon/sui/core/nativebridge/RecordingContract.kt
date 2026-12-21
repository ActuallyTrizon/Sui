package com.trizon.sui.core.nativebridge

import com.trizon.sui.core.model.OutputFormat

/**
 * Mirrors `oboe::InputPreset`. Ordinals cross JNI and are mapped by the native side.
 */
enum class CapturePreset {
    /** Speech input; our DSP does the rest. */
    VoiceRecognition,

    /** Telephony input; the platform may add AEC/NS. */
    VoiceCommunication,

    /** No platform effects; quiet but clean. */
    Unprocessed,

    /** Low-latency input for live monitoring. */
    VoicePerformance,

    /** Video capture tuning. */
    Camcorder,

    /** Platform default. */
    Generic,
}

/**
 * Opens a recording file and starts capture.
 *
 * @param path absolute destination; the extension must match [format]
 * @param bitrateKbps Opus bitrate, ignored for WAV
 * @param voipOpus Opus speech mode instead of music
 * @param monitor play processed audio back while recording
 */
data class RecordingRequest(
    val path: String,
    val format: OutputFormat = OutputFormat.Opus,
    val bitrateKbps: Int = 32,
    val voipOpus: Boolean = true,
    val preset: CapturePreset = CapturePreset.VoiceRecognition,
    val monitor: Boolean = false,
)

/**
 * Monotonic counters for the current session.
 *
 * @param captureSamplesDropped samples dropped because the DSP thread fell behind
 * @param packetsDropped packets lost between DSP and writer
 */
data class RecordingStats(
    val framesProcessed: Long,
    val packetsEncoded: Long,
    val bytesWritten: Long,
    val captureSamplesDropped: Long,
    val packetsDropped: Long,
    val framesWritten: Long,
) {
    /** Duration actually written to the container. */
    val durationMs: Long get() = framesWritten * 10

    val hasDrops: Boolean get() = captureSamplesDropped > 0 || packetsDropped > 0
}
