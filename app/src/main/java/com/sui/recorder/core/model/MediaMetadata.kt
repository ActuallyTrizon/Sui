package com.sui.recorder.core.model

/**
 * What a recording file says about itself, read from its container header by
 * the native probe.
 *
 * @param durationMs container duration, excluding codec pre-skip
 * @param bitrateKbps average rate implied by file size and duration, which is
 *        what the library list shows; the encoder target is not recorded in the
 *        container for Opus
 */
data class MediaMetadata(
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val format: OutputFormat,
)
