package com.sui.recorder.core.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.sui.recorder.core.library.RecordingEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
 * Media3/ExoPlayer playback of a single recording.
 *
 * One player instance is kept for the life of the process and re-pointed at
 * whichever take the user opens, which avoids the setup cost of creating an
 * ExoPlayer per tap. All methods must be called from the main thread (the
 * screen does); the position ticker runs on [Dispatchers.Main] for the same
 * reason.
 *
 * Pitch is always 1.0 alongside the speed factor: ExoPlayer's Sonic processor
 * then time-stretches without shifting the voice, which is what "playback speed
 * with pitch preservation" means here.
 */
// ExoPlayer itself is marked @UnstableApi; the surface used here (build,
// prepare, seek, playback parameters) has been stable across media3 1.x.
@OptIn(UnstableApi::class)
class PlaybackController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var player: ExoPlayer? = null
    private var ticker: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) startTicker() else stopTicker()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val buffering = playbackState == Player.STATE_BUFFERING
            val ended = playbackState == Player.STATE_ENDED
            _state.update { current ->
                current.copy(
                    isBuffering = buffering,
                    isPlaying = if (ended) false else current.isPlaying,
                    positionMs = if (ended) current.durationMs else current.positionMs,
                )
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _state.update {
                it.copy(isPlaying = false, isBuffering = false, error = error.errorCodeName)
            }
        }
    }

    /** Points the player at [entry] and starts from the beginning, paused. */
    fun open(entry: RecordingEntry) {
        val current = ensurePlayer()
        current.stop()
        _state.value = PlaybackState(
            entry = entry,
            durationMs = if (entry.durationMs > 0) entry.durationMs else 0L,
            speed = _state.value.speed,
        )
        current.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(java.io.File(entry.path))))
        current.prepare()
        current.playWhenReady = false
    }

    fun toggle() {
        val current = player ?: return
        if (current.isPlaying) current.pause() else current.play()
    }

    fun pause() {
        player?.pause()
    }

    fun seekTo(positionMs: Long) {
        val current = player ?: return
        current.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        player?.playbackParameters = PlaybackParameters(clamped, PITCH_UNCHANGED)
        _state.update { it.copy(speed = clamped) }
    }

    /**
     * Sets the A-B region.
     *
     * A start without an end is a pending A point (the UI asks for one and then
     * the other); passing null for both clears the region. An end that is not
     * after the start is dropped rather than creating a zero-length loop.
     */
    fun setLoop(startMs: Long?, endMs: Long?) {
        val start = startMs?.coerceAtLeast(0L)
        val end = if (start == null || endMs == null || endMs <= start) null else endMs
        _state.update { it.copy(loopStartMs = start, loopEndMs = end) }
        if (start != null) seekTo(start)
    }

    /** Stops playback and forgets the open recording. */
    fun release() {
        stopTicker()
        player?.stop()
        player?.clearMediaItems()
        _state.value = PlaybackState()
    }

    private fun ensurePlayer(): ExoPlayer =
        player ?: ExoPlayer.Builder(appContext).build().also { built ->
            built.addListener(listener)
            built.playbackParameters = PlaybackParameters(_state.value.speed, PITCH_UNCHANGED)
            player = built
        }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val current = player ?: break
                var position = current.currentPosition
                val loopStart = _state.value.loopStartMs
                val loopEnd = _state.value.loopEndMs
                if (loopStart != null && loopEnd != null && position >= loopEnd) {
                    current.seekTo(loopStart)
                    position = loopStart
                }
                _state.update {
                    it.copy(
                        positionMs = position,
                        durationMs = if (current.duration > 0) current.duration else it.durationMs,
                    )
                }
                delay(TICK_MS)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private companion object {
        const val TICK_MS = 100L
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f
        const val PITCH_UNCHANGED = 1.0f
    }
}
