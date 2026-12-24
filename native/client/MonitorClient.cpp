#include "MonitorClient.h"

#include "../core/Dsp.h"
#include "../platform/Log.h"
#include "../platform/ThreadPriority.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

namespace {
constexpr uint64_t kKeepAliveUs = 250'000;
constexpr uint64_t kAudioRetryUs = 500'000;
constexpr uint64_t kSilentSocketUs = 1'500'000;
constexpr uint64_t kStaleMetersUs = 500'000;

uint16_t toX10(double v) {
    return static_cast<uint16_t>(std::clamp(v * 10.0, 0.0, 65535.0));
}
} // namespace

MonitorClient::MonitorClient() : mBackend(createPlatformAudioBackend()) {}

MonitorClient::~MonitorClient() { stop(); }

int32_t MonitorClient::start(const ClientConfig &config) {
    stop();
    mConfig = config;
    mServer = UdpAddress::parse(config.serverIp, config.serverPort);
    if (!mServer.valid()) return kBackendErrorUnavailable;
    if (!mSocket.open(0)) return kBackendErrorInternal;

    mPlayout.setTuning(config.tuning);
    mPackets.store(0, std::memory_order_relaxed);
    mLastPacketUs.store(0, std::memory_order_relaxed);
    mRttMs.store(-1.0, std::memory_order_relaxed);
    mMeterCount.store(0, std::memory_order_relaxed);
    mAudioLost.store(false, std::memory_order_relaxed);

    if (!openAudio()) {
        mSocket.close();
        return kBackendErrorUnavailable;
    }
    mRunning.store(true, std::memory_order_release);
    mThread = std::thread([this] { networkLoop(); });
    return kBackendOk;
}

void MonitorClient::stop() {
    mRunning.store(false, std::memory_order_release);
    if (mThread.joinable()) mThread.join();
    closeAudio();
    mSocket.close();
}

bool MonitorClient::openAudio() {
    std::lock_guard<std::mutex> guard(mAudioLock);
    if (!mBackend) return false;
    BackendConfig cfg;
    cfg.deviceId = mConfig.deviceId;
    cfg.preferredBufferFrames = mConfig.bufferFrames;
    cfg.preferredChannels = 2;
    cfg.exclusiveMode = mConfig.exclusive;
    if (mBackend->openOutput(cfg, &MonitorClient::renderStatic, &MonitorClient::disconnectStatic, this) != kBackendOk) {
        return false;
    }
    mLastMetrics = mBackend->metrics();
    PlayoutTuning tuning = mConfig.tuning;
    mPlayout.configure(mLastMetrics.sampleRate, tuning);
    if (mBackend->start() != kBackendOk) {
        mBackend->close();
        return false;
    }
    mAudioLost.store(false, std::memory_order_release);
    mAudioOpen.store(true, std::memory_order_release);
    return true;
}

void MonitorClient::closeAudio() {
    std::lock_guard<std::mutex> guard(mAudioLock);
    if (mBackend && mBackend->isOpen()) {
        mBackend->stop();
        mBackend->close();
    }
    mAudioOpen.store(false, std::memory_order_release);
}

void MonitorClient::renderStatic(void *user, float *out, int32_t frames, int32_t channels) {
    auto *self = static_cast<MonitorClient *>(user);
    self->mPlayout.render(out, frames, channels);
    const float target = self->mVolume.load(std::memory_order_relaxed);
    float peak = 0.0f;
    for (int32_t i = 0; i < frames; ++i) {
        self->mVolumeNow += 0.002f * (target - self->mVolumeNow);
        for (int32_t c = 0; c < channels; ++c) {
            float &s = out[static_cast<size_t>(i) * channels + c];
            s = SafetyLimiter::softClip(s * self->mVolumeNow);
            peak = std::max(peak, std::fabs(s));
        }
    }
    if (peak > self->mPeak.load(std::memory_order_relaxed)) self->mPeak.store(peak, std::memory_order_relaxed);
}

void MonitorClient::disconnectStatic(void *user, int32_t error) {
    // Desconectar los audífonos cierra el flujo: lo reabre el hilo de red, nunca este callback.
    LOGI("MonitorClient: salida de audio perdida (%d)", error);
    static_cast<MonitorClient *>(user)->mAudioLost.store(true, std::memory_order_release);
}

void MonitorClient::sendKeepAlive() {
    const PlayoutStats p = mPlayout.stats();
    KeepAlivePacket k;
    k.token = mConfig.token;
    k.clientTimeUs = monotonicMicros();
    k.framesPlayed = static_cast<uint32_t>(p.framesPlayed);
    k.framesLost = static_cast<uint32_t>(p.framesLost + p.framesLate);
    k.framesRecovered = static_cast<uint32_t>(p.framesRecovered);
    k.dropouts = static_cast<uint32_t>(p.dropouts);
    k.bufferMsX10 = toX10(p.bufferMs);
    k.jitterMsX10 = toX10(p.jitterMs);
    k.rttMsX10 = toX10(mRttMs.load(std::memory_order_relaxed));
    {
        std::lock_guard<std::mutex> guard(mAudioLock);
        if (mBackend && mBackend->isOpen()) mLastMetrics = mBackend->metrics();
        k.outputLatencyMsX10 = toX10(mLastMetrics.latencyMillis);
        if (mLastMetrics.xRunCount >= 0) {
            k.deviceGlitchesKnown = 1;
            k.deviceGlitches = static_cast<uint16_t>(std::min(mLastMetrics.xRunCount, 65535));
        }
    }
    mSocket.sendTo(mServer, &k, sizeof(k));
}

