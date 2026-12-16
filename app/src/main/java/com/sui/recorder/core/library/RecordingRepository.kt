package com.sui.recorder.core.library

import android.content.Context
import com.sui.recorder.core.data.LegacyMetadataStore
import com.sui.recorder.core.data.db.BookmarkEntity
import com.sui.recorder.core.data.db.RecordingDao
import com.sui.recorder.core.data.db.RecordingEntity
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.MediaMetadata
import com.sui.recorder.core.model.OpusApplication
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.nativebridge.NativeEngine
import com.sui.recorder.core.session.RecordingStorage
import com.sui.recorder.core.util.NamingTemplate
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the library screen renders. */
data class LibraryState(
    val loading: Boolean = true,
    val entries: List<RecordingEntry> = emptyList(),
) {
    val isEmpty: Boolean get() = !loading && entries.isEmpty()
}

/**
 * Single source of truth for the recordings list.
 *
 * Room holds the index and pushes every change to the UI as a new emission of
 * [state], so a take that finishes appears without a restart and without a
 * rescan. The folder on disk is still authoritative: [refresh] reconciles the
 * two, adding files that have no row and dropping rows whose file is gone.
 *
 * Waveform data is written once, when the take is saved, from the envelope the
 * DSP thread built during capture. Nothing here decodes audio for the list.
 */
