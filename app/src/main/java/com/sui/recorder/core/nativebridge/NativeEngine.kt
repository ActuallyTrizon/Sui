package com.sui.recorder.core.nativebridge

import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.MediaMetadata
import com.sui.recorder.core.model.OutputFormat

/**
 * Kotlin side of the native audio engine.
 *
 * The C++ library registers these methods from `JNI_OnLoad` (see sui_jni.cpp),
 * so the class name and signatures here are the contract. Loading is guarded:
 * a device where the native library fails to load degrades to "unavailable"
 * rather than crashing on first use, which keeps the UI usable for library and
 * settings work.
 *
 * Control calls are cheap but not free (start/stop open files and streams); the
 * metering getters are single atomic reads and are safe to poll every frame.
 */
object NativeEngine {

    private val loaded: Boolean = runCatching { System.loadLibrary("sui") }.isSuccess

    val isAvailable: Boolean
        get() = loaded

    val buildInfo: String
        get() = if (loaded) runCatching { nativeBuildInfo() }.getOrDefault(UNAVAILABLE) else UNAVAILABLE

    /** Internal DSP clock. Always 48 kHz; exposed for diagnostics only. */
    val sampleRate: Int
        get() = if (loaded) runCatching { nativeSampleRate() }.getOrDefault(FALLBACK_SAMPLE_RATE) else FALLBACK_SAMPLE_RATE

    /** DSP frame size. Always 480 samples (10 ms @ 48 kHz). */
    val frameSize: Int
        get() = if (loaded) runCatching { nativeFrameSize() }.getOrDefault(FALLBACK_FRAME_SIZE) else FALLBACK_FRAME_SIZE

    // --- recording lifecycle -------------------------------------------------

    /**
     * Opens [request]'s file, starts the DSP and writer threads, then starts the
     * Oboe streams. Returns false if already recording, if the file cannot be
     * created, or if the input stream cannot be opened.
     */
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

    /** Finalises the container and releases the streams. Idempotent. */
    fun stopRecording(): Boolean = guarded { nativeStopRecording() }

    fun pauseRecording(): Boolean = guarded { nativePauseRecording() }

    fun resumeRecording(): Boolean = guarded { nativeResumeRecording() }

    val isRecording: Boolean
        get() = if (loaded) runCatching { nativeIsRecording() }.getOrDefault(false) else false

    val isPaused: Boolean
        get() = if (loaded) runCatching { nativeIsPaused() }.getOrDefault(false) else false

    /** Monitoring only does something when the output stream opened. */
    fun setMonitorEnabled(enabled: Boolean): Boolean = guarded { nativeSetMonitorEnabled(enabled) }

    /** Applies live changes; returns the clamped values the engine actually uses. */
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

    // --- metering ------------------------------------------------------------

    /** Smoothed RMS of the processed signal, 0..1. */
    val amplitude: Float
        get() = if (loaded) runCatching { nativeGetAmplitude() }.getOrDefault(0f) else 0f

    /** Instantaneous peak of the last frame, 0..1. */
    val peak: Float
        get() = if (loaded) runCatching { nativeGetPeak() }.getOrDefault(0f) else 0f

    /** RNNoise speech probability of the last frame, 0..1. */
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

    /** Device rate, resampling, xruns, restarts and the last stream error. */
    val audioDiagnostics: String
        get() = if (loaded) {
            runCatching { nativeGetAudioDiagnostics() }.getOrDefault(UNAVAILABLE)
        } else {
            UNAVAILABLE
        }

    /**
     * Round-trips tuning values through the native clamp so the UI shows exactly
     * what the audio thread will use.
     *
     * @return {vadThreshold, aecTailMs, agcTargetDb, noiseSuppression, aecFilterSamples}
     *         or null when the engine is unavailable.
     */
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

    // --- library / offline processing ---------------------------------------

    /**
     * Container metadata, or null when the file is not a Sui container or the
     * engine is unavailable. Reads headers only, so it is cheap enough to run
     * for every file the library lists; the caller still moves it off the main
     * thread because it touches disk.
     */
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

    /**
     * Peak envelope of the decoded file, `buckets` values in [0, 1]. Empty when
     * the file cannot be decoded (a full decode, so call it off the main
     * thread).
     */
    fun analyseRecording(path: String, buckets: Int = DEFAULT_PEAK_BUCKETS): FloatArray {
        if (!loaded) return FloatArray(0)
        return runCatching { nativeAnalyseRecording(path, buckets) }.getOrDefault(FloatArray(0))
    }

    /**
     * Runs the enhancement graph over an existing 48 kHz WAV take and writes a
     * new container.
     *
     * @return null when the engine is unavailable, an empty string on success,
     *         otherwise the reason it failed (already user-facing)
     */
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

    // --- device routing ------------------------------------------------------

    /**
     * Selects the capture endpoint by `AudioDeviceInfo` id; 0 uses the platform
     * default. A running take moves to the new endpoint.
     */
    fun setInputDeviceId(deviceId: Int): Boolean = guarded { nativeSetInputDeviceId(deviceId) }

    /**
     * Waveform envelope of the take that just finished, one value per bucket.
     *
     * The DSP thread builds it while recording, so this is a copy of an array
     * that already exists rather than a decode of the saved file. Empty while a
     * recording is running.
     */
    fun recordingPeaks(): FloatArray {
        if (!loaded) return FloatArray(0)
        return runCatching { nativeGetRecordingPeaks() }.getOrDefault(FloatArray(0))
    }

    // --- native playback -----------------------------------------------------

    /**
     * Points the native player at [path] and opens the output stream.
     *
     * @return null on success, otherwise a user-facing reason it failed
     */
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

    /** A-B loop region; pass -1 for both bounds to clear it. */
    fun playbackSetLoop(startMs: Long, endMs: Long) {
        if (!loaded) return
        runCatching { nativePlaybackSetLoop(startMs, endMs) }
    }

    /** Returns the speed actually applied after clamping. */
    fun playbackSetSpeed(speed: Float): Float =
        if (loaded) runCatching { nativePlaybackSetSpeed(speed) }.getOrDefault(1f) else 1f

    /**
     * {positionMs, durationMs, playing, ended, bufferedMs}, or null when the
     * engine is unavailable.
     */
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

    // Registered by name from JNI_OnLoad; `@JvmStatic` keeps them static so the
    // C++ side receives a jclass exactly like the implementations expect.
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

    // Named parameters here are for the Kotlin caller only; JNI binds by
    // position and signature.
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
