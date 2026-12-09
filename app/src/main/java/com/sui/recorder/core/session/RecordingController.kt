package com.sui.recorder.core.session

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.sui.recorder.service.RecordingForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The single owner of [RecordingState], and the only thing the UI talks to.
 *
 * Commands are delivered to [RecordingForegroundService] as start-service
 * intents rather than binder transactions, so nothing leaks if the activity is
 * recreated mid-take. The service writes the resulting state back here; both
 * live in the same process, which is why this is a plain object in the DI graph
 * rather than an AIDL interface.
 */
class RecordingController(context: Context) {

    private val appContext = context.applicationContext

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    fun start() = dispatch(RecordingForegroundService.ACTION_START)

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

    /** Clears a finished or failed take once the UI has shown it. */
    fun acknowledge() {
        when (_state.value) {
            is RecordingState.Saved, is RecordingState.Failed -> _state.value = RecordingState.Idle
            else -> Unit
        }
    }

    // --- service-facing updates ---------------------------------------------

    internal fun publish(state: RecordingState) {
        _state.value = state
    }

    internal fun current(): RecordingState = _state.value

    private fun dispatch(action: String) {
        val intent = Intent(appContext, RecordingForegroundService::class.java).setAction(action)
        try {
            // startForegroundService is required on O+: the service must post its
            // notification within a few seconds of being created.
            ContextCompat.startForegroundService(appContext, intent)
        } catch (error: IllegalStateException) {
            // Background start restrictions. The UI can only trigger this when it
            // was visible moments ago, but the take still must not be lost.
            _state.value = RecordingState.Failed(error.message ?: "Could not start the recorder")
        }
    }
}