void MonitorClient::handleDatagram(const uint8_t *data, int32_t bytes) {
    WirePacketHeader hdr;
    if (parsePacketHeader(data, bytes, hdr)) {
        const uint64_t now = monotonicMicros();
        const uint8_t *curr = data + sizeof(WirePacketHeader);
        const uint8_t *prev = hdr.prevPayloadBytes > 0 ? curr + hdr.currPayloadBytes : nullptr;
        mPlayout.pushPacket(hdr, curr, prev, now);
        mPackets.fetch_add(1, std::memory_order_relaxed);
        mLastPacketUs.store(now, std::memory_order_relaxed);
        if (hdr.flags & kFlagHasMeters) {
            const int32_t pos = static_cast<int32_t>(sizeof(WirePacketHeader)) + hdr.currPayloadBytes + hdr.prevPayloadBytes;
            if (pos < bytes) {
                const int32_t count = std::min<int32_t>({data[pos], kMaxMeters, bytes - pos - 1});
                for (int32_t i = 0; i < count; ++i) mMeters[i].store(data[pos + 1 + i], std::memory_order_relaxed);
                mMeterCount.store(count, std::memory_order_relaxed);
            }
        }
        return;
    }
    if (bytes >= static_cast<int32_t>(sizeof(EchoPacket))) {
        EchoPacket echo;
        std::memcpy(&echo, data, sizeof(echo));
        if (echo.magic != kEchoMagic) return;
        const double rtt = static_cast<double>(static_cast<int64_t>(monotonicMicros() - echo.clientTimeUs)) * 0.001;
        if (rtt < 0.0 || rtt > 5000.0) return;
        const double old = mRttMs.load(std::memory_order_relaxed);
        mRttMs.store(old < 0.0 ? rtt : old + 0.25 * (rtt - old), std::memory_order_relaxed);
    }
}

void MonitorClient::networkLoop() {
    ScopedAudioThreadPriority priority;
    uint8_t buffer[2048];
    uint64_t nextKeepAlive = 0;
    uint64_t socketSince = monotonicMicros();
    while (mRunning.load(std::memory_order_acquire)) {
        const uint64_t now = monotonicMicros();
        if (now >= nextKeepAlive) {
            sendKeepAlive();
            nextKeepAlive = now + kKeepAliveUs;
        }
        if (mAudioLost.load(std::memory_order_acquire) && now >= mNextAudioRetryUs) {
            closeAudio();
            if (!openAudio()) mNextAudioRetryUs = now + kAudioRetryUs;
        }
        UdpAddress from;
        const int32_t got = mSocket.receiveFrom(buffer, sizeof(buffer), from, 50);
        // Al cambiar de red el socket queda inservible, a veces sin dar error: Android lo deja atado
        // a la red anterior. Se abre otro y el servidor aprende la dirección con el siguiente aviso.
        const uint64_t alive = std::max(socketSince, mLastPacketUs.load(std::memory_order_relaxed));
        if (got < 0 || (got == 0 && monotonicMicros() > alive + kSilentSocketUs)) {
            if (got < 0) std::this_thread::sleep_for(std::chrono::milliseconds(200));
            mSocket.close();
            mSocket.open(0);
            socketSince = monotonicMicros();
            nextKeepAlive = 0;
            continue;
        }
        if (got > 0 && from.ip == mServer.ip && from.port == mServer.port) handleDatagram(buffer, got);
    }
}

ClientStats MonitorClient::stats() {
    ClientStats s;
    s.playout = mPlayout.stats();
    s.running = isRunning();
    s.audioOpen = mAudioOpen.load(std::memory_order_acquire) && !mAudioLost.load(std::memory_order_acquire);
    s.rttMs = mRttMs.load(std::memory_order_relaxed);
    s.outputPeak = mPeak.exchange(0.0f, std::memory_order_relaxed);
    s.packetsReceived = mPackets.load(std::memory_order_relaxed);
    const uint64_t last = mLastPacketUs.load(std::memory_order_relaxed);
    s.msSinceLastPacket = last == 0 ? -1 : static_cast<int32_t>((monotonicMicros() - last) / 1000);
    std::lock_guard<std::mutex> guard(mAudioLock);
    s.output = mLastMetrics;
    return s;
}

int32_t MonitorClient::readMeters(float *out, int32_t capacity) const {
    const int32_t count = std::min(capacity, mMeterCount.load(std::memory_order_relaxed));
    // Sin señal, el último nivel recibido ya no dice nada: se apagan en vez de quedarse encendidos.
    const bool fresh = monotonicMicros() - mLastPacketUs.load(std::memory_order_relaxed) < kStaleMetersUs;
    for (int32_t i = 0; i < count; ++i) out[i] = fresh ? decodeMeter(mMeters[i].load(std::memory_order_relaxed)) : 0.0f;
    return count;
}

} // namespace monitoreo
