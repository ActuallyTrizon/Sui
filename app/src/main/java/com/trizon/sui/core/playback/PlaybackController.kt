package com.trizon.sui.core.playback

import com.trizon.sui.core.library.RecordingEntry
import com.trizon.sui.core.nativebridge.NativeEngine
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Playback state shown by the player. */
data class PlaybackState(
    val entry: RecordingEntry? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val loopStartMs: Long? = null,
    val loopEndMs: Long? = null,
    val error: String? = null,
) {
    val hasLoop: Boolean get() = loopStartMs != null && loopEndMs != null
}

/**
 * Plays one recording through the native engine. Every native call runs on
 * the single playback dispatcher; state and the position ticker stay on main.
 */
class PlaybackController(private val engine: NativeEngine = NativeEngine) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val playbackDispatcher = Executors
        .newSingleThreadExecutor { runnable -> Thread(runnable, "sui-playback-io") }
        .asCoroutineDispatcher()

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var ticker: Job? = null

    fun open(entry: RecordingEntry) {
        stopTicker()
        val speed = _state.value.speed

        _state.value = PlaybackState(
            entry = entry,
            isBuffering = true,
            durationMs = entry.durationMs,
            speed = speed,
        )

        scope.launch {
            val error = withContext(playbackDispatcher) { engine.playbackOpen(entry.path) }
            if (_state.value.entry?.path != entry.path) return@launch // a newer open won

            if (error != null) {
                _state.update { it.copy(isBuffering = false, error = error) }
                return@launch
            }

            val applied = withContext(playbackDispatcher) {
                engine.playbackSetSpeed(_state.value.speed)
            }
            if (_state.value.entry?.path != entry.path) return@launch
            _state.update { it.copy(isBuffering = false, speed = applied) }
        }
    }

    fun toggle() {
        if (_state.value.isBuffering) return
        if (_state.value.isPlaying) pause() else play()
    }

    fun play() {
        if (_state.value.isBuffering) return
        val path = _state.value.entry?.path ?: return
        scope.launch {
            val ok = withContext(playbackDispatcher) { engine.playbackSetPlaying(true) }
            if (!ok || _state.value.entry?.path != path) return@launch
            _state.update { it.copy(isPlaying = true, error = null) }
            startTicker()
        }
    }

    fun pause() {
        if (_state.value.isBuffering) return
        stopTicker()
        _state.update { it.copy(isPlaying = false) }
        scope.launch {
            withContext(playbackDispatcher) { engine.playbackSetPlaying(false) }
        }
    }

    fun seekTo(positionMs: Long) {
        if (_state.value.isBuffering) return
        val duration = _state.value.durationMs
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        _state.update { it.copy(positionMs = clamped) }
        scope.launch {
            withContext(playbackDispatcher) { engine.playbackSeekTo(clamped) }
        }
    }

    fun setSpeed(speed: Float) {
        if (_state.value.isBuffering) {
            _state.update { it.copy(speed = speed.coerceIn(0.5f, 2.0f)) }
            return
        }
        scope.launch {
            val applied = withContext(playbackDispatcher) { engine.playbackSetSpeed(speed) }
            _state.update { it.copy(speed = applied) }
        }
    }

    /// Sets the A-B loop region. Null clears it; a start without an end waits for B.
    fun setLoop(startMs: Long?, endMs: Long?) {
        if (_state.value.isBuffering) return
        val start = startMs?.coerceAtLeast(0L)
        val end = if (start == null || endMs == null || endMs <= start) null else endMs
        _state.update {
            it.copy(
                loopStartMs = start,
                loopEndMs = end,
                positionMs = if (start != null) start else it.positionMs,
            )
        }
        val duration = _state.value.durationMs
        val seekTarget = if (start != null && duration > 0L) start.coerceIn(0L, duration) else start
        scope.launch {
            withContext(playbackDispatcher) {
                if (start != null && end != null) {
                    engine.playbackSetLoop(start, end)
                } else {
                    engine.playbackSetLoop(-1L, -1L)
                }
                if (seekTarget != null) engine.playbackSeekTo(seekTarget)
            }
        }
    }

    fun release() {
        stopTicker()
        _state.value = PlaybackState()
        scope.launch {
            withContext(playbackDispatcher) { engine.playbackClose() }
        }
    }

    /// Closes the native player and waits until it releases the file.
    suspend fun releaseAndWait() {
        stopTicker()
        _state.value = PlaybackState()
        withContext(playbackDispatcher) { engine.playbackClose() }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val snapshot = withContext(playbackDispatcher) { engine.playbackState() }
                if (snapshot == null) {
                    _state.update { it.copy(isPlaying = false) }
                    break
                }
                val playing = snapshot[2] == 1L
                val ended = snapshot[3] == 1L
                val nativeError = if (!playing && !ended) {
                    withContext(playbackDispatcher) { engine.playbackError() }
                } else {
                    ""
                }
                _state.update { current ->
                    current.copy(
                        positionMs = snapshot[0],
                        durationMs = if (snapshot[1] > 0) snapshot[1] else current.durationMs,
                        isPlaying = playing,
                        error = if (ended) {
                            null
                        } else if (nativeError.isNotEmpty()) {
                            nativeError
                        } else {
                            current.error
                        },
                    )
                }
                if (!playing) break
                delay(TICK_MS)
            }
            ticker = null
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private companion object {
        const val TICK_MS = 100L
    }
}
