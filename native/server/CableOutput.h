#pragma once

#include "../core/ClockFollower.h"
#include "../platform/AudioBackend.h"

#include <array>
#include <atomic>
#include <memory>
#include <string>
#include <vector>

namespace monitoreo {

/**
 * Modo cable (Plan B de PLAN §2): saca mezclas por las salidas físicas de la interfaz.
 * Cada par estéreo lleva la mezcla de un músico, o ninguna. Un ClockFollower por par absorbe
 * la diferencia entre el reloj de la entrada y el de la salida.
 */
class CableOutput {
public:
    static constexpr int32_t kMaxPairs = 8;

    CableOutput();
    ~CableOutput() { close(); }

    /** Abre una salida WASAPI propia. */
    int32_t open(const std::string &deviceId, int32_t bufferFrames, bool exclusive, int32_t inputBlock);
    /** La salida la mueve el callback del driver ASIO que también captura. */
    void attachExternal(int32_t channels, int32_t sampleRate, int32_t blockFrames);
    void close();

    /** Hilo de mezcla: 48 kHz estéreo. */
    void push(int32_t pair, const float *stereo, int32_t frames);
    /** Callback de salida: escribe todos los pares. */
    void render(float *out, int32_t frames, int32_t channels);

    int32_t pairs() const { return mPairs.load(std::memory_order_relaxed); }
    bool isOpen() const { return mPairs.load(std::memory_order_relaxed) > 0; }
    double latencyMs() const;
    int64_t underruns() const;

private:
    static void renderStatic(void *user, float *out, int32_t frames, int32_t channels);
    static void lostStatic(void *user, int32_t error);
    void prepare(int32_t channels, int32_t sampleRate, int64_t targetFrames);

    std::unique_ptr<AudioBackend> mBackend;
    std::array<std::unique_ptr<ClockFollower>, kMaxPairs> mFollowers;
    std::vector<float> mScratch;
    std::atomic<int32_t> mPairs{0};
    int64_t mTargetFrames = 0;
    double mDeviceMs = 0.0;
};

} // namespace monitoreo
