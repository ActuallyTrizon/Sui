#include <jni.h>

#include <string>

#include "sui/dsp_tuning.h"

namespace {

// ---------------------------------------------------------------------------
// Phase 1 JNI surface.
//
// The methods are registered from JNI_OnLoad instead of relying on mangled
// names, which keeps the Kotlin/C++ contract in one place and survives package
// refactors without the usual UnsatisfiedLinkError archaeology.
// ---------------------------------------------------------------------------

jstring nativeBuildInfo(JNIEnv* env, jclass /*clazz*/) {
    const std::string info =
        std::string("Sui DSP ") + (sui::linksThirdPartyDsp() ? "ready" : "unlinked") +
        " | " + std::to_string(sui::kSampleRate) + " Hz / " +
        std::to_string(sui::kFrameSize) + " frame";
    return env->NewStringUTF(info.c_str());
}

jint nativeSampleRate(JNIEnv* /*env*/, jclass /*clazz*/) { return sui::kSampleRate; }

jint nativeFrameSize(JNIEnv* /*env*/, jclass /*clazz*/) { return sui::kFrameSize; }

/**
 * Applies the UI tuning values and returns the sanitised result as
 * {vadThreshold, aecTailMs, agcTargetDb, noiseSuppression, aecFilterSamples}.
 */
jfloatArray nativeSanitizeTuning(JNIEnv* env, jclass /*clazz*/, jfloat vad, jint tailMs,
                                jfloat agcDb, jfloat ns) {
    sui::DspTuning tuning;
    tuning.vadThreshold = vad;
    tuning.aecTailMs = tailMs;
    tuning.agcTargetDb = agcDb;
    tuning.noiseSuppression = ns;

    const sui::DspTuning clean = sui::sanitize(tuning);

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

const JNINativeMethod kMethods[] = {
    {"nativeBuildInfo", "()Ljava/lang/String;", reinterpret_cast<void*>(nativeBuildInfo)},
    {"nativeSampleRate", "()I", reinterpret_cast<void*>(nativeSampleRate)},
    {"nativeFrameSize", "()I", reinterpret_cast<void*>(nativeFrameSize)},
    {"nativeSanitizeTuning", "(FIFI)[F", reinterpret_cast<void*>(nativeSanitizeTuning)},
};

} // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    jclass clazz = env->FindClass("com/sui/recorder/core/nativebridge/NativeEngine");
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
