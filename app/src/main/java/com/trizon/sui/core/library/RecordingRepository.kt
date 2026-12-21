package com.trizon.sui.core.library

import android.content.Context
import com.trizon.sui.core.data.LegacyMetadataStore
import com.trizon.sui.core.data.db.BookmarkEntity
import com.trizon.sui.core.data.db.RecordingDao
import com.trizon.sui.core.data.db.RecordingEntity
import com.trizon.sui.core.model.AppSettings
import com.trizon.sui.core.model.MediaMetadata
import com.trizon.sui.core.model.OpusApplication
import com.trizon.sui.core.model.OutputFormat
import com.trizon.sui.core.nativebridge.NativeEngine
import com.trizon.sui.core.session.RecordingStorage
import com.trizon.sui.core.util.NamingTemplate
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

/** Keeps Room in sync with the recordings folder. */
class RecordingRepository(
    private val context: Context,
    private val dao: RecordingDao,
    private val legacy: LegacyMetadataStore,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reconciling = MutableStateFlow(true)

    @Volatile
    private var activeRecordingPath: String? = null

    /// Marks the take the foreground service is still writing, so refresh skips it.
    fun setActiveRecording(path: String?) {
        activeRecordingPath = path
    }
    private val bookmarkMutex = Mutex()
    private val refreshMutex = Mutex()

    val state: StateFlow<LibraryState> =
        combine(dao.observeRecordings(), reconciling) { rows, busy ->
            LibraryState(loading = busy, entries = rows.map(::toEntry))
        }.stateIn(scope, SharingStarted.Eagerly, LibraryState())

    /// Re-reads the folder and imports old notes once.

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
        val active = activeRecordingPath
        val files = directory()
            .listFiles { file -> file.isFile && file.extension.lowercase() in SUPPORTED_EXTENSIONS }
            ?.filter { file -> RecordingStorage.isManaged(context, file) && file.absolutePath != active }
            ?: emptyList()
        val known = dao.recordings().associateBy { it.path }
        val onDisk = files.mapTo(HashSet()) { it.absolutePath }

        for (file in files) {
            val row = known[file.absolutePath]
            if (row == null || row.sizeBytes != file.length()) {
                dao.upsert(snapshot(file, row?.tags.orEmpty(), 0L))
            }
        }

        for (stale in known.keys - onDisk) {
            dao.deleteWithBookmarks(stale)
        }
    }

    /// Imports notes from the old DataStore once.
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

    /// Saves a finished take using its live waveform envelope.

    fun save(path: String, durationMs: Long, tags: List<String>, peaks: List<Float>) {
        scope.launch {
            runCatching {
                val file = File(path)
                if (!file.exists() || !RecordingStorage.isManaged(context, file)) return@runCatching
                val envelope = if (peaks.isNotEmpty()) {
                    peaks
                } else {
                    NativeEngine.analyseRecording(path).toList()
                }
                dao.upsert(snapshot(file, tags, durationMs, envelope))
            }
        }
    }

    suspend fun delete(entry: RecordingEntry): Boolean = withContext(Dispatchers.IO) {
        val file = File(entry.path)
        if (!RecordingStorage.isManaged(context, file)) return@withContext false
        if (file.absolutePath == activeRecordingPath) return@withContext false
        val deleted = runCatching { file.delete() }.getOrDefault(false)
        val removed = deleted || !file.exists()
        if (removed) {
            dao.deleteWithBookmarks(entry.path)
        }
        removed
    }

    /// Renames a take on disk and in the index.

    suspend fun rename(entry: RecordingEntry, newBaseName: String): Result<RecordingEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val source = File(entry.path)
                require(source.isFile && RecordingStorage.isManaged(context, source)) {
                    "The recording is gone."
                }
                val base = NamingTemplate.sanitize(newBaseName)
                val extension = source.extension
                val target = File(source.parentFile, if (extension.isEmpty()) base else "$base.$extension")
                require(RecordingStorage.isManaged(context, target)) { "Invalid recording name." }
                if (target.absolutePath == source.absolutePath) return@runCatching entry
                require(!target.exists()) { "A recording with that name already exists." }
                if (!source.renameTo(target)) error("Could not rename the file.")
                val oldPath = entry.path
                val newPath = target.absolutePath
                try {
                    dao.renameWithBookmarks(oldPath, newPath, target.nameWithoutExtension)
                } catch (error: Exception) {
                    // Put the file back so disk and index do not diverge.
                    target.renameTo(source)
                    throw IllegalStateException("Could not update the library index.", error)
                }
                entry.copy(path = newPath, name = target.nameWithoutExtension)
            }
        }

    /// Writes a `-clean` copy of a take with the current DSP settings.

    suspend fun reRender(entry: RecordingEntry, settings: AppSettings): Result<File> {
        if (!entry.canReRender) {
            return Result.failure(IllegalStateException("Only 48 kHz recordings can be re-rendered offline."))
        }
        val source = File(entry.path)
        if (!RecordingStorage.isManaged(context, source)) {
            return Result.failure(IllegalStateException("The recording is gone."))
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

    fun bookmarks(path: String): Flow<List<Long>> = dao.observeBookmarks(path)

    /// Adds a bookmark; returns false when it merges into a nearby one.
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
        val SUPPORTED_EXTENSIONS = setOf("opus", "ogg", "wav")
        const val BOOKMARK_MERGE_MS = 250L
    }
}