class RecordingRepository(
    private val context: Context,
    private val dao: RecordingDao,
    private val legacy: LegacyMetadataStore,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reconciling = MutableStateFlow(true)
    private val bookmarkMutex = Mutex()
    private val refreshMutex = Mutex()

    val state: StateFlow<LibraryState> =
        combine(dao.observeRecordings(), reconciling) { rows, busy ->
            LibraryState(loading = busy, entries = rows.map(::toEntry))
        }.stateIn(scope, SharingStarted.Eagerly, LibraryState())

    // --- reconciliation with the folder --------------------------------------

    /**
     * Re-reads the folder and imports the pre-Room notes once.
     *
     * Serialized so two callers (ViewModel init and the Library screen
     * entering composition) cannot import the same legacy notes twice.
     */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            reconciling.value = true
            try {
                reconcile()
                importLegacyNotes()
            } finally {
                reconciling.value = false
            }
        }
    }

    private suspend fun reconcile() {
        val files = directory()
            .listFiles { file -> file.isFile && file.extension.lowercase() in SUPPORTED_EXTENSIONS }
            ?.toList()
            .orEmpty()
        val known = dao.recordings().associateBy { it.path }
        val onDisk = files.mapTo(HashSet()) { it.absolutePath }

        for (file in files) {
            val row = known[file.absolutePath]
            // A new file, or one whose size changed under us (re-render, rename
            // by hand, MTP copy): probe it and take one envelope measurement.
            if (row == null || row.sizeBytes != file.length()) {
                // Pass 0 so the freshly probed duration wins over any old row.
                dao.upsert(snapshot(file, row?.tags.orEmpty(), 0L))
            }
        }

        for (stale in known.keys - onDisk) {
            dao.delete(stale)
            dao.deleteBookmarks(stale)
        }
    }

    /**
     * Adds the notes the old DataStore held for recordings that are now in the
     * index. No-ops after the first call.
     */
    private suspend fun importLegacyNotes() {
        val notes = runCatching { legacy.drain() }.getOrDefault(emptyList())
        if (notes.isEmpty()) return

        val rows = dao.recordings().associateBy { it.path }
        for (note in notes) {
            val row = rows[note.path] ?: continue
            if (row.tags.isEmpty() && note.tags.isNotEmpty()) {
                dao.upsert(row.copy(tags = note.tags))
            }
            val existing = dao.bookmarks(note.path).toSet()
            for (position in note.bookmarks) {
                if (existing.none { kotlin.math.abs(it - position) < BOOKMARK_MERGE_MS }) {
                    dao.insertBookmark(
                        BookmarkEntity(
                            recordingPath = note.path,
                            positionMs = position,
                            createdAtMillis = System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
    }

    // --- saving a take -------------------------------------------------------

    /**
     * Records a take that has just been finalised.
     *
     * [peaks] comes from the live envelope (`NativeEngine.recordingPeaks()`), so
     * a capture never pays for a decode of its own file. The insert runs in this
     * repository's scope rather than the caller's: the foreground service stops
     * right after a save, and its scope would cancel the write mid-flight.
     *
     * @param durationMs container duration; a zero falls back to the probe
     */
    fun save(path: String, durationMs: Long, tags: List<String>, peaks: List<Float>) {
        scope.launch {
            runCatching {
                val file = File(path)
                if (!file.exists()) return@runCatching
                val envelope = if (peaks.isNotEmpty()) {
                    peaks
                } else {
                    NativeEngine.analyseRecording(path).toList()
                }
                dao.upsert(snapshot(file, tags, durationMs, envelope))
            }
        }
    }

    /** Removes a take and its bookmarks. */
    suspend fun delete(entry: RecordingEntry): Boolean = withContext(Dispatchers.IO) {
        val file = File(entry.path)
        val deleted = runCatching { file.delete() }.getOrDefault(false)
        // A file that is already gone still counts as removed, so the index entry
        // can be cleaned up instead of reporting a failure forever.
        val removed = deleted || !file.exists()
        if (removed) {
            dao.delete(entry.path)
            dao.deleteBookmarks(entry.path)
        }
        removed
    }

    /**
     * Renames a take on disk and in the index, keeping its extension.
     *
     * The new base name is sanitised like a template result; a blank result or
     * a name already taken in the folder is refused rather than overwriting.
     */
    suspend fun rename(entry: RecordingEntry, newBaseName: String): Result<RecordingEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val source = File(entry.path)
                require(source.isFile) { "The recording is gone." }
                val base = NamingTemplate.sanitize(newBaseName)
                val extension = source.extension
                val target = File(source.parentFile, if (extension.isEmpty()) base else "$base.$extension")
                if (target.absolutePath == source.absolutePath) return@runCatching entry
                require(!target.exists()) { "A recording with that name already exists." }
                if (!source.renameTo(target)) error("Could not rename the file.")
                val oldPath = entry.path
                val newPath = target.absolutePath
                dao.rename(oldPath, newPath, target.nameWithoutExtension)
                dao.renameBookmarks(oldPath, newPath)
                entry.copy(path = newPath, name = target.nameWithoutExtension)
            }
        }

    /**
     * Applies the enhancement graph to an existing WAV or Opus take.
     *
     * The result is a sibling file with a `-clean` suffix in the format chosen
     * in settings, so the original take is never touched.
     */
    suspend fun reRender(entry: RecordingEntry, settings: AppSettings): Result<File> {
        if (!entry.canReRender) {
            return Result.failure(IllegalStateException("Only 48 kHz recordings can be re-rendered offline."))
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

    // --- bookmarks -----------------------------------------------------------

    fun bookmarks(path: String): Flow<List<Long>> = dao.observeBookmarks(path)

    /**
     * Drops a marker at [positionMs]; taps closer than 250 ms are one marker.
     *
     * @return true when a new marker was inserted, false when it merged into an
     *         existing one, so callers can keep their counters truthful
     */
    suspend fun addBookmark(path: String, positionMs: Long): Boolean {
        if (positionMs < 0) return false
        return withContext(Dispatchers.IO) {
            bookmarkMutex.withLock {
                val existing = dao.bookmarks(path)
                if (existing.any { kotlin.math.abs(it - positionMs) < BOOKMARK_MERGE_MS }) {
                    false
                } else {
                    dao.insertBookmark(
                        BookmarkEntity(
                            recordingPath = path,
                            positionMs = positionMs,
                            createdAtMillis = System.currentTimeMillis(),
                        ),
                    )
                    true
                }
            }
        }
    }

    suspend fun removeBookmark(path: String, positionMs: Long) {
        withContext(Dispatchers.IO) { dao.deleteBookmark(path, positionMs) }
    }

    // --- mapping -------------------------------------------------------------

    /** Builds a row from the file itself; the only place that reads a container. */
    private fun snapshot(
        file: File,
        tags: List<String>,
        durationMs: Long,
        peaks: List<Float>? = null,
    ): RecordingEntity {
        val path = file.absolutePath
        val media = NativeEngine.probeRecording(path)
        val format = media?.format ?: OutputFormat.Opus
        return RecordingEntity(
            path = path,
            name = file.nameWithoutExtension,
            format = format.name,
            sampleRate = media?.sampleRate ?: NativeEngine.sampleRate,
            channels = media?.channels ?: 1,
            bitrateKbps = media?.bitrateKbps ?: 0,
            durationMs = if (durationMs > 0L) durationMs else media?.durationMs ?: 0L,
            sizeBytes = file.length(),
            recordedAtMillis = file.lastModified(),
            peaks = peaks ?: NativeEngine.analyseRecording(path).toList(),
            tags = tags,
        )
    }

    private fun toEntry(row: RecordingEntity): RecordingEntry {
        val format = OutputFormat.entries.firstOrNull { it.name == row.format }
        return RecordingEntry(
            path = row.path,
            name = row.name,
            metadata = format?.let {
                MediaMetadata(
                    durationMs = row.durationMs,
                    sampleRate = row.sampleRate,
                    channels = row.channels,
                    bitrateKbps = row.bitrateKbps,
                    format = it,
                )
            },
            sizeBytes = row.sizeBytes,
            modifiedAtMillis = row.recordedAtMillis,
            peaks = row.peaks,
            tags = row.tags.mapNotNull(DspTag::fromToken),
        )
    }

    private fun directory(): File = RecordingStorage.directory(context)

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

    private companion object {
        // Extensions the probe understands; anything else in the folder is left
        // alone rather than listed as an unreadable recording.
        val SUPPORTED_EXTENSIONS = setOf("opus", "ogg", "wav")
        const val BOOKMARK_MERGE_MS = 250L
    }
}
