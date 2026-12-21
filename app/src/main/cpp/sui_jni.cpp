#include <jni.h>

#include <algorithm>
#include <mutex>
#include <string>
#include <vector>

#include "engine/oboe_audio_io.h"
#include "engine/oboe_playback_io.h"
#include "sui/dsp_tuning.h"
#include "sui/media_io.h"
#include "sui/playback_engine.h"
#include "sui/recording_pipeline.h"

namespace {

// Methods are registered by name from JNI_OnLoad.
struct Runtime {
    sui::RecordingPipeline pipeline;
    sui::OboeAudioIO io{pipeline};
    sui::RecordingConfig config;

    sui::PlaybackEngine player;
    sui::OboePlaybackIO playbackIo{player};
};

Runtime& runtime() {
    static Runtime instance;
    return instance;
}

std::mutex g_controlMutex;

jstring toJavaString(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

std::string fromJavaString(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* utf = env->GetStringUTFChars(value, nullptr);
    if (utf == nullptr) return {};
    std::string copy(utf);
    env->ReleaseStringUTFChars(value, utf);
    return copy;
}

sui::DspTuning tuningFromJava(jfloat vad, jint tailMs, jfloat agcDb, jfloat ns,
                              jboolean voiceIsolation, jboolean aec, jboolean agc,
                              jboolean bypass) {
    sui::DspTuning tuning;
    tuning.vadThreshold = vad;
    tuning.aecTailMs = tailMs;
    tuning.agcTargetDb = agcDb;
    tuning.noiseSuppression = ns;
    tuning.voiceIsolation = voiceIsolation == JNI_TRUE;
    tuning.echoCancellation = aec == JNI_TRUE;
    tuning.autoGain = agc == JNI_TRUE;
    tuning.rawBypass = bypass == JNI_TRUE;
    return tuning;
}

jfloatArray tuningToJava(JNIEnv* env, const sui::DspTuning& clean) {
    const jfloat values[5] = {
        clean.vadThreshold,
        static_cast<jfloat>(clean.aecTailMs),
        clean.agcTargetDb,
        clean.noiseSuppression,
        static_cast<jfloat>(sui::aecFilterLengthSamples(clean)),
    };
    jfloatArray result = env->NewFloatArray(5);
    if (result != nullptr) {
        env->SetFloatArrayRegion(result, 0, 5, values);
    }
    return result;
}

/// Maps the Kotlin InputPreset ordinal to Oboe values.

oboe::InputPreset toOboePreset(jint ordinal) {
    switch (ordinal) {
        case 1: return oboe::InputPreset::VoiceCommunication;
        case 2: return oboe::InputPreset::Unprocessed;
        case 3: return oboe::InputPreset::VoicePerformance;
        case 4: return oboe::InputPreset::Camcorder;
        case 5: return oboe::InputPreset::Generic;
        case 0:
        default: return oboe::InputPreset::VoiceRecognition;
    }
}

jstring nativeBuildInfo(JNIEnv* env, jclass /*clazz*/) {
    const std::string info =
        std::string("Sui DSP ") + (sui::linksThirdPartyDsp() ? "ready" : "unlinked") + " | " +
        std::to_string(sui::kSampleRate) + " Hz / " + std::to_string(sui::kFrameSize) + " frame";
    return toJavaString(env, info);
}

jint nativeSampleRate(JNIEnv* /*env*/, jclass /*clazz*/) { return sui::kSampleRate; }

jint nativeFrameSize(JNIEnv* /*env*/, jclass /*clazz*/) { return sui::kFrameSize; }

/// Returns {vadThreshold, aecTailMs, agcTargetDb, noiseSuppression, aecFilterSamples}.
jfloatArray nativeSanitizeTuning(JNIEnv* env, jclass /*clazz*/, jfloat vad, jint tailMs,
                                 jfloat agcDb, jfloat ns) {
    const sui::DspTuning clean = sui::sanitize(tuningFromJava(
        vad, tailMs, agcDb, ns, JNI_TRUE, JNI_FALSE, JNI_FALSE, JNI_FALSE));
    return tuningToJava(env, clean);
}

/**
 * @param format 0 = Ogg/Opus, 1 = WAV 16-bit, 2 = WAV 24-bit
 * @param preset mirrors the Kotlin CapturePreset enum
 */
jboolean nativeStartRecording(JNIEnv* env, jclass /*clazz*/, jstring path, jint format,
                              jint bitrateKbps, jboolean voip, jint preset, jboolean monitor,
                              jboolean voiceIsolation, jboolean echoCancellation,
                              jboolean autoGain, jboolean rawBypass, jfloat vadThreshold,
                              jint aecTailMs, jfloat agcTargetDb, jfloat noiseSuppression) {
    std::lock_guard<std::mutex> lock(g_controlMutex);

    if (path == nullptr) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) return JNI_FALSE;
    std::string target(utf);
    env->ReleaseStringUTFChars(path, utf);

    Runtime& rt = runtime();
    if (rt.pipeline.isActive()) return JNI_FALSE;
    if (format < 0 || format > 2) return JNI_FALSE;

    rt.config.format = static_cast<sui::OutputFormat>(format);
    rt.config.bitrateBps = std::clamp<int>(bitrateKbps, 6, 510) * 1000;
    rt.config.voipApplication = voip == JNI_TRUE;

    const sui::DspTuning tuning = tuningFromJava(vadThreshold, aecTailMs, agcTargetDb,
                                                 noiseSuppression, voiceIsolation,
                                                 echoCancellation, autoGain, rawBypass);

    if (!rt.pipeline.start(target, rt.config, tuning)) {
        return JNI_FALSE;
    }

    if (!rt.io.start(toOboePreset(preset), monitor == JNI_TRUE)) {
        rt.pipeline.stop();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

jboolean nativeStopRecording(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();
    rt.io.stop();
    return rt.pipeline.stop() ? JNI_TRUE : JNI_FALSE;
}

jboolean nativePauseRecording(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();
    if (!rt.pipeline.isActive()) return JNI_FALSE;
    rt.pipeline.pause();
    return JNI_TRUE;
}

jboolean nativeResumeRecording(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();
    if (!rt.pipeline.isActive()) return JNI_FALSE;
    rt.pipeline.resume();
    return JNI_TRUE;
}

jboolean nativeIsRecording(JNIEnv* /*env*/, jclass /*clazz*/) {
    return runtime().pipeline.isActive() ? JNI_TRUE : JNI_FALSE;
}

jboolean nativeIsPaused(JNIEnv* /*env*/, jclass /*clazz*/) {
    return runtime().pipeline.isPaused() ? JNI_TRUE : JNI_FALSE;
}

jboolean nativeSetMonitorEnabled(JNIEnv* /*env*/, jclass /*clazz*/, jboolean enabled) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    runtime().pipeline.setMonitorEnabled(enabled == JNI_TRUE);
    return JNI_TRUE;
}

jfloatArray nativeSetDspConfig(JNIEnv* env, jclass /*clazz*/, jboolean voiceIsolation,
                               jboolean echoCancellation, jboolean autoGain,
                               jboolean rawBypass, jfloat vadThreshold, jint aecTailMs,
                               jfloat agcTargetDb, jfloat noiseSuppression) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    const sui::DspTuning tuning = sui::sanitize(tuningFromJava(
        vadThreshold, aecTailMs, agcTargetDb, noiseSuppression, voiceIsolation,
        echoCancellation, autoGain, rawBypass));
    runtime().pipeline.setTuning(tuning);
    return tuningToJava(env, tuning);
}

jboolean nativeSetInputDeviceId(JNIEnv* /*env*/, jclass /*clazz*/, jint deviceId) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    return runtime().io.setInputDeviceId(deviceId) ? JNI_TRUE : JNI_FALSE;
}

