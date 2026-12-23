#include "MonitorServer.h"

#include "../platform/Log.h"
#include "../platform/ThreadPriority.h"
#include "../platform/windows/AsioDevice.h"

#include <algorithm>
#include <chrono>
#include <cstring>

namespace monitoreo {

namespace {
constexpr uint64_t kSilentClientUs = 3'000'000;
constexpr double kBudgetMs = 2.5;
constexpr int32_t kMeterBlocks = 40; // 10 veces por segundo

uint64_t packAddress(const UdpAddress &a) { return (static_cast<uint64_t>(a.ip) << 16) | a.port; }
UdpAddress unpackAddress(uint64_t v) {
    UdpAddress a;
    a.ip = static_cast<uint32_t>(v >> 16);
    a.port = static_cast<uint16_t>(v & 0xFFFF);
    return a;
}
} // namespace

MonitorServer::MonitorServer()
    : mPlanar(static_cast<size_t>(kMaxChannels) * kBlock, 0.0f),
      mMixes(static_cast<size_t>(kMaxMusicians) * kBlock * 2, 0.0f) {
    mMixer.configure(48000, kMaxChannels, kMaxMusicians, false, false);
    // Nadie escucha nada hasta que se le asigne una mezcla.
    std::array<MonitorMixer::SendParams, kMaxChannels> silent{};
    for (auto &s : silent) s.gain = 0.0f;
    for (int32_t m = 0; m < kMaxMusicians; ++m) {
        mMixer.setSends(m, silent.data(), kMaxChannels);
        mMixer.setMusicianActive(m, false);
    }
    for (auto &c : mCableMap) c.store(-1, std::memory_order_relaxed);
}

MonitorServer::~MonitorServer() { stop(); }

int32_t MonitorServer::start(const ServerConfig &config) {
    stop();
    std::lock_guard<std::mutex> guard(mControl);
    mConfig = config;

    if (config.source == SourceKind::Asio) {
        mAsio = std::make_shared<AsioDevice>();
        if (mAsio->open(config.capture.deviceId, config.capture.bufferFrames) != kBackendOk) {
            mAsio.reset();
            return kServerErrorSource;
        }
        mSource = createAsioSource(config.capture, mAsio);
    } else if (config.source == SourceKind::Wasapi) {
        mSource = createWasapiSource(config.capture);
    } else if (config.source == SourceKind::Files) {
        mSource = createMultitrackSource(config.files);
    } else {
        mSource = createDemoSource();
    }

    const auto fail = [this](int32_t code) {
        mCable.close();
        if (mAsio) mAsio->close();
        if (mSource) mSource->stop();
        mSource.reset();
        mAsio.reset();
        mSocket.close();
        return code;
    };

    if (!mSource->start()) return fail(kServerErrorSource);
    if (!mSocket.open(config.port)) return fail(kServerErrorPort);
    mPort = mSocket.localPort();

    const SourceStatus src = mSource->status();
    if (config.cable == CableKind::SameAsio && mAsio) {
        const AsioInfo info = mAsio->info();
        mCable.attachExternal(info.outputs, info.sampleRate, info.bufferFrames);
    } else if (config.cable == CableKind::Wasapi) {
        const int32_t inputBlock = static_cast<int32_t>(static_cast<int64_t>(src.blockFrames) * 48000 /
                                                        std::max(1, src.sampleRate));
        if (mCable.open(config.cableDeviceId, 0, false, inputBlock) != kBackendOk) return fail(kServerErrorCable);
    }

    for (auto &slot : mSlots) {
        slot.encoder.configure(config.codec, config.bitrateBps, config.complexity);
        slot.address.store(0, std::memory_order_relaxed);
        slot.lastSeenUs.store(0, std::memory_order_relaxed);
        slot.flow = 0;
    }
    if (!mPool) {
        const auto cores = static_cast<int32_t>(std::thread::hardware_concurrency());
        mPool = std::make_unique<WorkerPool>(std::clamp(cores / 2 - 1, 0, 3));
    }

    // La secuencia sale de la hora: tras un reinicio siempre va por delante de la anterior.
    const auto wallMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                                std::chrono::system_clock::now().time_since_epoch()).count();
    mSequence = static_cast<uint32_t>((wallMs * 2 / 5) & 0x7FFFFFFF);
    mLateBlocks.store(0);
    mBlocks.store(0);
    mWorstMs.store(0.0f);
    for (auto &m : mMeters) m.store(0.0f);

