package com.trizon.sui.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.trizon.sui.core.data.SettingsRepository
import com.trizon.sui.core.model.AccentPreset
import com.trizon.sui.core.model.AppSettings
import com.trizon.sui.core.model.InputSource
import com.trizon.sui.core.model.OpusApplication
import com.trizon.sui.core.model.OutputFormat
import com.trizon.sui.core.library.toTags
import com.trizon.sui.core.model.VisualizerStyle
import com.trizon.sui.core.nativebridge.NativeEngine
import com.trizon.sui.core.session.RecordingController
import com.trizon.sui.core.session.RecordingState
import com.trizon.sui.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(
    private val repository: SettingsRepository,
    private val recordingController: RecordingController,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AppSettings())

    fun setDynamicColor(enabled: Boolean) = edit { copy(theme = theme.copy(dynamicColor = enabled)) }

    fun setAmoled(enabled: Boolean) = edit { copy(theme = theme.copy(amoled = enabled)) }

    fun setAccent(accent: AccentPreset) = edit { copy(theme = theme.copy(accent = accent)) }

    fun setVisualizer(style: VisualizerStyle) = edit { copy(visualizer = style) }

    fun setNamingTemplate(template: String) = edit { copy(namingTemplate = template) }

    fun setVadThreshold(value: Float) = edit { copy(dsp = dsp.copy(vadThreshold = value)) }

    fun setAgcTargetDb(value: Float) = edit { copy(dsp = dsp.copy(agcTargetDb = value)) }

    fun setNoiseSuppression(value: Float) = edit { copy(dsp = dsp.copy(noiseSuppression = value)) }

    fun setFormat(format: OutputFormat) = edit { copy(encoding = encoding.copy(format = format)) }

    fun setBitrateKbps(value: Int) = edit { copy(encoding = encoding.copy(bitrateKbps = value)) }

    fun setOpusApplication(application: OpusApplication) =
        edit { copy(encoding = encoding.copy(application = application)) }

    fun setInputSource(source: InputSource) {
        edit { copy(input = source) }
        recordingController.applyInputRouting(source)
    }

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
            // Apply DSP changes to a running take.
            if (dspChanged && recordingController.state.value is RecordingState.Active) {
                withContext(Dispatchers.IO) { NativeEngine.setDspConfig(next.dsp) }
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
                    recordingController = container.recordingController,
                )
            }
        }
    }
}
