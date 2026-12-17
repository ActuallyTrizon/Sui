package com.sui.recorder.core.nativebridge

import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.MediaMetadata
import com.sui.recorder.core.model.OutputFormat

/**
 * Kotlin bridge to the native engine. Methods are registered from JNI_OnLoad,
 * so these signatures are the contract. Calls fail softly when loading fails.
 */
object NativeEngine {

    private val loaded: Boolean = runCatching { System.loadLibrary("sui") }.isSuccess

    val isAvailable: Boolean
        get() = loaded

    val buildInfo: String
        get() = if (loaded) runCatching { nativeBuildInfo() }.getOrDefault(UNAVAILABLE) else UNAVAILABLE

    val sampleRate: Int
        get() = if (loaded) runCatching { nativeSampleRate() }.getOrDefault(FALLBACK_SAMPLE_RATE) else FALLBACK_SAMPLE_RATE

    val frameSize: Int
        get() = if (loaded) runCatching { nativeFrameSize() }.getOrDefault(FALLBACK_FRAME_SIZE) else FALLBACK_FRAME_SIZE


    fun startRecording(request: RecordingRequest, dsp: DspSettings): Boolean = guarded {
        nativeStartRecording(
            path = request.path,
            format = request.format.ordinal,
            bitrateKbps = request.bitrateKbps,
            voip = request.voipOpus,
            preset = request.preset.ordinal,
            monitor = request.monitor,
            voiceIsolation = dsp.voiceIsolation,
            echoCancellation = dsp.echoCancellation,
            autoGain = dsp.autoGain,
            rawBypass = dsp.rawBypass,
            vadThreshold = dsp.vadThreshold,
            aecTailMs = dsp.aecTailMs,
            agcTargetDb = dsp.agcTargetDb,
            noiseSuppression = dsp.noiseSuppression,
        )
    }

    fun stopRecording(): Boolean = guarded { nativeStopRecording() }

    fun pauseRecording(): Boolean = guarded { nativePauseRecording() }

    fun resumeRecording(): Boolean = guarded { nativeResumeRecording() }

    val isRecording: Boolean
        get() = if (loaded) runCatching { nativeIsRecording() }.getOrDefault(false) else false

    val isPaused: Boolean
        get() = if (loaded) runCatching { nativeIsPaused() }.getOrDefault(false) else false

    fun setMonitorEnabled(enabled: Boolean): Boolean = guarded { nativeSetMonitorEnabled(enabled) }

    /// Returns the clamped values the engine uses.
    fun setDspConfig(dsp: DspSettings): DspSettings? = if (loaded) {
        runCatching {
            val values = nativeSetDspConfig(
                voiceIsolation = dsp.voiceIsolation,
                echoCancellation = dsp.echoCancellation,
                autoGain = dsp.autoGain,
                rawBypass = dsp.rawBypass,
                vadThreshold = dsp.vadThreshold,
                aecTailMs = dsp.aecTailMs,
                agcTargetDb = dsp.agcTargetDb,
                noiseSuppression = dsp.noiseSuppression,
            )
            dsp.copy(
                vadThreshold = values[0],
                aecTailMs = values[1].toInt(),
                agcTargetDb = values[2],
                noiseSuppression = values[3],
            )
        }.getOrNull()
    } else {
        null
    }


    val amplitude: Float
        get() = if (loaded) runCatching { nativeGetAmplitude() }.getOrDefault(0f) else 0f

    val peak: Float
        get() = if (loaded) runCatching { nativeGetPeak() }.getOrDefault(0f) else 0f

    val speechProbability: Float
        get() = if (loaded) runCatching { nativeGetSpeechProbability() }.getOrDefault(0f) else 0f

    fun stats(): RecordingStats? = if (loaded) {
        runCatching {
            val v = nativeGetStats()
            RecordingStats(
                framesProcessed = v[0],
                packetsEncoded = v[1],
                bytesWritten = v[2],
                captureSamplesDropped = v[3],
                packetsDropped = v[4],
                framesWritten = v[5],
            )
        }.getOrNull()
    } else {
        null
    }

    val audioDiagnostics: String
        get() = if (loaded) {
            runCatching { nativeGetAudioDiagnostics() }.getOrDefault(UNAVAILABLE)
        } else {
            UNAVAILABLE
        }