    mRunning.store(true, std::memory_order_release);
    if (mAsio && mAsio->start(&MonitorServer::asioProcess, this) != kBackendOk) {
        mRunning.store(false);
        return fail(kServerErrorSource);
    }
    mReceiveThread = std::thread([this] { receiveLoop(); });
    mMixThread = std::thread([this] { mixLoop(); });
    LOGI("Servidor en el puerto UDP %u con %d canales", mPort, mSource->channels());
    return kServerOk;
}

void MonitorServer::stop() {
    std::lock_guard<std::mutex> guard(mControl);
    mRunning.store(false, std::memory_order_release);
    if (mMixThread.joinable()) mMixThread.join();
    if (mReceiveThread.joinable()) mReceiveThread.join();
    mRecorder.stop();
    if (mAsio) mAsio->close();
    mCable.close();
    if (mSource) mSource->stop();
    mSource.reset();
    mAsio.reset();
    mSocket.close();
    mActive.store(0);
    mLoad.store(0.0f);
}

std::vector<std::string> MonitorServer::channelLabels() {
    std::lock_guard<std::mutex> guard(mControl);
    return mSource ? mSource->channelLabels() : std::vector<std::string>{};
}

void MonitorServer::setToken(int32_t slot, uint64_t token) {
    if (slot < 0 || slot >= kMaxMusicians) return;
    Slot &s = mSlots[slot];
    if (s.token.load(std::memory_order_relaxed) == token) return;
    s.address.store(0, std::memory_order_relaxed);
    s.lastSeenUs.store(0, std::memory_order_relaxed);
    s.played.store(0);
    s.lost.store(0);
    s.recovered.store(0);
    s.dropouts.store(0);
    s.token.store(token, std::memory_order_release);
}

void MonitorServer::setCablePair(int32_t pair, int32_t slot) {
    if (pair < 0 || pair >= CableOutput::kMaxPairs) return;
    mCableMap[pair].store(slot >= 0 && slot < kMaxMusicians ? slot : -1, std::memory_order_relaxed);
}

void MonitorServer::setPlaying(bool playing) {
    std::lock_guard<std::mutex> guard(mControl);
    if (mSource) mSource->setPlaying(playing);
}
void MonitorServer::setLooping(bool looping) {
    std::lock_guard<std::mutex> guard(mControl);
    if (mSource) mSource->setLooping(looping);
}
void MonitorServer::seek(double seconds) {
    std::lock_guard<std::mutex> guard(mControl);
    if (mSource) mSource->seek(seconds);
}

bool MonitorServer::startRecording(const std::string &directory, const std::vector<std::string> &names) {
    if (!isRunning()) return false;
    return mRecorder.start(directory, names);
}

void MonitorServer::showAsioPanel() {
    std::shared_ptr<AsioDevice> device;
    {
        std::lock_guard<std::mutex> guard(mControl);
        device = mAsio;
    }
    if (device) device->showControlPanel();
}

void MonitorServer::asioProcess(void *user, const float *in, int32_t, float *out, int32_t outputs, int32_t frames) {
    auto *self = static_cast<MonitorServer *>(user);
    pushToAsioSource(self->mSource.get(), in, frames);
    if (out && self->mCable.isOpen()) self->mCable.render(out, frames, outputs);
}

// ----------------------------------------------------------- hilo de recepción

