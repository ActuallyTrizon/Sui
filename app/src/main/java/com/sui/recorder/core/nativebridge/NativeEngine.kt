package com.sui.recorder.core.nativebridge

/**
 * Kotlin side of the native audio engine.
 *
 * The C++ library registers these methods from `JNI_OnLoad` (see sui_jni.cpp),
 * so the class name and signatures here are the contract. Loading is guarded:
 * a device where the native library fails to load degrades to "unavailable"
 * rather than crashing on first use, which keeps the UI usable for library and
 * settings work.
 */
object NativeEngine {

    private const val UNAVAILABLE = "unavailable"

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

    private const val FALLBACK_SAMPLE_RATE = 48_000
    private const val FALLBACK_FRAME_SIZE = 480
}