jfloatArray nativeGetRecordingPeaks(JNIEnv* env, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    const std::vector<float> peaks = runtime().pipeline.peaks();
    const jint count = static_cast<jint>(peaks.size());
    jfloatArray result = env->NewFloatArray(count);
    if (result != nullptr && count > 0) {
        env->SetFloatArrayRegion(result, 0, count, peaks.data());
    }
    return result;
}

/// Returns an empty string on success, otherwise the error text.
jstring nativePlaybackOpen(JNIEnv* env, jclass /*clazz*/, jstring path) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();

    rt.playbackIo.stop();
    rt.player.close();

    const std::string target = fromJavaString(env, path);
    if (target.empty()) return toJavaString(env, "missing path");

    std::string error;
    if (!rt.player.open(target, &error)) {
        return toJavaString(env, error.empty() ? std::string("cannot open recording") : error);
    }
    if (!rt.playbackIo.start()) {
        const std::string ioError = rt.playbackIo.lastError();
        rt.player.close();
        return toJavaString(env, ioError.empty() ? std::string("cannot open audio output")
                                                 : ioError);
    }
    return toJavaString(env, std::string());
}

jboolean nativePlaybackClose(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();
    rt.playbackIo.stop();
    rt.player.close();
    return JNI_TRUE;
}

