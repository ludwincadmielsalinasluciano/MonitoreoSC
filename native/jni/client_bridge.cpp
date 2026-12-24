#include "../client/MonitorClient.h"
#include "JniUtil.h"

using namespace monitoreo;

namespace {
MonitorClient &client() {
    static auto *instance = new MonitorClient();
    return *instance;
}
} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_monitoreosc_engine_NativeClient_nativeStart(JNIEnv *env, jclass, jstring ip, jint port, jlong token,
                                                     jstring deviceId, jint bufferFrames, jboolean exclusive,
                                                     jfloat marginFrames, jint holdSeconds, jint freezes) {
    ClientConfig c;
    c.serverIp = jni::toUtf8(env, ip);
    c.serverPort = static_cast<uint16_t>(port);
    c.token = static_cast<uint64_t>(token);
    c.deviceId = jni::toUtf8(env, deviceId);
    c.bufferFrames = bufferFrames;
    c.exclusive = exclusive == JNI_TRUE;
    c.tuning.marginFrames = marginFrames;
    c.tuning.holdSeconds = holdSeconds;
    c.tuning.freezesToTrust = freezes;
    return client().start(c);
}

JNIEXPORT void JNICALL Java_com_monitoreosc_engine_NativeClient_nativeStop(JNIEnv *, jclass) { client().stop(); }

JNIEXPORT void JNICALL
Java_com_monitoreosc_engine_NativeClient_nativeSetTuning(JNIEnv *, jclass, jfloat marginFrames, jint holdSeconds,
                                                         jint freezes) {
    PlayoutTuning t;
    t.marginFrames = marginFrames;
    t.holdSeconds = holdSeconds;
    t.freezesToTrust = freezes;
    client().setTuning(t);
}

JNIEXPORT void JNICALL Java_com_monitoreosc_engine_NativeClient_nativeSetVolume(JNIEnv *, jclass, jfloat gain) {
    client().setVolume(gain);
}

JNIEXPORT jdoubleArray JNICALL Java_com_monitoreosc_engine_NativeClient_nativeReadStats(JNIEnv *env, jclass) {
    const ClientStats s = client().stats();
    return jni::fromDoubles(env, {
            s.running ? 1.0 : 0.0,
            s.audioOpen ? 1.0 : 0.0,
            s.playout.playing ? 1.0 : 0.0,
            static_cast<double>(s.packetsReceived),
            static_cast<double>(s.msSinceLastPacket),
            static_cast<double>(s.playout.framesPlayed),
            static_cast<double>(s.playout.framesLost + s.playout.framesLate),
            static_cast<double>(s.playout.framesRecovered),
            static_cast<double>(s.playout.dropouts),
            s.playout.bufferMs,
            s.playout.targetMs,
            s.playout.jitterMs,
            s.playout.correctionPpm,
            s.rttMs,
            s.outputPeak,
            s.output.latencyMillis,
            static_cast<double>(s.output.sampleRate),
            static_cast<double>(s.output.framesPerBurst),
            static_cast<double>(s.output.xRunCount),
            static_cast<double>(s.output.audioApi),
            static_cast<double>(s.output.sharingMode),
    });
}

JNIEXPORT jfloatArray JNICALL Java_com_monitoreosc_engine_NativeClient_nativeReadMeters(JNIEnv *env, jclass) {
    float values[MonitorClient::kMaxMeters];
    const int32_t n = client().readMeters(values, MonitorClient::kMaxMeters);
    jfloatArray arr = env->NewFloatArray(n);
    env->SetFloatArrayRegion(arr, 0, n, values);
    return arr;
}

} // extern "C"
