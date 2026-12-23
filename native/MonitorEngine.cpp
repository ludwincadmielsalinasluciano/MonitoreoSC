#include "MonitorEngine.h"

#include "core/MonitorMixer.h"
#include "core/OpusCodec.h"
#include "platform/Log.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace monitoreo {

namespace {
constexpr double kTwoPi = 6.28318530717958647692;
constexpr int32_t kBlockFrames = 128; // 2.667 ms @ 48 kHz
constexpr int32_t kOpusFrame = OpusCodec::kFrameSamples2_5ms; // 120 frames = 2.5 ms @ 48 kHz
constexpr double kBlockBudgetMs = (static_cast<double>(kBlockFrames) * 1000.0) / 48000.0;
} // namespace

MonitorEngine::MonitorEngine() : mBackend(createPlatformAudioBackend()) {}

MonitorEngine::~MonitorEngine() {
    closeTestOutput();
}

std::vector<AudioDeviceInfo> MonitorEngine::listOutputDevices() {
    if (!mBackend) return {};
    return mBackend->listOutputDevices();
}

std::vector<AudioDeviceInfo> MonitorEngine::listInputDevices() {
    if (!mBackend) return {};
    return mBackend->listInputDevices();
}

int32_t MonitorEngine::openTestOutput(const std::string &deviceId,
                                      int32_t preferredBufferFrames,
                                      bool exclusiveMode) {
    if (!mBackend) return kBackendErrorUnavailable;
    closeTestOutput();

    BackendConfig cfg;
    cfg.deviceId = deviceId;
    cfg.preferredBufferFrames = preferredBufferFrames;
    cfg.preferredChannels = 2;
    cfg.exclusiveMode = exclusiveMode;

    mCallbackCount.store(0, std::memory_order_relaxed);
    mPhase = 0.0;
    mToneGain = 0.0f;

    int32_t res = mBackend->openOutput(cfg, &MonitorEngine::renderStatic,
                                       &MonitorEngine::disconnectStatic, this);
    if (res != kBackendOk) return res;

    const auto m = mBackend->metrics();
    mSampleRate.store(m.sampleRate > 0 ? m.sampleRate : 48000, std::memory_order_relaxed);
    return mBackend->start();
}

void MonitorEngine::closeTestOutput() {
    mToneEnabled.store(false, std::memory_order_relaxed);
    if (mBackend && mBackend->isOpen()) {
        mBackend->stop();
        mBackend->close();
    }
}

void MonitorEngine::setTestToneEnabled(bool enabled) {
    mToneEnabled.store(enabled, std::memory_order_relaxed);
}

BackendStreamMetrics MonitorEngine::outputMetrics() const {
    if (!mBackend) return {};
    return mBackend->metrics();
}

void MonitorEngine::renderStatic(void *userData, float *out, int32_t numFrames, int32_t channels) {
    auto *self = static_cast<MonitorEngine *>(userData);
    if (self) self->render(out, numFrames, channels);
}

void MonitorEngine::disconnectStatic(void * /*userData*/, int32_t errorCode) {
    LOGI("MonitorEngine: flujo de salida desconectado (%d)", errorCode);
}

void MonitorEngine::render(float *out, int32_t numFrames, int32_t channels) {
    if (!out || numFrames <= 0 || channels <= 0) return;
    mCallbackCount.fetch_add(1, std::memory_order_relaxed);

    const float target = mToneEnabled.load(std::memory_order_relaxed) ? 0.18f : 0.0f;
    const int32_t sr = mSampleRate.load(std::memory_order_relaxed);
    const double step = kTwoPi * 440.0 / static_cast<double>(sr > 0 ? sr : 48000);
    const float ramp = 1.0f / std::max(1.0f, static_cast<float>(sr) * 0.005f); // 5 ms

    for (int32_t i = 0; i < numFrames; ++i) {
        if (mToneGain < target) {
            mToneGain = std::min(target, mToneGain + ramp);
        } else if (mToneGain > target) {
            mToneGain = std::max(target, mToneGain - ramp);
        }

        const float sample = mToneGain > 1e-6f ? static_cast<float>(std::sin(mPhase)) * mToneGain : 0.0f;
        mPhase += step;
        if (mPhase >= kTwoPi) mPhase -= kTwoPi;

        for (int32_t ch = 0; ch < channels; ++ch) {
            out[i * channels + ch] = (ch < 2) ? sample : 0.0f;
        }
    }
}

