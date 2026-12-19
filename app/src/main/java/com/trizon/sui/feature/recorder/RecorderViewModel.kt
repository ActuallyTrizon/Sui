package com.trizon.sui.feature.recorder

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.trizon.sui.core.data.SettingsRepository
import com.trizon.sui.core.library.toTags
import com.trizon.sui.core.model.DspSettings
import com.trizon.sui.core.model.VisualizerStyle
import com.trizon.sui.core.mode.ModeManager
import com.trizon.sui.core.mode.PrivilegeMode
import com.trizon.sui.core.mode.PrivilegeState
import com.trizon.sui.core.nativebridge.NativeEngine
import com.trizon.sui.core.session.RecordingController
import com.trizon.sui.core.session.RecordingState
import com.trizon.sui.di.AppContainer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RecorderViewModel(
    private val settingsRepository: SettingsRepository,
    private val modeManager: ModeManager,
    private val recordingController: RecordingController,
) : ViewModel() {

    val dsp: StateFlow<DspSettings> = settingsRepository.settings
        .map { it.dsp }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DspSettings())

    val visualizer: StateFlow<VisualizerStyle> = settingsRepository.settings
        .map { it.visualizer }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), VisualizerStyle.Bars)

    val privilege: StateFlow<PrivilegeState> = modeManager.state

    /** Mirrors the foreground service; survives activity recreation. */
    val recording: StateFlow<RecordingState> = recordingController.state

    /** Reported by the native library, or "unavailable" if it failed to load. */
    val engineInfo: String = NativeEngine.buildInfo

    fun startRecording() = recordingController.start()

    fun pauseRecording() = recordingController.pause()

    fun resumeRecording() = recordingController.resume()

    fun stopRecording() = recordingController.stop()

    fun addBookmark() = recordingController.addBookmark()

    /** Dismisses a finished or failed take banner. */
    fun acknowledgeRecording() = recordingController.acknowledge()

    fun setVoiceIsolation(enabled: Boolean) = updateDsp { it.copy(voiceIsolation = enabled) }

    fun setEchoCancellation(enabled: Boolean) = updateDsp { it.copy(echoCancellation = enabled) }

    fun setAutoGain(enabled: Boolean) = updateDsp { it.copy(autoGain = enabled) }

    fun setRawBypass(enabled: Boolean) = updateDsp { it.copy(rawBypass = enabled) }

    fun dismissFallbackNotice() = modeManager.clearFallbackNotice()

    /** Surfaces the Shizuku permission dialog; a no-op when Shizuku is absent. */
    fun requestShizukuPermission() {
        modeManager.requestShizukuPermission()
    }

    /** Switches the running mode live, without an app restart. */
    fun setPreferredMode(shizuku: Boolean) {
        modeManager.setPreferredMode(if (shizuku) PrivilegeMode.Shizuku else PrivilegeMode.Base)
    }

    /**
     * Persists the toggle and, when a take is running, applies it to the live
     * graph as well. The native side clamps and returns what it actually uses.
     */
    private fun updateDsp(transform: (DspSettings) -> DspSettings) {
        viewModelScope.launch {
            var applied: DspSettings? = null
            settingsRepository.update { current ->
                val next = transform(current.dsp)
                applied = next
                current.copy(dsp = next)
            }
            applied?.let { dsp ->
                val active = recordingController.state.value as? RecordingState.Active ?: return@launch
                NativeEngine.setDspConfig(dsp)
                // Keep the take's tags truthful when a toggle changes mid-session;
                // they are written to the index when the take is saved.
                recordingController.setSessionTags(dsp.toTags().map { it.token })
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer<RecorderViewModel> {
                RecorderViewModel(
                    settingsRepository = container.settingsRepository,
                    modeManager = container.modeManager,
                    recordingController = container.recordingController,
                )
            }
        }
    }
}
