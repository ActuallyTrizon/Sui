package com.sui.recorder.core.library

import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.MediaMetadata
import com.sui.recorder.core.model.OutputFormat

/**
 * One recording in the library.
 *
 * [peaks] is a fixed-resolution envelope (see `NativeEngine.analyseRecording`)
 * used for the list preview and the player scrubber; it is empty when the file
 * could not be decoded, and the UI falls back to a flat line.
 */
data class RecordingEntry(
    val path: String,
    val name: String,
    val metadata: MediaMetadata?,
    val sizeBytes: Long,
    val modifiedAtMillis: Long,
    val peaks: List<Float> = emptyList(),
    val tags: List<DspTag> = emptyList(),
) {
    val durationMs: Long get() = metadata?.durationMs ?: 0L

    val format: OutputFormat? get() = metadata?.format

    /** Offline re-render starts from a WAV take; Opus is already encoded. */
    val canReRender: Boolean get() = metadata?.format.let { it == OutputFormat.Wav16 || it == OutputFormat.Wav24 }
}

/** DSP stages that were enabled when a take was captured. */
enum class DspTag(val token: String) {
    VoiceIsolation("voice_isolation"),
    EchoCancellation("echo_cancel"),
    AutoGain("auto_gain"),
    RawBypass("raw_bypass"),
    ;

    companion object {
        fun fromToken(token: String): DspTag? = entries.firstOrNull { it.token == token }
    }
}

/** Ordering options offered by the library list. */
enum class LibrarySort {
    Newest,
    Oldest,
    Longest,
    Name,
}

/** Enabled stages of [DspSettings], in the order the chain applies them. */
fun DspSettings.toTags(): List<DspTag> = buildList {
    if (voiceIsolation) add(DspTag.VoiceIsolation)
    if (echoCancellation) add(DspTag.EchoCancellation)
    if (autoGain) add(DspTag.AutoGain)
    if (rawBypass) add(DspTag.RawBypass)
}

fun List<RecordingEntry>.sortedFor(sort: LibrarySort): List<RecordingEntry> = when (sort) {
    LibrarySort.Newest -> sortedByDescending { it.modifiedAtMillis }
    LibrarySort.Oldest -> sortedBy { it.modifiedAtMillis }
    LibrarySort.Longest -> sortedByDescending { it.durationMs }
    LibrarySort.Name -> sortedBy { it.name.lowercase() }
}