CpuBenchResult MonitorEngine::runCpuBenchmark(int32_t channels, int32_t musicians,
                                              int32_t durationMs, int32_t mode,
                                              int32_t bitrateBps, int32_t complexity) {
    CpuBenchResult res;
    res.channels = std::clamp(channels, 1, MonitorMixer::kMaxChannels);
    res.musicians = std::clamp(musicians, 1, MonitorMixer::kMaxMusicians);
    res.mode = std::clamp(mode, 0, 2);

    const int32_t sampleRate = 48000;
    const int32_t totalBlocks = std::max(10, static_cast<int32_t>(
            (static_cast<int64_t>(durationMs) * sampleRate) / (1000LL * kBlockFrames)));
    res.totalBlocks = totalBlocks;

    MonitorMixer mixer;
    const bool sharedDsp = (res.mode >= 1);
    const bool customAll = (res.mode == 2);
    mixer.configure(sampleRate, res.channels, res.musicians, sharedDsp, customAll);

    // Entradas sintéticas realistas (distintas frecuencias armónicas para ejercitar filtros/compresor/Opus).
    std::vector<std::vector<float>> inBuffers(res.channels, std::vector<float>(kBlockFrames, 0.0f));
    std::vector<const float *> inPtrs(res.channels, nullptr);
    for (int32_t ch = 0; ch < res.channels; ++ch) {
        const float freq = 90.0f + static_cast<float>(ch) * 67.0f;
        for (int32_t i = 0; i < kBlockFrames; ++i) {
            const float t = static_cast<float>(i) / static_cast<float>(sampleRate);
            inBuffers[ch][i] = 0.25f * std::sin(static_cast<float>(kTwoPi) * freq * t) +
                               0.10f * std::sin(static_cast<float>(kTwoPi) * freq * 2.5f * t);
        }
        inPtrs[ch] = inBuffers[ch].data();
    }

    std::vector<std::vector<float>> outBuffers(res.musicians, std::vector<float>(kBlockFrames * 2, 0.0f));
    std::vector<float *> outPtrs(res.musicians, nullptr);
    for (int32_t m = 0; m < res.musicians; ++m) outPtrs[m] = outBuffers[m].data();

    const bool useOpus = (res.mode >= 1);
    std::vector<std::unique_ptr<OpusCodec>> encoders;
    std::vector<std::vector<float>> opusFifo;
    std::vector<int32_t> opusFill;
    std::vector<uint8_t> encodedBuf(OpusCodec::kMaxPacketBytes, 0);

    if (useOpus) {
        encoders.reserve(res.musicians);
        opusFifo.assign(res.musicians, std::vector<float>((kOpusFrame + kBlockFrames) * 2, 0.0f));
        opusFill.assign(res.musicians, 0);
        for (int32_t m = 0; m < res.musicians; ++m) {
            auto enc = std::make_unique<OpusCodec>();
            enc->initEncoder(sampleRate, 2, bitrateBps, complexity);
            encoders.push_back(std::move(enc));
        }
    }

    // Calentamiento breve para estabilizar cachés y estado de filtros/Opus.
    for (int32_t w = 0; w < 8; ++w) {
        mixer.processBlock(inPtrs.data(), outPtrs.data(), kBlockFrames);
    }

    std::vector<double> blockTimesMs;
    blockTimesMs.reserve(totalBlocks);
    double sumMs = 0.0;
    double maxMs = 0.0;
    int32_t overruns = 0;
    int64_t totalEncodedBytes = 0;
    int64_t totalEncodedFrames = 0;

    for (int32_t b = 0; b < totalBlocks; ++b) {
        const auto t0 = std::chrono::steady_clock::now();

        mixer.processBlock(inPtrs.data(), outPtrs.data(), kBlockFrames);

        if (useOpus) {
            for (int32_t m = 0; m < res.musicians; ++m) {
                float *fifo = opusFifo[m].data();
                const int32_t f = opusFill[m];
                std::memcpy(fifo + static_cast<size_t>(f) * 2, outPtrs[m],
                            sizeof(float) * static_cast<size_t>(kBlockFrames) * 2);
                int32_t avail = f + kBlockFrames;
                while (avail >= kOpusFrame) {
                    const int32_t bytes = encoders[m]->encode(fifo, kOpusFrame,
                                                              encodedBuf.data(),
                                                              static_cast<int32_t>(encodedBuf.size()));
                    if (bytes > 0) {
                        totalEncodedBytes += bytes;
                        totalEncodedFrames++;
                    }
                    avail -= kOpusFrame;
                    if (avail > 0) {
                        std::memmove(fifo, fifo + static_cast<size_t>(kOpusFrame) * 2,
                                     sizeof(float) * static_cast<size_t>(avail) * 2);
                    }
                }
                opusFill[m] = avail;
            }
        }

        const auto t1 = std::chrono::steady_clock::now();
        const double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        blockTimesMs.push_back(ms);
        sumMs += ms;
        if (ms > maxMs) maxMs = ms;
        if (ms > kBlockBudgetMs) overruns++;
    }

    const double meanMs = sumMs / static_cast<double>(totalBlocks);
    res.meanCorePercent = (meanMs / kBlockBudgetMs) * 100.0;
    res.maxBlockMs = maxMs;
    res.overruns = overruns;

    std::sort(blockTimesMs.begin(), blockTimesMs.end());
    const size_t idx999 = std::min(blockTimesMs.size() - 1,
                                   static_cast<size_t>(std::floor(0.999 * static_cast<double>(blockTimesMs.size()))));
    res.p999BlockMs = blockTimesMs[idx999];

    if (totalEncodedFrames > 0 && res.musicians > 0) {
        const double secPerMix = (static_cast<double>(totalEncodedFrames) / res.musicians) *
                                 (static_cast<double>(kOpusFrame) / sampleRate);
        const double bytesPerMix = static_cast<double>(totalEncodedBytes) / res.musicians;
        res.opusBitrateKbps = secPerMix > 0.0 ? (bytesPerMix * 8.0 / 1000.0) / secPerMix : 0.0;
    }

    return res;
}

} // namespace monitoreo
