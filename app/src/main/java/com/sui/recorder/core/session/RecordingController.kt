package com.sui.recorder.core.session

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.sui.recorder.core.model.InputSource
import com.sui.recorder.service.RecordingForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds [RecordingState] for the UI and sends commands to the service as intents.
 */
class RecordingController(context: Context) {

    private val appContext = context.applicationContext

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    @Volatile
    private var sessionTagList: List<String> = emptyList()

    /// Moves a running take to [source] right away.

    fun applyInputRouting(source: InputSource) {
        if (_state.value !is RecordingState.Active) return
        dispatch(RecordingForegroundService.ACTION_APPLY_INPUT) { intent ->
            intent.putExtra(RecordingForegroundService.EXTRA_INPUT, source.name)
        }
    }

    fun start() {
        when (_state.value) {
            is RecordingState.Active, is RecordingState.Starting, is RecordingState.Stopping -> return
            else -> dispatch(RecordingForegroundService.ACTION_START)
        }
    }

    fun pause() {
        if (_state.value is RecordingState.Active) dispatch(RecordingForegroundService.ACTION_PAUSE)
    }

    fun resume() {
        if (_state.value is RecordingState.Active) dispatch(RecordingForegroundService.ACTION_RESUME)
    }

    fun stop() {
        if (_state.value is RecordingState.Active || _state.value is RecordingState.Starting) {
            dispatch(RecordingForegroundService.ACTION_STOP)
        }
    }

    fun addBookmark() {
        if (_state.value is RecordingState.Active) dispatch(RecordingForegroundService.ACTION_BOOKMARK)
    }

    fun acknowledge() {
        when (_state.value) {
            is RecordingState.Saved, is RecordingState.Failed -> _state.value = RecordingState.Idle
            else -> Unit
        }
    }

    internal fun publish(state: RecordingState) {
        _state.value = state
    }

    internal fun current(): RecordingState = _state.value

    fun setSessionTags(tags: List<String>) {
        sessionTagList = tags
    }

    internal fun sessionTags(): List<String> = sessionTagList

    private fun dispatch(action: String, configure: (Intent) -> Unit = {}) {
        val intent = Intent(appContext, RecordingForegroundService::class.java).setAction(action)
        configure(intent)
        try {
            ContextCompat.startForegroundService(appContext, intent)
        } catch (error: IllegalStateException) {
            _state.value = RecordingState.Failed(error.message ?: "Could not start the recorder")
        }
    }
}
