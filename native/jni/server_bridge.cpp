#include "../platform/windows/AsioDevice.h"
#include "../server/MonitorServer.h"
#include "JniUtil.h"

using namespace monitoreo;

namespace {

MonitorServer &server() {
    static auto *instance = new MonitorServer();
    return *instance;
}

/** El orden debe coincidir con StripSettings.toFloatArray() en Kotlin. */
StripParams parseStrip(const std::vector<float> &v) {
    StripParams p;
    size_t i = 0;
    p.gateOn = v[i++] > 0.5f;
    p.gateThresholdDb = v[i++];
    p.gateReleaseMs = v[i++];
    p.compOn = v[i++] > 0.5f;
    p.compThresholdDb = v[i++];
    p.compRatio = v[i++];
    p.compAttackMs = v[i++];
    p.compReleaseMs = v[i++];
    p.compMakeupDb = v[i++];
    p.hpfOn = v[i++] > 0.5f;
    p.hpfHz = v[i++];
    p.lowGainDb = v[i++];
    p.lowHz = v[i++];
    p.lowMidGainDb = v[i++];
    p.lowMidHz = v[i++];
    p.lowMidQ = v[i++];
    p.highMidGainDb = v[i++];
    p.highMidHz = v[i++];
    p.highMidQ = v[i++];
    p.highGainDb = v[i++];
    p.highHz = v[i++];
    return p;
}
constexpr size_t kStripFloats = 21;

} // namespace

#define JNI_FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_monitoreosc_server_NativeServer_##name

JNI_FN(jobjectArray, nativeListAsioDrivers)(JNIEnv *env, jclass) {
    std::vector<std::string> rows;
    for (const auto &d : AsioDevice::listDrivers()) rows.push_back(d.id + "\t" + d.name);
    return jni::fromStrings(env, rows);
}

JNI_FN(jint, nativeStart)(JNIEnv *env, jclass, jint source, jstring deviceId, jint bufferFrames, jboolean exclusive,
                          jint firstChannel, jint channels, jobjectArray files, jint port, jint codec, jint bitrate,
                          jint complexity, jint cable, jstring cableDevice) {
    ServerConfig c;
    c.source = static_cast<SourceKind>(source);
    c.capture.deviceId = jni::toUtf8(env, deviceId);
    c.capture.bufferFrames = bufferFrames;
    c.capture.exclusive = exclusive == JNI_TRUE;
    c.capture.firstChannel = firstChannel;
    c.capture.channels = channels;
    c.files = jni::toStrings(env, files);
    c.port = static_cast<uint16_t>(port);
    c.codec = codec == 1 ? StreamCodec::Pcm16 : StreamCodec::Opus;
    c.bitrateBps = bitrate;
    c.complexity = complexity;
    c.cable = static_cast<CableKind>(cable);
    c.cableDeviceId = jni::toUtf8(env, cableDevice);
    return server().start(c);
}

JNI_FN(void, nativeStop)(JNIEnv *, jclass) { server().stop(); }
JNI_FN(jint, nativePort)(JNIEnv *, jclass) { return server().port(); }
JNI_FN(void, nativeShowAsioPanel)(JNIEnv *, jclass) { server().showAsioPanel(); }

JNI_FN(jobjectArray, nativeChannelLabels)(JNIEnv *env, jclass) {
    return jni::fromStrings(env, server().channelLabels());
}

JNI_FN(void, nativeSetToken)(JNIEnv *, jclass, jint slot, jlong token) {
    server().setToken(slot, static_cast<uint64_t>(token));
}

JNI_FN(void, nativeSetSends)(JNIEnv *env, jclass, jint slot, jfloatArray gains, jfloatArray pans, jintArray flags) {
    constexpr int32_t kN = MonitorMixer::kMaxChannels;
    const auto g = jni::toFloats(env, gains, kN);
    const auto p = jni::toFloats(env, pans, kN);
    std::vector<jint> f(kN, 0);
    env->GetIntArrayRegion(flags, 0, std::min<jsize>(kN, env->GetArrayLength(flags)), f.data());
    std::vector<MonitorMixer::SendParams> sends(kN);
    for (int32_t i = 0; i < kN; ++i) {
        sends[i].gain = g[i];
        sends[i].pan = p[i];
        sends[i].mute = (f[i] & 1) != 0;
        sends[i].solo = (f[i] & 2) != 0;
        sends[i].customDsp = (f[i] & 4) != 0;
    }
    server().mixer().setSends(slot, sends.data(), kN);
}

