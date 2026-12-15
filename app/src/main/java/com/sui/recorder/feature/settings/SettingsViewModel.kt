package com.sui.recorder.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.sui.recorder.core.data.SettingsRepository
import com.sui.recorder.core.model.AccentPreset
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.InputSource
import com.sui.recorder.core.model.OpusApplication
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.library.toTags
import com.sui.recorder.core.model.VisualizerStyle
import com.sui.recorder.core.mode.ModeManager
import com.sui.recorder.core.mode.PrivilegeMode
import com.sui.recorder.core.mode.PrivilegeState
import com.sui.recorder.core.nativebridge.NativeEngine
import com.sui.recorder.core.session.RecordingController
import com.sui.recorder.core.session.RecordingState
import com.sui.recorder.di.AppContainer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val repository: SettingsRepository,
    private val modeManager: ModeManager,
    private val recordingController: RecordingController,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AppSettings())

    val privilege: StateFlow<PrivilegeState> = modeManager.state

    fun setDynamicColor(enabled: Boolean) = edit { copy(theme = theme.copy(dynamicColor = enabled)) }

    fun setAmoled(enabled: Boolean) = edit { copy(theme = theme.copy(amoled = enabled)) }

    fun setAccent(accent: AccentPreset) = edit { copy(theme = theme.copy(accent = accent)) }

    fun setVisualizer(style: VisualizerStyle) = edit { copy(visualizer = style) }

    fun setNamingTemplate(template: String) = edit { copy(namingTemplate = template) }

    fun setVadThreshold(value: Float) = edit { copy(dsp = dsp.copy(vadThreshold = value)) }

    fun setAecTailMs(value: Int) = edit { copy(dsp = dsp.copy(aecTailMs = value)) }

    fun setAgcTargetDb(value: Float) = edit { copy(dsp = dsp.copy(agcTargetDb = value)) }

    fun setNoiseSuppression(value: Float) = edit { copy(dsp = dsp.copy(noiseSuppression = value)) }

    fun setFormat(format: OutputFormat) = edit { copy(encoding = encoding.copy(format = format)) }

    fun setBitrateKbps(value: Int) = edit { copy(encoding = encoding.copy(bitrateKbps = value)) }

    fun setOpusApplication(application: OpusApplication) =
        edit { copy(encoding = encoding.copy(application = application)) }

    fun setInputSource(source: InputSource) {
        edit { copy(input = source) }
        // A running take moves to the new endpoint right away instead of only
        // picking it up on the next recording.
        recordingController.applyInputRouting(source)
    }

    fun requestShizukuPermission() {
        modeManager.requestShizukuPermission()
    }

    /** Switches the running mode live, without an app restart. */
    fun setPreferredMode(shizuku: Boolean) {
        modeManager.setPreferredMode(if (shizuku) PrivilegeMode.Shizuku else PrivilegeMode.Base)
    }

    fun dismissFallbackNotice() = modeManager.clearFallbackNotice()

    private fun edit(transform: AppSettings.() -> AppSettings) {
        viewModelScope.launch {
            var dspChanged = false
            var updated: AppSettings? = null
            repository.update { current ->
                val next = current.transform()
                dspChanged = next.dsp != current.dsp
                updated = next
                next
            }
            val next = updated ?: return@launch
            // DSP tuning written from Settings must reach a running take too,
            // not only the next one. Other settings leave the graph alone so
            // they do not trigger an AEC rebuild.
            if (dspChanged && recordingController.state.value is RecordingState.Active) {
                NativeEngine.setDspConfig(next.dsp)
                recordingController.setSessionTags(next.dsp.toTags().map { it.token })
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer<SettingsViewModel> {
                SettingsViewModel(
                    repository = container.settingsRepository,
                    modeManager = container.modeManager,
                    recordingController = container.recordingController,
                )
            }
        }
    }
}
