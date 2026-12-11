package com.sui.recorder.core.library

import android.content.Context
import com.sui.recorder.core.data.RecordingMetadataStore
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.OpusApplication
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.nativebridge.NativeEngine
import com.sui.recorder.core.session.RecordingStorage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** What the library screen renders. */
data class LibraryState(
    val loading: Boolean = true,
    val entries: List<RecordingEntry> = emptyList(),
) {
    val isEmpty: Boolean get() = !loading && entries.isEmpty()
}

/**
 * Index of everything in the recordings folder.
 *
 * The folder is the app's own external Music directory (see [RecordingStorage]),
 * so the index is a directory scan rather than a database: there is exactly one
 * writer, and a stale index would be worse than a slow one. Scanning probes the
 * container headers and decodes each file once for its waveform envelope, so it
 * runs on [Dispatchers.IO] and only on demand.
 */
class RecordingLibrary(
    private val context: Context,
    private val metadata: RecordingMetadataStore,
) {

    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    /** Re-reads the folder. Safe to call from a screen refresh and after a save. */
    suspend fun refresh() {
        _state.update { it.copy(loading = true) }
        val entries = runCatching { withContext(Dispatchers.IO) { readAll() } }.getOrDefault(emptyList())
        _state.value = LibraryState(loading = false, entries = entries)
    }

    /** Deletes the file and the notes attached to it. */
    suspend fun delete(entry: RecordingEntry): Boolean = withContext(Dispatchers.IO) {
        val file = File(entry.path)
        val deleted = runCatching { file.delete() }.getOrDefault(false)
        if (deleted) {
            metadata.clear(entry.path)
            refresh()
        }
        deleted
    }

    /**
     * Applies the enhancement graph to an existing WAV take.
     *
     * The result is a sibling file with a `-clean` suffix in the format chosen
     * in settings, so the original take is never touched.
     */
    suspend fun reRender(entry: RecordingEntry, settings: AppSettings): Result<File> {
        if (!entry.canReRender) {
            return Result.failure(IllegalStateException("Only 48 kHz WAV takes can be re-rendered offline."))
        }

        val target = withContext(Dispatchers.IO) { uniqueTarget(entry, settings.encoding.format) }
        val error = withContext(Dispatchers.IO) {
            NativeEngine.renderRecording(
                input = entry.path,
                output = target.absolutePath,
                format = settings.encoding.format,
                bitrateKbps = settings.encoding.bitrateKbps,
                voip = settings.encoding.application == OpusApplication.Voip,
                dsp = settings.dsp,
            )
        }

        return when {
            error == null ->
                Result.failure(IllegalStateException("The native engine is unavailable."))
            error.isNotEmpty() -> {
                target.delete()
                Result.failure(IllegalStateException(error))
            }
            else -> {
                refresh()
                Result.success(target)
            }
        }
    }

    private suspend fun readAll(): List<RecordingEntry> {
        val directory = RecordingStorage.directory(context)
        val files = directory.listFiles { file -> file.isFile && isSupported(file) }?.toList().orEmpty()
        return files.map { entry(it) }
    }

    private suspend fun entry(file: File): RecordingEntry {
        val media = NativeEngine.probeRecording(file.absolutePath)
        val tags = metadata.tags(file.absolutePath).first().mapNotNull(DspTag::fromToken)
        return RecordingEntry(
            path = file.absolutePath,
            name = file.nameWithoutExtension,
            metadata = media,
            sizeBytes = file.length(),
            modifiedAtMillis = file.lastModified(),
            peaks = if (media == null) emptyList() else NativeEngine.analyseRecording(file.absolutePath).toList(),
            tags = tags,
        )
    }

    private fun uniqueTarget(entry: RecordingEntry, format: OutputFormat): File {
        val source = File(entry.path)
        val extension = RecordingStorage.extensionFor(format)
        var candidate = File(source.parentFile, "${source.nameWithoutExtension}-clean.$extension")
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(source.parentFile, "${source.nameWithoutExtension}-clean-$suffix.$extension")
            suffix += 1
        }
        return candidate
    }

    private fun isSupported(file: File): Boolean =
        file.extension.lowercase() in SUPPORTED_EXTENSIONS

    private companion object {
        // Extensions the probe understands; anything else in the folder is left
        // alone rather than listed as an unreadable recording.
        val SUPPORTED_EXTENSIONS = setOf("opus", "ogg", "wav")
    }
}