JNI_FN(void, nativeSetMaster)(JNIEnv *env, jclass, jint slot, jfloatArray values) {
    const auto v = jni::toFloats(env, values, 9);
    MonitorMixer::MasterParams m;
    m.gain = v[0];
    m.lowGainDb = v[1];
    m.midGainDb = v[2];
    m.highGainDb = v[3];
    m.compOn = v[4] > 0.5f;
    m.enhance = v[5] > 0.5f;
    m.limiterCeilingDb = v[6];
    m.reverbReturn = v[7];
    m.delayReturn = v[8];
    server().mixer().setMaster(slot, m);
}

JNI_FN(void, nativeSetChannel)(JNIEnv *, jclass, jint channel, jfloat trim, jfloat reverb, jfloat delay) {
    MonitorMixer::ChannelParams c;
    c.trim = trim;
    c.reverbSend = reverb;
    c.delaySend = delay;
    server().mixer().setChannel(channel, c);
}

JNI_FN(void, nativeSetStrip)(JNIEnv *env, jclass, jint slot, jint channel, jfloatArray values) {
    const StripParams p = parseStrip(jni::toFloats(env, values, kStripFloats));
    if (slot < 0) server().mixer().setSharedStrip(channel, p);
    else server().mixer().setCustomStrip(slot, channel, p);
}

JNI_FN(void, nativeSetFx)(JNIEnv *env, jclass, jfloatArray values) {
    const auto v = jni::toFloats(env, values, 6);
    MonitorMixer::FxParams f;
    f.reverbDecay = v[0];
    f.reverbDamping = v[1];
    f.reverbPreDelayMs = v[2];
    f.delayMs = v[3];
    f.delayFeedback = v[4];
    f.delayTone = v[5];
    server().mixer().setFx(f);
}

JNI_FN(void, nativeSetCablePair)(JNIEnv *, jclass, jint pair, jint slot) { server().setCablePair(pair, slot); }
JNI_FN(void, nativeSetPlaying)(JNIEnv *, jclass, jboolean on) { server().setPlaying(on == JNI_TRUE); }
JNI_FN(void, nativeSetLooping)(JNIEnv *, jclass, jboolean on) { server().setLooping(on == JNI_TRUE); }
JNI_FN(void, nativeSeek)(JNIEnv *, jclass, jdouble seconds) { server().seek(seconds); }

JNI_FN(jboolean, nativeStartRecording)(JNIEnv *env, jclass, jstring directory, jobjectArray names) {
    return server().startRecording(jni::toUtf8(env, directory), jni::toStrings(env, names)) ? JNI_TRUE : JNI_FALSE;
}
JNI_FN(void, nativeStopRecording)(JNIEnv *, jclass) { server().stopRecording(); }

JNI_FN(jdoubleArray, nativeReadStats)(JNIEnv *env, jclass) {
    const ServerStats s = server().stats();
    return jni::fromDoubles(env, {
            s.running ? 1.0 : 0.0,
            static_cast<double>(s.source.channels),
            static_cast<double>(s.source.sampleRate),
            static_cast<double>(s.source.blockFrames),
            s.source.latencyMs,
            static_cast<double>(s.source.overflows),
            s.source.connected ? 1.0 : 0.0,
            s.source.playing ? 1.0 : 0.0,
            s.source.positionSeconds,
            s.source.lengthSeconds,
            s.loadPercent,
            s.worstBlockMs,
            static_cast<double>(s.lateBlocks),
            static_cast<double>(s.blocks),
            static_cast<double>(s.activeMusicians),
            static_cast<double>(s.cablePairs),
            s.cableLatencyMs,
            static_cast<double>(s.cableUnderruns),
            s.recording ? 1.0 : 0.0,
            s.recordedSeconds,
            static_cast<double>(s.recordDropped),
            s.recordDiskError ? 1.0 : 0.0,
    });
}

JNI_FN(jstring, nativeReadAddress)(JNIEnv *env, jclass, jint slot) {
    return env->NewStringUTF(server().link(slot).address.c_str());
}

JNI_FN(jdoubleArray, nativeReadLink)(JNIEnv *env, jclass, jint slot) {
    const MusicianLink l = server().link(slot);
    return jni::fromDoubles(env, {
            l.connected ? 1.0 : 0.0,
            static_cast<double>(l.msSinceSeen),
            static_cast<double>(l.framesPlayed),
            static_cast<double>(l.framesLost),
            static_cast<double>(l.framesRecovered),
            static_cast<double>(l.dropouts),
            l.bufferMs,
            l.jitterMs,
            l.outputLatencyMs,
            l.rttMs,
            static_cast<double>(l.deviceGlitches),
    });
}

JNI_FN(jfloatArray, nativeReadMeters)(JNIEnv *env, jclass) {
    constexpr int32_t kN = MonitorServer::kMaxChannels + MonitorServer::kMaxMusicians;
    float v[kN];
    server().readMeters(v);
    jfloatArray arr = env->NewFloatArray(kN);
    env->SetFloatArrayRegion(arr, 0, kN, v);
    return arr;
}