    /// Returns {vadThreshold, aecTailMs, agcTargetDb, noiseSuppression, aecFilterSamples}.
    fun sanitizeTuning(
        vadThreshold: Float,
        aecTailMs: Int,
        agcTargetDb: Float,
        noiseSuppression: Float,
    ): FloatArray? = if (loaded) {
        runCatching { nativeSanitizeTuning(vadThreshold, aecTailMs, agcTargetDb, noiseSuppression) }
            .getOrNull()
    } else {
        null
    }

    /** Reads container metadata; returns null for unknown files. */
    fun probeRecording(path: String): MediaMetadata? {
        if (!loaded) return null
        return runCatching {
            val values = nativeProbeRecording(path)
            val format = if (values.size == 6) OutputFormat.entries.getOrNull(values[5].toInt()) else null
            if (values.size < 6 || values[0] == 0L || format == null) {
                null
            } else {
                MediaMetadata(
                    durationMs = values[1],
                    sampleRate = values[2].toInt(),
                    channels = values[3].toInt(),
                    bitrateKbps = values[4].toInt(),
                    format = format,
                )
            }
        }.getOrNull()
    }

    /** Full decode into a peak envelope; call off the main thread. */
    fun analyseRecording(path: String, buckets: Int = DEFAULT_PEAK_BUCKETS): FloatArray {
        if (!loaded) return FloatArray(0)
        return runCatching { nativeAnalyseRecording(path, buckets) }.getOrDefault(FloatArray(0))
    }

    /// Returns null if unavailable, an empty string on success, or the error.
    fun renderRecording(
        input: String,
        output: String,
        format: OutputFormat,
        bitrateKbps: Int,
        voip: Boolean,
        dsp: DspSettings,
    ): String? {
        if (!loaded) return null
        return runCatching {
            nativeRenderRecording(
                input = input,
                output = output,
                format = format.ordinal,
                bitrateKbps = bitrateKbps,
                voip = voip,
                voiceIsolation = dsp.voiceIsolation,
                echoCancellation = dsp.echoCancellation,
                autoGain = dsp.autoGain,
                rawBypass = dsp.rawBypass,
                vadThreshold = dsp.vadThreshold,
                aecTailMs = dsp.aecTailMs,
                agcTargetDb = dsp.agcTargetDb,
                noiseSuppression = dsp.noiseSuppression,
            )
        }.getOrNull()
    }

    /// Selects an input device; 0 uses the platform default.
    fun setInputDeviceId(deviceId: Int): Boolean = guarded { nativeSetInputDeviceId(deviceId) }

    /// Live waveform envelope; empty while recording.
    fun recordingPeaks(): FloatArray {
        if (!loaded) return FloatArray(0)
        return runCatching { nativeGetRecordingPeaks() }.getOrDefault(FloatArray(0))
    }