jboolean nativePlaybackSetPlaying(JNIEnv* /*env*/, jclass /*clazz*/, jboolean playing) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();
    if (!rt.player.isOpen()) return JNI_FALSE;
    if (playing == JNI_TRUE) {
        rt.player.play();
    } else {
        rt.player.pause();
    }
    return JNI_TRUE;
}

jboolean nativePlaybackSeekTo(JNIEnv* /*env*/, jclass /*clazz*/, jlong positionMs) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    return runtime().player.seekTo(positionMs) ? JNI_TRUE : JNI_FALSE;
}

void nativePlaybackSetLoop(JNIEnv* /*env*/, jclass /*clazz*/, jlong startMs, jlong endMs) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    runtime().player.setLoop(startMs, endMs);
}

jfloat nativePlaybackSetSpeed(JNIEnv* /*env*/, jclass /*clazz*/, jfloat speed) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    return runtime().player.setSpeed(speed);
}

/// {positionMs, durationMs, playing, ended, bufferedMs}
jlongArray nativePlaybackState(JNIEnv* env, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    const sui::PlaybackEngine& player = runtime().player;
    const jlong values[5] = {
        static_cast<jlong>(player.positionMs()),
        static_cast<jlong>(player.durationMs()),
        player.isPlaying() ? 1 : 0,
        player.isEnded() ? 1 : 0,
        static_cast<jlong>(player.bufferedMs()),
    };
    jlongArray result = env->NewLongArray(5);
    if (result != nullptr) {
        env->SetLongArrayRegion(result, 0, 5, values);
    }
    return result;
}

jfloat nativePlaybackAmplitude(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    return runtime().player.amplitude();
}

jstring nativePlaybackError(JNIEnv* env, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    return toJavaString(env, runtime().player.lastError());
}

jfloat nativeGetAmplitude(JNIEnv* /*env*/, jclass /*clazz*/) {
    return runtime().pipeline.amplitude();
}

jfloat nativeGetPeak(JNIEnv* /*env*/, jclass /*clazz*/) { return runtime().pipeline.peak(); }

jfloat nativeGetSpeechProbability(JNIEnv* /*env*/, jclass /*clazz*/) {
    return runtime().pipeline.speechProbability();
}

/// {framesProcessed, packetsEncoded, bytesWritten, captureSamplesDropped, packetsDropped, framesWritten}
jlongArray nativeGetStats(JNIEnv* env, jclass /*clazz*/) {
    const sui::PipelineStats stats = runtime().pipeline.stats();
    const jlong values[6] = {
        static_cast<jlong>(stats.framesProcessed),
        static_cast<jlong>(stats.packetsEncoded),
        static_cast<jlong>(stats.bytesWritten),
        static_cast<jlong>(stats.captureSamplesDropped),
        static_cast<jlong>(stats.packetsDropped),
        static_cast<jlong>(runtime().pipeline.framesWritten()),
    };
    jlongArray result = env->NewLongArray(6);
    if (result != nullptr) {
        env->SetLongArrayRegion(result, 0, 6, values);
    }
    return result;
}