void MonitorServer::receiveLoop() {
    uint8_t buffer[512];
    while (mRunning.load(std::memory_order_acquire)) {
        UdpAddress from;
        const int32_t got = mSocket.receiveFrom(buffer, sizeof(buffer), from, 100);
        if (got < 0) {
            Sleep(50);
            continue;
        }
        if (got < static_cast<int32_t>(sizeof(KeepAlivePacket))) continue;
        KeepAlivePacket k;
        std::memcpy(&k, buffer, sizeof(k));
        if (k.magic != kKeepAliveMagic || k.version != kPacketVersion || k.token == 0) continue;

        for (auto &s : mSlots) {
            if (s.token.load(std::memory_order_acquire) != k.token) continue;
            const uint64_t packed = packAddress(from);
            if (s.address.exchange(packed, std::memory_order_acq_rel) != packed) {
                mSocket.removeVoiceFlow(s.flow);
                s.flow = mSocket.addVoiceFlow(from);
            }
            s.played.store(k.framesPlayed, std::memory_order_relaxed);
            s.lost.store(k.framesLost, std::memory_order_relaxed);
            s.recovered.store(k.framesRecovered, std::memory_order_relaxed);
            s.dropouts.store(k.dropouts, std::memory_order_relaxed);
            s.buffer.store(k.bufferMsX10, std::memory_order_relaxed);
            s.jitter.store(k.jitterMsX10, std::memory_order_relaxed);
            s.latency.store(k.outputLatencyMsX10, std::memory_order_relaxed);
            s.rtt.store(k.rttMsX10, std::memory_order_relaxed);
            s.glitches.store(k.deviceGlitchesKnown ? k.deviceGlitches : -1, std::memory_order_relaxed);
            s.lastSeenUs.store(monotonicMicros(), std::memory_order_release);
            EchoPacket echo;
            echo.clientTimeUs = k.clientTimeUs;
            mSocket.sendTo(from, &echo, sizeof(echo));
            break;
        }
    }
}

// --------------------------------------------------------------- hilo de mezcla

void MonitorServer::encodeJob(void *context, int32_t index) {
    auto *self = static_cast<MonitorServer *>(context);
    const int32_t slotIndex = self->mJobs[index];
    Slot &slot = self->mSlots[slotIndex];
    uint8_t packet[MixEncoder::kMaxDatagram];
    const int32_t bytes = slot.encoder.buildPacket(
            self->mMixes.data() + static_cast<size_t>(slotIndex) * kBlock * 2, static_cast<uint8_t>(slotIndex),
            self->mSequence, self->mBlockTimeUs, self->mMeterBytes.data(), self->mMeterCountToSend, packet,
            sizeof(packet));
    if (bytes > 0) self->mSocket.sendTo(unpackAddress(slot.address.load(std::memory_order_acquire)), packet, bytes);
}

void MonitorServer::mixLoop() {
    ScopedAudioThreadPriority priority;
    disableDenormals();

    const int32_t channels = std::min(mSource->channels(), kMaxChannels);
    std::array<float *, kMaxChannels> planar{};
    std::array<const float *, kMaxChannels> inputs{};
    for (int32_t c = 0; c < kMaxChannels; ++c) {
        planar[c] = mPlanar.data() + static_cast<size_t>(c) * kBlock;
        inputs[c] = c < channels ? planar[c] : nullptr;
    }
    std::array<float *, kMaxMusicians> mixes{};
    for (int32_t m = 0; m < kMaxMusicians; ++m) mixes[m] = mMixes.data() + static_cast<size_t>(m) * kBlock * 2;
    uint32_t activeBits = 0;
    for (int32_t m = 0; m < kMaxMusicians; ++m) mMixer.setMusicianActive(m, false);
    int32_t meterCountdown = 0;

    while (mRunning.load(std::memory_order_acquire)) {
        if (!mSource->readBlock(planar.data(), kBlock, 50)) continue;
        const uint64_t begin = monotonicMicros();
        mBlockTimeUs = begin;

        // Solo se mezcla para quien está conectado o tiene una salida física asignada.
        uint32_t wanted = 0, streaming = 0;
        for (int32_t m = 0; m < kMaxMusicians; ++m) {
            const Slot &s = mSlots[m];
            const uint64_t seen = s.lastSeenUs.load(std::memory_order_acquire);
            if (s.token.load(std::memory_order_relaxed) != 0 && seen != 0 && begin < seen + kSilentClientUs) {
                streaming |= 1u << m;
            }
        }
        wanted = streaming;
        const int32_t pairs = mCable.pairs();
        for (int32_t p = 0; p < pairs; ++p) {
            const int32_t slot = mCableMap[p].load(std::memory_order_relaxed);
            if (slot >= 0) wanted |= 1u << slot;
        }
        if (wanted != activeBits) {
            for (int32_t m = 0; m < kMaxMusicians; ++m) {
                if ((wanted ^ activeBits) & (1u << m)) mMixer.setMusicianActive(m, (wanted >> m) & 1u);
            }
            activeBits = wanted;
        }

        mMixer.processBlock(inputs.data(), mixes.data(), kBlock);
        mRecorder.push(inputs.data(), channels, kBlock);

        for (int32_t p = 0; p < pairs; ++p) {
            const int32_t slot = mCableMap[p].load(std::memory_order_relaxed);
            static const float kSilent[kBlock * 2] = {};
            mCable.push(p, slot >= 0 ? mixes[slot] : kSilent, kBlock);
        }

        mMeterCountToSend = 0;
        if (--meterCountdown <= 0) {
            meterCountdown = kMeterBlocks;
            for (int32_t c = 0; c < channels; ++c) {
                const float peak = mMixer.takeInputPeak(c);
                mMeters[c].store(peak, std::memory_order_relaxed);
                mMeterBytes[c] = encodeMeter(peak);
            }
            for (int32_t m = 0; m < kMaxMusicians; ++m) {
                mMeters[kMaxChannels + m].store(mMixer.takeOutputPeak(m), std::memory_order_relaxed);
            }
            mMeterCountToSend = channels;
        }

        int32_t jobs = 0;
        for (int32_t m = 0; m < kMaxMusicians; ++m) {
            if (streaming & (1u << m)) mJobs[jobs++] = m;
        }
        mPool->run(&MonitorServer::encodeJob, this, jobs);
        mSequence++;

        const double ms = static_cast<double>(monotonicMicros() - begin) * 0.001;
        const float load = mLoad.load(std::memory_order_relaxed);
        mLoad.store(load + 0.005f * (static_cast<float>(100.0 * ms / kBudgetMs) - load), std::memory_order_relaxed);
        if (ms > mWorstMs.load(std::memory_order_relaxed)) mWorstMs.store(static_cast<float>(ms), std::memory_order_relaxed);
        if (ms > kBudgetMs) mLateBlocks.fetch_add(1, std::memory_order_relaxed);
        mBlocks.fetch_add(1, std::memory_order_relaxed);
        mActive.store(jobs, std::memory_order_relaxed);
    }
}

