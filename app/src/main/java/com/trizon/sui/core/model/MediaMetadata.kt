package com.trizon.sui.core.model

/**
 * Metadata read from the container header by the native probe.
 *
 * @param durationMs duration excluding codec pre-skip
 * @param bitrateKbps average rate from file size and duration (Opus does not store the target)
 */
data class MediaMetadata(
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val format: OutputFormat,
)
