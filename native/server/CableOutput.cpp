#include "CableOutput.h"

#include "../platform/Log.h"

#include <algorithm>
#include <cstring>

namespace monitoreo {

namespace {
constexpr int32_t kMaxRender = 4096;
}

CableOutput::CableOutput() : mScratch(static_cast<size_t>(kMaxRender) * 2, 0.0f) {
    for (auto &f : mFollowers) f = std::make_unique<ClockFollower>(24000);
}

void CableOutput::prepare(int32_t channels, int32_t sampleRate, int64_t targetFrames) {
    mTargetFrames = targetFrames;
    for (auto &f : mFollowers) f->configure(48000, sampleRate, targetFrames);
    mPairs.store(std::clamp(channels / 2, 0, kMaxPairs), std::memory_order_release);
}

int32_t CableOutput::open(const std::string &deviceId, int32_t bufferFrames, bool exclusive, int32_t inputBlock) {
    close();
    mBackend = createPlatformAudioBackend();
    if (!mBackend) return kBackendErrorUnavailable;

    int32_t channels = 2;
    for (const auto &d : mBackend->listOutputDevices()) {
        if (d.id == deviceId || (deviceId.empty() && d.isDefault)) channels = std::max(2, d.maxChannels);
    }
    BackendConfig cfg;
    cfg.deviceId = deviceId;
    cfg.preferredBufferFrames = bufferFrames;
    cfg.preferredChannels = std::min(channels, kMaxPairs * 2);
    cfg.exclusiveMode = exclusive;
    cfg.strictDevice = !deviceId.empty();
    const int32_t res = mBackend->openOutput(cfg, &CableOutput::renderStatic, &CableOutput::lostStatic, this);
    if (res != kBackendOk) {
        mBackend.reset();
        return res;
    }
    const BackendStreamMetrics m = mBackend->metrics();
    // Debe caber la ráfaga más grande de cada lado más un bloque de mezcla de margen.
    const int64_t target = std::max<int64_t>(inputBlock, 120) +
                           static_cast<int64_t>(m.framesPerBurst) * 48000 / std::max(1, m.sampleRate) + 120;
    mDeviceMs = m.latencyMillis > 0.0 ? m.latencyMillis : 0.0;
    prepare(m.channelCount, m.sampleRate, target);
    if (mBackend->start() != kBackendOk) {
        close();
        return kBackendErrorInternal;
    }
    return kBackendOk;
}

void CableOutput::attachExternal(int32_t channels, int32_t sampleRate, int32_t blockFrames) {
    close();
    const int64_t block48 = static_cast<int64_t>(blockFrames) * 48000 / std::max(1, sampleRate);
    mDeviceMs = 0.0;
    prepare(channels, sampleRate, block48 * 2 + 120);
}

void CableOutput::close() {
    mPairs.store(0, std::memory_order_release);
    if (mBackend) {
        mBackend->stop();
        mBackend->close();
        mBackend.reset();
    }
}

void CableOutput::push(int32_t pair, const float *stereo, int32_t frames) {
    if (pair < 0 || pair >= pairs()) return;
    mFollowers[pair]->push(stereo, frames);
}

void CableOutput::render(float *out, int32_t frames, int32_t channels) {
    const int32_t count = std::min(pairs(), channels / 2);
    for (int32_t start = 0; start < frames; start += kMaxRender) {
        const int32_t n = std::min(kMaxRender, frames - start);
        float *dst = out + static_cast<size_t>(start) * static_cast<size_t>(channels);
        std::memset(dst, 0, sizeof(float) * static_cast<size_t>(n) * static_cast<size_t>(channels));
        for (int32_t p = 0; p < count; ++p) {
            mFollowers[p]->pull(mScratch.data(), n, 2);
            for (int32_t i = 0; i < n; ++i) {
                dst[i * channels + p * 2] = mScratch[i * 2];
                dst[i * channels + p * 2 + 1] = mScratch[i * 2 + 1];
            }
        }
    }
}

double CableOutput::latencyMs() const {
    return isOpen() ? static_cast<double>(mTargetFrames) / 48.0 + mDeviceMs : 0.0;
}

int64_t CableOutput::underruns() const {
    int64_t total = 0;
    for (int32_t p = 0; p < pairs(); ++p) total += mFollowers[p]->stats().underruns;
    return total;
}

void CableOutput::renderStatic(void *user, float *out, int32_t frames, int32_t channels) {
    static_cast<CableOutput *>(user)->render(out, frames, channels);
}

void CableOutput::lostStatic(void *user, int32_t error) {
    LOGE("Salida por cable desconectada (%d)", error);
    static_cast<CableOutput *>(user)->mPairs.store(0, std::memory_order_release);
}

} // namespace monitoreo
