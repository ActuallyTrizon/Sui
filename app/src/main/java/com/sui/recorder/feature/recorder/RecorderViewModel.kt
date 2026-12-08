package com.sui.recorder.feature.recorder

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.sui.recorder.core.data.SettingsRepository
import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.VisualizerStyle
import com.sui.recorder.core.mode.ModeManager
import com.sui.recorder.core.mode.PrivilegeState
import com.sui.recorder.core.nativebridge.NativeEngine
import com.sui.recorder.di.AppContainer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RecorderViewModel(
    private val settingsRepository: SettingsRepository,
    private val modeManager: ModeManager,
) : ViewModel() {

    val dsp: StateFlow<DspSettings> = settingsRepository.settings
        .map { it.dsp }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DspSettings())

    val visualizer: StateFlow<VisualizerStyle> = settingsRepository.settings
        .map { it.visualizer }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), VisualizerStyle.Bars)

    val privilege: StateFlow<PrivilegeState> = modeManager.state

    /** Reported by the native library, or "unavailable" if it failed to load. */
    val engineInfo: String = NativeEngine.buildInfo

    fun setVoiceIsolation(enabled: Boolean) = updateDsp { it.copy(voiceIsolation = enabled) }

    fun setEchoCancellation(enabled: Boolean) = updateDsp { it.copy(echoCancellation = enabled) }

    fun setAutoGain(enabled: Boolean) = updateDsp { it.copy(autoGain = enabled) }

    fun setRawBypass(enabled: Boolean) = updateDsp { it.copy(rawBypass = enabled) }

    fun dismissFallbackNotice() = modeManager.clearFallbackNotice()

    /** Surfaces the Shizuku permission dialog; a no-op when Shizuku is absent. */
    fun requestShizukuPermission() {
        modeManager.requestShizukuPermission()
    }

    private fun updateDsp(transform: (DspSettings) -> DspSettings) {
        viewModelScope.launch {
            settingsRepository.update { current ->
                current.copy(dsp = transform(current.dsp))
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
                )
            }
        }
    }
}