    /// Returns null on success, otherwise the error text.
    fun playbackOpen(path: String): String? {
        if (!loaded) return UNAVAILABLE
        return runCatching { nativePlaybackOpen(path) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    fun playbackClose(): Boolean = guarded { nativePlaybackClose() }

    fun playbackSetPlaying(playing: Boolean): Boolean =
        guarded { nativePlaybackSetPlaying(playing) }

    fun playbackSeekTo(positionMs: Long): Boolean = guarded { nativePlaybackSeekTo(positionMs) }

    fun playbackSetLoop(startMs: Long, endMs: Long) {
        if (!loaded) return
        runCatching { nativePlaybackSetLoop(startMs, endMs) }
    }

    fun playbackSetSpeed(speed: Float): Float =
        if (loaded) runCatching { nativePlaybackSetSpeed(speed) }.getOrDefault(1f) else 1f

    /// {positionMs, durationMs, playing, ended, bufferedMs}
    fun playbackState(): LongArray? = if (loaded) {
        runCatching { nativePlaybackState() }.getOrNull()
    } else {
        null
    }

    fun playbackAmplitude(): Float =
        if (loaded) runCatching { nativePlaybackAmplitude() }.getOrDefault(0f) else 0f

    fun playbackError(): String = if (loaded) {
        runCatching { nativePlaybackError() }.getOrDefault("")
    } else {
        ""
    }

    private fun guarded(block: () -> Boolean): Boolean =
        if (loaded) runCatching(block).getOrDefault(false) else false

    @JvmStatic
    external fun nativeBuildInfo(): String

    @JvmStatic
    external fun nativeSampleRate(): Int

    @JvmStatic
    external fun nativeFrameSize(): Int

    @JvmStatic
    external fun nativeSanitizeTuning(
        vadThreshold: Float,
        aecTailMs: Int,
        agcTargetDb: Float,
        noiseSuppression: Float,
    ): FloatArray

    @JvmStatic
    external fun nativeStartRecording(
        path: String,
        format: Int,
        bitrateKbps: Int,
        voip: Boolean,
        preset: Int,
        monitor: Boolean,
        voiceIsolation: Boolean,
        echoCancellation: Boolean,
        autoGain: Boolean,
        rawBypass: Boolean,
        vadThreshold: Float,
        aecTailMs: Int,
        agcTargetDb: Float,
        noiseSuppression: Float,
    ): Boolean

    @JvmStatic
    external fun nativeStopRecording(): Boolean

    @JvmStatic
    external fun nativePauseRecording(): Boolean

    @JvmStatic
    external fun nativeResumeRecording(): Boolean

    @JvmStatic
    external fun nativeIsRecording(): Boolean

    @JvmStatic
    external fun nativeIsPaused(): Boolean

    @JvmStatic
    external fun nativeSetMonitorEnabled(enabled: Boolean): Boolean

    @JvmStatic
    external fun nativeSetDspConfig(
        voiceIsolation: Boolean,
        echoCancellation: Boolean,
        autoGain: Boolean,
        rawBypass: Boolean,
        vadThreshold: Float,
        aecTailMs: Int,
        agcTargetDb: Float,
        noiseSuppression: Float,
    ): FloatArray

    @JvmStatic
    external fun nativeSetInputDeviceId(deviceId: Int): Boolean

    @JvmStatic
    external fun nativeGetRecordingPeaks(): FloatArray

    @JvmStatic
    external fun nativePlaybackOpen(path: String): String

    @JvmStatic
    external fun nativePlaybackClose(): Boolean

    @JvmStatic
    external fun nativePlaybackSetPlaying(playing: Boolean): Boolean

    @JvmStatic
    external fun nativePlaybackSeekTo(positionMs: Long): Boolean

    @JvmStatic
    external fun nativePlaybackSetLoop(startMs: Long, endMs: Long)

    @JvmStatic
    external fun nativePlaybackSetSpeed(speed: Float): Float

    @JvmStatic
    external fun nativePlaybackState(): LongArray

    @JvmStatic
    external fun nativePlaybackAmplitude(): Float

    @JvmStatic
    external fun nativePlaybackError(): String

    @JvmStatic
    external fun nativeGetAmplitude(): Float

    @JvmStatic
    external fun nativeGetPeak(): Float

    @JvmStatic
    external fun nativeGetSpeechProbability(): Float

    @JvmStatic
    external fun nativeGetStats(): LongArray

    @JvmStatic
    external fun nativeGetAudioDiagnostics(): String

    /** {valid, durationMs, sampleRate, channels, bitrateKbps, formatOrdinal} */
    @JvmStatic
    external fun nativeProbeRecording(path: String): LongArray

    @JvmStatic
    external fun nativeAnalyseRecording(path: String, buckets: Int): FloatArray

    @JvmStatic
    external fun nativeRenderRecording(
        input: String,
        output: String,
        format: Int,
        bitrateKbps: Int,
        voip: Boolean,
        voiceIsolation: Boolean,
        echoCancellation: Boolean,
        autoGain: Boolean,
        rawBypass: Boolean,
        vadThreshold: Float,
        aecTailMs: Int,
        agcTargetDb: Float,
        noiseSuppression: Float,
    ): String

    private const val UNAVAILABLE = "unavailable"
    private const val DEFAULT_PEAK_BUCKETS = 96
    private const val FALLBACK_SAMPLE_RATE = 48_000
    private const val FALLBACK_FRAME_SIZE = 480
}
