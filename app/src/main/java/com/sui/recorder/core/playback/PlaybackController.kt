package com.sui.recorder.core.playback

import com.sui.recorder.core.library.RecordingEntry
import com.sui.recorder.core.nativebridge.NativeEngine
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

/**
 * Playback state exposed to the UI.
 *
 * @param loopStartMs / [loopEndMs] an A-B region, both null when looping is off
 * @param error user-facing message from the player, cleared on the next open
 */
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
 * Playback of a single recording, on Sui's own engine.
 *
 * v0.1.0 played through Media3, which meant the platform Opus decoder: files
 * that device did not support simply failed. The native engine decodes `.opus`
 * with opusfile and `.wav` directly, time-stretches with Sonic at any speed from
 * 0.5x to 2.0x without shifting the pitch, and seeks sample-accurately, so
 * behaviour no longer depends on the device.
 *
 * Opening a take touches the file system and opens an Oboe stream, so it runs on
 * [Dispatchers.IO]; the state updates and the position ticker stay on the main
 * thread, which is where the screen reads them.
 */
class PlaybackController(private val engine: NativeEngine = NativeEngine) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Native open/close run one at a time, in call order: a quick close then
    // open of another take must never let the close land after the open.
    private val playbackDispatcher = Executors
        .newSingleThreadExecutor { runnable -> Thread(runnable, "sui-playback-io") }
        .asCoroutineDispatcher()

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var ticker: Job? = null

    /** Points the player at [entry] and prepares it, paused at the start. */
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

            // Apply the speed selected while the take was still opening, not
            // the value captured before the open started.
            val applied = engine.playbackSetSpeed(_state.value.speed)
            _state.update { it.copy(isBuffering = false, speed = applied) }
        }
    }

    fun toggle() {
        if (_state.value.isBuffering) return
        if (_state.value.isPlaying) pause() else play()
    }

    fun play() {
        if (_state.value.isBuffering) return
        if (!engine.playbackSetPlaying(true)) return
        _state.update { it.copy(isPlaying = true, error = null) }
        startTicker()
    }

    fun pause() {
        if (_state.value.isBuffering) return
        engine.playbackSetPlaying(false)
        _state.update { it.copy(isPlaying = false) }
        stopTicker()
    }

    fun seekTo(positionMs: Long) {
        if (_state.value.isBuffering) return
        val duration = _state.value.durationMs
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        engine.playbackSeekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    /** Returns the speed that was applied (the engine clamps to 0.5x - 2.0x). */
    fun setSpeed(speed: Float) {
        if (_state.value.isBuffering) {
            // The take is still opening; open() applies the current state speed
            // once the engine is ready.
            _state.update { it.copy(speed = speed.coerceIn(0.5f, 2.0f)) }
            return
        }
        val applied = engine.playbackSetSpeed(speed)
        _state.update { it.copy(speed = applied) }
    }

    /**
     * Sets the A-B region.
     *
     * A start without an end is a pending A point (the UI asks for one and then
     * the other); passing null for both clears the region. An end that is not
     * after the start is dropped rather than creating a zero-length loop.
     */
    fun setLoop(startMs: Long?, endMs: Long?) {
        if (_state.value.isBuffering) return
        val start = startMs?.coerceAtLeast(0L)
        val end = if (start == null || endMs == null || endMs <= start) null else endMs
        _state.update { it.copy(loopStartMs = start, loopEndMs = end) }

        // The engine wraps the playhead itself, on the decoder thread, so the
        // loop point is not tied to the ticker's resolution.
        if (start != null && end != null) {
            engine.playbackSetLoop(start, end)
        } else {
            engine.playbackSetLoop(-1L, -1L)
        }
        if (start != null) seekTo(start)
    }

    /** Stops playback and forgets the open recording. */
    fun release() {
        stopTicker()
        scope.launch {
            withContext(playbackDispatcher) { engine.playbackClose() }
        }
        _state.value = PlaybackState()
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val snapshot = engine.playbackState()
                if (snapshot == null) {
                    _state.update { it.copy(isPlaying = false) }
                    break
                }
                val playing = snapshot[2] == 1L
                val ended = snapshot[3] == 1L
                _state.update { current ->
                    current.copy(
                        positionMs = snapshot[0],
                        durationMs = if (snapshot[1] > 0) snapshot[1] else current.durationMs,
                        isPlaying = playing,
                        error = if (ended) null else current.error,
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
