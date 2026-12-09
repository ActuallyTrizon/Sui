package com.sui.recorder.core.nativebridge

import com.sui.recorder.core.model.OutputFormat

/**
 * Android audio source preset, mirroring `oboe::InputPreset`.
 *
 * The declaration order matters: the ordinal is what crosses JNI. Oboe's own
 * values have gaps (AAudio skips 2..4 and 8), so the native side maps ordinals
 * through an explicit switch rather than casting.
 */
enum class CapturePreset {
    /** Speech recognition tuning: minimal platform processing, our DSP does the rest. */
    VoiceRecognition,

    /** Telephony tuning; the platform may apply its own AEC/NS. */
    VoiceCommunication,

    /** No platform effects at all. Quiet, but the cleanest input for the graph. */
    Unprocessed,

    /** Low-latency, decoupled from playback; intended for live monitoring. */
    VoicePerformance,

    /** Video capture tuning. */
    Camcorder,

    /** Whatever the platform considers default. */
    Generic,
}

/**
 * Everything needed to open a recording file and start capture.
 *
 * @param path absolute destination; the extension must match [format]
 * @param bitrateKbps Opus target bitrate, ignored for WAV
 * @param voipOpus tune Opus for speech (VOIP) instead of music (AUDIO)
 * @param monitor play the processed signal back while recording (headphones!)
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
 * Counters for the running session. All values are monotonic for that session.
 *
 * @param captureSamplesDropped samples the audio callback could not hand over
 *        because the DSP thread was behind; a non-zero value for a long
 *        recording means the thread priority needs attention
 * @param packetsDropped encoded packets lost between DSP and writer threads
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
