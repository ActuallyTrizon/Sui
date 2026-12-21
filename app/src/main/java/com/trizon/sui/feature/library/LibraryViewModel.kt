package com.trizon.sui.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.trizon.sui.core.data.SettingsRepository
import com.trizon.sui.core.library.LibrarySort
import com.trizon.sui.core.library.LibraryState
import com.trizon.sui.core.library.RecordingEntry
import com.trizon.sui.core.library.RecordingExporter
import com.trizon.sui.core.library.RecordingRepository
import com.trizon.sui.core.library.sortedFor
import com.trizon.sui.core.model.AppSettings
import com.trizon.sui.core.playback.PlaybackController
import com.trizon.sui.core.playback.PlaybackState
import com.trizon.sui.di.AppContainer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One-shot outcome the screen turns into a snackbar. */
sealed interface LibraryNotice {
    data class Rendered(val fileName: String) : LibraryNotice
    data class RenderFailed(val reason: String?) : LibraryNotice
    data object DeleteFailed : LibraryNotice
    data class Renamed(val fileName: String) : LibraryNotice
    data class RenameFailed(val reason: String?) : LibraryNotice
    data object Exported : LibraryNotice
    data object ExportFailed : LibraryNotice
    data object ShareFailed : LibraryNotice
}

/** Screen state for the library and player. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(
    private val library: RecordingRepository,
    private val playback: PlaybackController,
    private val exporter: RecordingExporter,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val libraryState: StateFlow<LibraryState> = library.state

    val playbackState: StateFlow<PlaybackState> = playback.state

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _sort = MutableStateFlow(LibrarySort.Newest)
    val sort: StateFlow<LibrarySort> = _sort.asStateFlow()

    private val _notice = MutableStateFlow<LibraryNotice?>(null)
    val notice: StateFlow<LibraryNotice?> = _notice.asStateFlow()

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    val entries: StateFlow<List<RecordingEntry>> =
        combine(library.state, _query, _sort) { state, query, sort ->
            val needle = query.trim().lowercase()
            val matches = if (needle.isEmpty()) {
                state.entries
            } else {
                state.entries.filter { entry -> entry.name.lowercase().contains(needle) }
            }
            matches.sortedFor(sort)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    val bookmarks: StateFlow<List<Long>> = playback.state
        .map { it.entry?.path }
        .distinctUntilChanged()
        .flatMapLatest { path ->
            if (path == null) flowOf(emptyList<Long>()) else library.bookmarks(path)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AppSettings())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { library.refresh() }
    }

    fun setQuery(value: String) {
        _query.value = value
    }

    fun setSort(value: LibrarySort) {
        _sort.value = value
    }

    fun open(entry: RecordingEntry) = playback.open(entry)

    fun togglePlayback() = playback.toggle()

    fun seekTo(positionMs: Long) = playback.seekTo(positionMs)

    fun setSpeed(speed: Float) = playback.setSpeed(speed)

    fun clearLoop() = playback.setLoop(null, null)

    fun markLoopPoint() {
        val state = playback.state.value
        val position = state.positionMs
        when {
            state.loopStartMs == null -> playback.setLoop(position, null)
            state.loopEndMs == null && position > state.loopStartMs ->
                playback.setLoop(state.loopStartMs, position)
            else -> playback.setLoop(position, null)
        }
    }

    fun closePlayer() = playback.release()

    fun addBookmark() {
        val state = playback.state.value
        val entry = state.entry ?: return
        viewModelScope.launch { library.addBookmark(entry.path, state.positionMs) }
    }

    fun removeBookmark(positionMs: Long) {
        val entry = playback.state.value.entry ?: return
        viewModelScope.launch { library.removeBookmark(entry.path, positionMs) }
    }

    fun delete(entry: RecordingEntry) {
        viewModelScope.launch {
            if (playback.state.value.entry?.path == entry.path) playback.releaseAndWait()
            if (!library.delete(entry)) _notice.value = LibraryNotice.DeleteFailed
        }
    }

    fun rename(entry: RecordingEntry, newName: String) {
        viewModelScope.launch {
            if (playback.state.value.entry?.path == entry.path) playback.releaseAndWait()
            val result = library.rename(entry, newName)
            result.fold(
                onSuccess = { renamed ->
                    _notice.value = LibraryNotice.Renamed(renamed.name)
                },
                onFailure = { error ->
                    _notice.value = LibraryNotice.RenameFailed(error.message)
                },
            )
        }
    }

    fun reRender(entry: RecordingEntry) {
        if (_working.value) return
        viewModelScope.launch {
            _working.value = true
            val settings = settingsRepository.settings.first()
            val result = library.reRender(entry, settings)
            _working.value = false
            _notice.value = result.fold(
                onSuccess = { file -> LibraryNotice.Rendered(file.name) },
                onFailure = { error -> LibraryNotice.RenderFailed(error.message) },
            )
        }
    }

    fun shareIntent(entry: RecordingEntry) = exporter.shareIntent(entry)

    fun shareFailed() {
        _notice.value = LibraryNotice.ShareFailed
    }

    fun exportTargetName(entry: RecordingEntry): String =
        entry.name + "." + entry.path.substringAfterLast('.')

    fun mimeType(entry: RecordingEntry): String = exporter.mimeType(entry)

    fun exportTo(entry: RecordingEntry, target: Uri) {
        viewModelScope.launch {
            val result = exporter.copyTo(entry, target)
            _notice.value = if (result.isSuccess) LibraryNotice.Exported else LibraryNotice.ExportFailed
        }
    }

    fun dismissNotice() {
        _notice.value = null
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer<LibraryViewModel> {
                LibraryViewModel(
                    library = container.recordingRepository,
                    playback = container.playbackController,
                    exporter = container.recordingExporter,
                    settingsRepository = container.settingsRepository,
                )
            }
        }
    }
}
