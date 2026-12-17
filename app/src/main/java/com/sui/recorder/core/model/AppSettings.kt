package com.sui.recorder.core.model

import com.sui.recorder.core.mode.PrivilegeMode

/** DSP settings; the native side clamps them again before use. */
data class DspSettings(
    val voiceIsolation: Boolean = true,
    val echoCancellation: Boolean = false,
    val autoGain: Boolean = false,
    val rawBypass: Boolean = false,
    val vadThreshold: Float = 0.5f,
    val aecTailMs: Int = 120,
    val agcTargetDb: Float = -3f,
    val noiseSuppression: Float = 0.85f,
) {
    companion object {
        const val AEC_TAIL_MIN = 20
        const val AEC_TAIL_MAX = 500
        const val AGC_TARGET_MIN = -40f
        const val AGC_TARGET_MAX = 0f
    }
}

enum class OutputFormat {
    Opus,
    Wav16,
    Wav24,
}

enum class OpusApplication {
    Voip,
    Audio,
}

data class EncodingSettings(
    val format: OutputFormat = OutputFormat.Opus,
    val bitrateKbps: Int = 32,
    val application: OpusApplication = OpusApplication.Voip,
) {
    companion object {
        const val BITRATE_MIN = 16
        const val BITRATE_MAX = 128
        const val BITRATE_STEP = 8
    }
}

/** Capture source. [SystemAudio] is not implemented yet. */
enum class InputSource {
    MicBottom,
    MicTop,
    Bluetooth,
    WiredHeadset,
    SystemAudio,
}

/** Everything the user can configure, persisted as one snapshot in DataStore. */
data class AppSettings(
    val theme: ThemeSettings = ThemeSettings(),
    val dsp: DspSettings = DspSettings(),
    val encoding: EncodingSettings = EncodingSettings(),
    val visualizer: VisualizerStyle = VisualizerStyle.Bars,
    val input: InputSource = InputSource.MicBottom,
    val namingTemplate: String = DEFAULT_NAMING_TEMPLATE,
    /// Requested privilege level; reports Base while Shizuku is unavailable.
    val mode: PrivilegeMode = PrivilegeMode.Shizuku,
) {
    companion object {
        const val DEFAULT_NAMING_TEMPLATE = "Sui_{YYYY-MM-DD}_{HH-mm-ss}"
    }
}