jstring nativeGetAudioDiagnostics(JNIEnv* env, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_controlMutex);
    Runtime& rt = runtime();
    std::string info = std::to_string(sui::kSampleRate) + " Hz DSP";
    if (rt.io.isRunning()) {
        info += " | device " + std::to_string(rt.io.deviceSampleRate()) + " Hz";
        info += rt.pipeline.monitorEnabled() ? " | monitor on" : " | monitor off";
        info += " | xruns " + std::to_string(rt.io.xrunCount());
        info += " | restarts " + std::to_string(rt.io.restartCount());
    } else {
        info += " | idle";
    }
    const std::string error = rt.io.lastError();
    if (!error.empty()) info += " | last error: " + error;
    return toJavaString(env, info);
}

// Library: probe, waveform analysis and offline re-render.

jlongArray nativeProbeRecording(JNIEnv* env, jclass /*clazz*/, jstring path) {
    jlong values[6] = {0, 0, 0, 0, 0, 0};
    const std::string target = fromJavaString(env, path);
    if (!target.empty()) {
        const sui::MediaInfo info = sui::probe(target);
        if (info.valid) {
            values[0] = 1;
            values[1] = static_cast<jlong>(info.durationMs);
            values[2] = static_cast<jlong>(info.sampleRate);
            values[3] = static_cast<jlong>(info.channels);
            values[4] = static_cast<jlong>(info.bitrateKbps);
            values[5] = static_cast<jlong>(info.format);
        }
    }

    jlongArray result = env->NewLongArray(6);
    if (result != nullptr) {
        env->SetLongArrayRegion(result, 0, 6, values);
    }
    return result;
}

jfloatArray nativeAnalyseRecording(JNIEnv* env, jclass /*clazz*/, jstring path, jint buckets) {
    std::vector<float> peaks;
    const std::string target = fromJavaString(env, path);
    if (!target.empty()) {
        sui::analyse(target, buckets, peaks, nullptr);
    }

    const jint count = static_cast<jint>(peaks.size());
    jfloatArray result = env->NewFloatArray(count);
    if (result != nullptr && count > 0) {
        env->SetFloatArrayRegion(result, 0, count, peaks.data());
    }
    return result;
}

/// Returns an empty string on success, otherwise the error text.
jstring nativeRenderRecording(JNIEnv* env, jclass /*clazz*/, jstring input, jstring output,
                              jint format, jint bitrateKbps, jboolean voip,
                              jboolean voiceIsolation, jboolean echoCancellation,
                              jboolean autoGain, jboolean rawBypass, jfloat vadThreshold,
                              jint aecTailMs, jfloat agcTargetDb, jfloat noiseSuppression) {
    const std::string source = fromJavaString(env, input);
    const std::string destination = fromJavaString(env, output);
    if (source.empty() || destination.empty()) return toJavaString(env, "missing path");
    if (format < 0 || format > 2) return toJavaString(env, "unknown output format");

    const sui::DspTuning tuning = sui::sanitize(tuningFromJava(
        vadThreshold, aecTailMs, agcTargetDb, noiseSuppression, voiceIsolation,
        echoCancellation, autoGain, rawBypass));

    std::string error;
    const bool rendered = sui::render(source, destination, static_cast<sui::OutputFormat>(format),
                                      std::clamp<int>(bitrateKbps, 6, 510) * 1000,
                                      voip == JNI_TRUE, tuning, &error);
    return toJavaString(env, rendered ? std::string() : error);
}