// ------------------------------------------------------------------ telemetría

ServerStats MonitorServer::stats() {
    ServerStats s;
    s.running = isRunning();
    {
        std::lock_guard<std::mutex> guard(mControl);
        if (mSource) s.source = mSource->status();
    }
    s.loadPercent = mLoad.load(std::memory_order_relaxed);
    s.worstBlockMs = mWorstMs.exchange(0.0f, std::memory_order_relaxed);
    s.lateBlocks = mLateBlocks.load(std::memory_order_relaxed);
    s.blocks = mBlocks.load(std::memory_order_relaxed);
    s.activeMusicians = mActive.load(std::memory_order_relaxed);
    s.cablePairs = mCable.pairs();
    s.cableLatencyMs = mCable.latencyMs();
    s.cableUnderruns = mCable.underruns();
    s.recording = mRecorder.isRecording();
    s.recordedSeconds = mRecorder.seconds();
    s.recordDropped = mRecorder.droppedBlocks();
    s.recordDiskError = mRecorder.diskError();
    return s;
}

MusicianLink MonitorServer::link(int32_t slot) const {
    MusicianLink l;
    if (slot < 0 || slot >= kMaxMusicians) return l;
    const Slot &s = mSlots[slot];
    const uint64_t seen = s.lastSeenUs.load(std::memory_order_acquire);
    if (seen == 0) return l;
    const uint64_t now = monotonicMicros();
    l.msSinceSeen = static_cast<int32_t>((now > seen ? now - seen : 0) / 1000);
    l.connected = l.msSinceSeen < static_cast<int32_t>(kSilentClientUs / 1000);
    l.address = unpackAddress(s.address.load(std::memory_order_acquire)).ipText();
    l.framesPlayed = s.played.load(std::memory_order_relaxed);
    l.framesLost = s.lost.load(std::memory_order_relaxed);
    l.framesRecovered = s.recovered.load(std::memory_order_relaxed);
    l.dropouts = s.dropouts.load(std::memory_order_relaxed);
    l.bufferMs = s.buffer.load(std::memory_order_relaxed) * 0.1;
    l.jitterMs = s.jitter.load(std::memory_order_relaxed) * 0.1;
    l.outputLatencyMs = s.latency.load(std::memory_order_relaxed) * 0.1;
    l.rttMs = s.rtt.load(std::memory_order_relaxed) * 0.1;
    l.deviceGlitches = s.glitches.load(std::memory_order_relaxed);
    return l;
}

void MonitorServer::readMeters(float *out) const {
    for (size_t i = 0; i < mMeters.size(); ++i) out[i] = mMeters[i].load(std::memory_order_relaxed);
}

} // namespace monitoreo
