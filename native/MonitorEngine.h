#pragma once

#include "platform/AudioBackend.h"

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace monitoreo {

struct CpuBenchResult {
    int32_t channels = 0;
    int32_t musicians = 0;
    int32_t mode = 0; // 0 = solo mezcla, 1 = DSP compartido + Opus, 2 = DSP custom por músico + Opus
    double meanCorePercent = 0.0;
    double p999BlockMs = 0.0;
    double maxBlockMs = 0.0;
    int32_t overruns = 0;
    int32_t totalBlocks = 0;
    double opusBitrateKbps = 0.0;
};

/**
 * Motor principal de MonitoreoSC (Fase 0: diagnóstico de audio, tono 440 Hz y benchmark CPU+Opus).
 */
class MonitorEngine {
public:
    MonitorEngine();
    ~MonitorEngine();

    std::vector<AudioDeviceInfo> listOutputDevices();
    std::vector<AudioDeviceInfo> listInputDevices();

    int32_t openTestOutput(const std::string &deviceId, int32_t preferredBufferFrames, bool exclusiveMode);
    void closeTestOutput();
    void setTestToneEnabled(bool enabled);
    bool isTestToneEnabled() const { return mToneEnabled.load(std::memory_order_relaxed); }

    BackendStreamMetrics outputMetrics() const;
    int64_t callbackCount() const { return mCallbackCount.load(std::memory_order_relaxed); }

    static CpuBenchResult runCpuBenchmark(int32_t channels, int32_t musicians,
                                          int32_t durationMs, int32_t mode,
                                          int32_t bitrateBps = 160000, int32_t complexity = 5);

private:
    static void renderStatic(void *userData, float *out, int32_t numFrames, int32_t channels);
    static void disconnectStatic(void *userData, int32_t errorCode);
    void render(float *out, int32_t numFrames, int32_t channels);

    std::unique_ptr<AudioBackend> mBackend;
    std::atomic<bool> mToneEnabled{false};
    std::atomic<int64_t> mCallbackCount{0};
    std::atomic<int32_t> mSampleRate{48000};
    double mPhase = 0.0;
    float mToneGain = 0.0f;
};

} // namespace monitoreo