const JNINativeMethod kMethods[] = {
    {"nativeBuildInfo", "()Ljava/lang/String;", reinterpret_cast<void*>(nativeBuildInfo)},
    {"nativeSampleRate", "()I", reinterpret_cast<void*>(nativeSampleRate)},
    {"nativeFrameSize", "()I", reinterpret_cast<void*>(nativeFrameSize)},
    {"nativeSanitizeTuning", "(FIFF)[F", reinterpret_cast<void*>(nativeSanitizeTuning)},
    {"nativeStartRecording",
     "(Ljava/lang/String;IIZIZZZZZFIFF)Z",
     reinterpret_cast<void*>(nativeStartRecording)},
    {"nativeStopRecording", "()Z", reinterpret_cast<void*>(nativeStopRecording)},
    {"nativePauseRecording", "()Z", reinterpret_cast<void*>(nativePauseRecording)},
    {"nativeResumeRecording", "()Z", reinterpret_cast<void*>(nativeResumeRecording)},
    {"nativeIsRecording", "()Z", reinterpret_cast<void*>(nativeIsRecording)},
    {"nativeIsPaused", "()Z", reinterpret_cast<void*>(nativeIsPaused)},
    {"nativeSetMonitorEnabled", "(Z)Z", reinterpret_cast<void*>(nativeSetMonitorEnabled)},
    {"nativeSetDspConfig", "(ZZZZFIFF)[F", reinterpret_cast<void*>(nativeSetDspConfig)},
    {"nativeSetInputDeviceId", "(I)Z", reinterpret_cast<void*>(nativeSetInputDeviceId)},
    {"nativeGetRecordingPeaks", "()[F", reinterpret_cast<void*>(nativeGetRecordingPeaks)},
    {"nativePlaybackOpen", "(Ljava/lang/String;)Ljava/lang/String;",
     reinterpret_cast<void*>(nativePlaybackOpen)},
    {"nativePlaybackClose", "()Z", reinterpret_cast<void*>(nativePlaybackClose)},
    {"nativePlaybackSetPlaying", "(Z)Z", reinterpret_cast<void*>(nativePlaybackSetPlaying)},
    {"nativePlaybackSeekTo", "(J)Z", reinterpret_cast<void*>(nativePlaybackSeekTo)},
    {"nativePlaybackSetLoop", "(JJ)V", reinterpret_cast<void*>(nativePlaybackSetLoop)},
    {"nativePlaybackSetSpeed", "(F)F", reinterpret_cast<void*>(nativePlaybackSetSpeed)},
    {"nativePlaybackState", "()[J", reinterpret_cast<void*>(nativePlaybackState)},
    {"nativePlaybackAmplitude", "()F", reinterpret_cast<void*>(nativePlaybackAmplitude)},
    {"nativePlaybackError", "()Ljava/lang/String;",
     reinterpret_cast<void*>(nativePlaybackError)},
    {"nativeGetAmplitude", "()F", reinterpret_cast<void*>(nativeGetAmplitude)},
    {"nativeGetPeak", "()F", reinterpret_cast<void*>(nativeGetPeak)},
    {"nativeGetSpeechProbability", "()F",
     reinterpret_cast<void*>(nativeGetSpeechProbability)},
    {"nativeGetStats", "()[J", reinterpret_cast<void*>(nativeGetStats)},
    {"nativeGetAudioDiagnostics", "()Ljava/lang/String;",
     reinterpret_cast<void*>(nativeGetAudioDiagnostics)},
    {"nativeProbeRecording", "(Ljava/lang/String;)[J",
     reinterpret_cast<void*>(nativeProbeRecording)},
    {"nativeAnalyseRecording", "(Ljava/lang/String;I)[F",
     reinterpret_cast<void*>(nativeAnalyseRecording)},
    {"nativeRenderRecording", "(Ljava/lang/String;Ljava/lang/String;IIZZZZZFIFF)Ljava/lang/String;",
     reinterpret_cast<void*>(nativeRenderRecording)},
};

} // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    jclass clazz = env->FindClass("com/trizon/sui/core/nativebridge/NativeEngine");
    if (clazz == nullptr) {
        return JNI_ERR;
    }

    const jint count = static_cast<jint>(sizeof(kMethods) / sizeof(kMethods[0]));
    if (env->RegisterNatives(clazz, kMethods, count) != JNI_OK) {
        return JNI_ERR;
    }

    env->DeleteLocalRef(clazz);
    return JNI_VERSION_1_6;
}
