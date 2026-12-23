#include "../MonitorEngine.h"

#include <jni.h>
#include <string>
#include <vector>

namespace {

monitoreo::MonitorEngine &engine() {
    static monitoreo::MonitorEngine *sInstance = new monitoreo::MonitorEngine();
    return *sInstance;
}

std::string jstringToUtf8(JNIEnv *env, jstring str) {
    if (!str) return {};
    const char *chars = env->GetStringUTFChars(str, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(str, chars);
    return out;
}

jobjectArray buildDeviceArray(JNIEnv *env, const std::vector<monitoreo::AudioDeviceInfo> &devices) {
    jclass strClass = env->FindClass("java/lang/String");
    // Cada fila codificada como: id \t name \t minCh \t maxCh \t sampleRate \t isDefault \t isInput
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(devices.size()), strClass, nullptr);
    for (size_t i = 0; i < devices.size(); ++i) {
        const auto &d = devices[i];
        std::string line = d.id + "\t" + d.name + "\t" +
                           std::to_string(d.minChannels) + "\t" +
                           std::to_string(d.maxChannels) + "\t" +
                           std::to_string(d.nativeSampleRate) + "\t" +
                           (d.isDefault ? "1" : "0") + "\t" +
                           (d.isInput ? "1" : "0");
        jstring jline = env->NewStringUTF(line.c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), jline);
        env->DeleteLocalRef(jline);
    }
    return arr;
}

} // namespace

extern "C" {

JNIEXPORT jobjectArray JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeListOutputDevices(JNIEnv *env, jclass /*cls*/) {
    return buildDeviceArray(env, engine().listOutputDevices());
}

JNIEXPORT jobjectArray JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeListInputDevices(JNIEnv *env, jclass /*cls*/) {
    return buildDeviceArray(env, engine().listInputDevices());
}

JNIEXPORT jint JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeOpenTestOutput(JNIEnv *env, jclass /*cls*/,
                                                              jstring deviceId,
                                                              jint preferredBufferFrames,
                                                              jboolean exclusive) {
    return engine().openTestOutput(jstringToUtf8(env, deviceId), preferredBufferFrames,
                                   exclusive == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeCloseTestOutput(JNIEnv * /*env*/, jclass /*cls*/) {
    engine().closeTestOutput();
}

JNIEXPORT void JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeSetTestTone(JNIEnv * /*env*/, jclass /*cls*/,
                                                           jboolean enabled) {
    engine().setTestToneEnabled(enabled == JNI_TRUE);
}

JNIEXPORT jdoubleArray JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeReadOutputMetrics(JNIEnv *env, jclass /*cls*/) {
    const auto m = engine().outputMetrics();
    jdouble vals[10] = {
            static_cast<double>(m.audioApi),
            static_cast<double>(m.sampleRate),
            static_cast<double>(m.channelCount),
            static_cast<double>(m.framesPerBurst),
            static_cast<double>(m.bufferSizeFrames),
            static_cast<double>(m.bufferCapacityFrames),
            static_cast<double>(m.sharingMode),
            static_cast<double>(m.xRunCount),
            m.latencyMillis,
            static_cast<double>(engine().callbackCount()),
    };
    jdoubleArray arr = env->NewDoubleArray(10);
    env->SetDoubleArrayRegion(arr, 0, 10, vals);
    return arr;
}

JNIEXPORT jdoubleArray JNICALL
Java_com_monitoreosc_engine_NativeEngine_nativeRunCpuBenchmark(JNIEnv *env, jclass /*cls*/,
                                                               jint channels,
                                                               jint musicians,
                                                               jint durationMs,
                                                               jint mode) {
    const auto r = monitoreo::MonitorEngine::runCpuBenchmark(channels, musicians, durationMs, mode);
    jdouble vals[6] = {
            r.meanCorePercent,
            r.p999BlockMs,
            r.maxBlockMs,
            static_cast<double>(r.overruns),
            static_cast<double>(r.totalBlocks),
            r.opusBitrateKbps,
    };
    jdoubleArray arr = env->NewDoubleArray(6);
    env->SetDoubleArrayRegion(arr, 0, 6, vals);
    return arr;
}

} // extern "C"
