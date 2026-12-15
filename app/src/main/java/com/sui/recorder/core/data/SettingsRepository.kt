package com.sui.recorder.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.sui.recorder.core.model.AccentPreset
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.EncodingSettings
import com.sui.recorder.core.model.InputSource
import com.sui.recorder.core.model.OpusApplication
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.model.ThemeSettings
import com.sui.recorder.core.model.VisualizerStyle
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private const val STORE_NAME = "sui_settings"

/** Single DataStore instance for the whole process. */
val Context.suiSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)

/**
 * Persists [AppSettings] and exposes it as a cold [Flow].
 *
 * Updates go through [update], which reads the current snapshot, applies the
 * caller's transform and writes every key back in one transaction. That keeps a
 * single source of truth instead of a setter per field, and makes it impossible
 * to persist a half-updated configuration.
 */
class SettingsRepository(private val dataStore: DataStore<Preferences>) {

    val settings: Flow<AppSettings> = dataStore.data
        .catch { throwable ->
            // A corrupt or unreadable store must not take the app down; fall back
            // to defaults for this session.
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map(::toSettings)

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { prefs ->
            val updated = transform(toSettings(prefs))
            prefs[Keys.DYNAMIC_COLOR] = updated.theme.dynamicColor
            prefs[Keys.AMOLED] = updated.theme.amoled
            prefs[Keys.ACCENT] = updated.theme.accent.name

            prefs[Keys.VOICE_ISOLATION] = updated.dsp.voiceIsolation
            prefs[Keys.ECHO_CANCELLATION] = updated.dsp.echoCancellation
            prefs[Keys.AUTO_GAIN] = updated.dsp.autoGain
            prefs[Keys.RAW_BYPASS] = updated.dsp.rawBypass
            prefs[Keys.VAD_THRESHOLD] = updated.dsp.vadThreshold
            prefs[Keys.AEC_TAIL] = updated.dsp.aecTailMs
            prefs[Keys.AGC_TARGET] = updated.dsp.agcTargetDb
            prefs[Keys.NOISE_SUPPRESSION] = updated.dsp.noiseSuppression

            prefs[Keys.FORMAT] = updated.encoding.format.name
            prefs[Keys.BITRATE] = updated.encoding.bitrateKbps
            prefs[Keys.OPUS_APPLICATION] = updated.encoding.application.name

            prefs[Keys.VISUALIZER] = updated.visualizer.name
            prefs[Keys.INPUT] = updated.input.name
            prefs[Keys.NAMING_TEMPLATE] = updated.namingTemplate
            prefs[Keys.MODE] = updated.mode.name
        }
    }

    private fun toSettings(prefs: Preferences): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            theme = ThemeSettings(
                dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: defaults.theme.dynamicColor,
                amoled = prefs[Keys.AMOLED] ?: defaults.theme.amoled,
                accent = prefs[Keys.ACCENT].toEnum(defaults.theme.accent),
            ),
            dsp = DspSettings(
                voiceIsolation = prefs[Keys.VOICE_ISOLATION] ?: defaults.dsp.voiceIsolation,
                echoCancellation = prefs[Keys.ECHO_CANCELLATION] ?: defaults.dsp.echoCancellation,
                autoGain = prefs[Keys.AUTO_GAIN] ?: defaults.dsp.autoGain,
                rawBypass = prefs[Keys.RAW_BYPASS] ?: defaults.dsp.rawBypass,
                vadThreshold = prefs[Keys.VAD_THRESHOLD] ?: defaults.dsp.vadThreshold,
                aecTailMs = prefs[Keys.AEC_TAIL] ?: defaults.dsp.aecTailMs,
                agcTargetDb = prefs[Keys.AGC_TARGET] ?: defaults.dsp.agcTargetDb,
                noiseSuppression = prefs[Keys.NOISE_SUPPRESSION] ?: defaults.dsp.noiseSuppression,
            ),
            encoding = EncodingSettings(
                format = prefs[Keys.FORMAT].toEnum(defaults.encoding.format),
                bitrateKbps = prefs[Keys.BITRATE] ?: defaults.encoding.bitrateKbps,
                application = prefs[Keys.OPUS_APPLICATION].toEnum(defaults.encoding.application),
            ),
            visualizer = prefs[Keys.VISUALIZER].toEnum(defaults.visualizer),
            input = prefs[Keys.INPUT].toEnum(defaults.input),
            namingTemplate = prefs[Keys.NAMING_TEMPLATE] ?: defaults.namingTemplate,
            mode = prefs[Keys.MODE].toEnum(defaults.mode),
        )
    }

    private inline fun <reified T : Enum<T>> String?.toEnum(fallback: T): T =
        this?.let { stored -> enumValues<T>().firstOrNull { it.name == stored } } ?: fallback

    private object Keys {
        val DYNAMIC_COLOR = booleanPreferencesKey("theme_dynamic_color")
        val AMOLED = booleanPreferencesKey("theme_amoled")
        val ACCENT = stringPreferencesKey("theme_accent")

        val VOICE_ISOLATION = booleanPreferencesKey("dsp_voice_isolation")
        val ECHO_CANCELLATION = booleanPreferencesKey("dsp_echo_cancellation")
        val AUTO_GAIN = booleanPreferencesKey("dsp_auto_gain")
        val RAW_BYPASS = booleanPreferencesKey("dsp_raw_bypass")
        val VAD_THRESHOLD = floatPreferencesKey("dsp_vad_threshold")
        val AEC_TAIL = intPreferencesKey("dsp_aec_tail_ms")
        val AGC_TARGET = floatPreferencesKey("dsp_agc_target_db")
        val NOISE_SUPPRESSION = floatPreferencesKey("dsp_noise_suppression")

        val FORMAT = stringPreferencesKey("encoding_format")
        val BITRATE = intPreferencesKey("encoding_bitrate_kbps")
        val OPUS_APPLICATION = stringPreferencesKey("encoding_opus_application")

        val VISUALIZER = stringPreferencesKey("ui_visualizer")
        val INPUT = stringPreferencesKey("input_source")
        val NAMING_TEMPLATE = stringPreferencesKey("ui_naming_template")
        val MODE = stringPreferencesKey("privilege_mode")
    }
}
