#include "../platform/AudioBackend.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <thread>
#include <vector>

namespace {

struct LoopbackState {
    std::atomic<bool> triggerPulse{false};
    std::atomic<int64_t> pulseSentUs{0};
    std::atomic<bool> waitingEcho{false};
    std::atomic<double> lastMeasuredMs{-1.0};
    std::atomic<int32_t> pulseSamplesLeft{0};
    std::atomic<int32_t> outSampleRate{48000};
    double threshold = 0.08;
};

int64_t nowMicros() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
                   std::chrono::steady_clock::now().time_since_epoch())
            .count();
}

void onOut(void *userData, float *out, int32_t numFrames, int32_t channels) {
    auto *st = static_cast<LoopbackState *>(userData);
    if (!st || !out) return;

    if (st->triggerPulse.exchange(false, std::memory_order_acq_rel)) {
        const int32_t sr = st->outSampleRate.load(std::memory_order_relaxed);
        st->pulseSamplesLeft.store(std::max(16, sr / 500), std::memory_order_relaxed); // pulso corto 2 ms
        st->pulseSentUs.store(nowMicros(), std::memory_order_release);
        st->waitingEcho.store(true, std::memory_order_release);
    }

    int32_t left = st->pulseSamplesLeft.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < numFrames; ++i) {
        float s = 0.0f;
        if (left > 0) {
            s = (left % 2 == 0 ? 0.7f : -0.7f);
            left--;
        }
        for (int32_t ch = 0; ch < channels; ++ch) {
            out[i * channels + ch] = s;
        }
    }
    st->pulseSamplesLeft.store(left, std::memory_order_relaxed);
}

void onIn(void *userData, const float *in, int32_t numFrames, int32_t channels) {
    auto *st = static_cast<LoopbackState *>(userData);
    if (!st || !in || !st->waitingEcho.load(std::memory_order_acquire)) return;

    const int64_t sentUs = st->pulseSentUs.load(std::memory_order_acquire);
    const int64_t now = nowMicros();
    if (now - sentUs < 2000) return; // ignorar primer 2 ms de rebote inmediato

    for (int32_t i = 0; i < numFrames; ++i) {
        float peak = 0.0f;
        for (int32_t ch = 0; ch < channels; ++ch) {
            peak = std::max(peak, std::fabs(in[i * channels + ch]));
        }
        if (peak >= st->threshold) {
            const double ms = static_cast<double>(now - sentUs) * 0.001;
            st->lastMeasuredMs.store(ms, std::memory_order_release);
            st->waitingEcho.store(false, std::memory_order_release);
            break;
        }
    }
}

void onDisc(void * /*userData*/, int32_t code) {
    std::fprintf(stderr, "Dispositivo desconectado (%d)\n", code);
}

} // namespace

int main(int argc, char **argv) {
    bool listOnly = false;
    int pulses = 8;
    double threshold = 0.08;
    std::string outId, inId;

    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--list") == 0) {
            listOnly = true;
        } else if (std::strcmp(argv[i], "--pulses") == 0 && i + 1 < argc) {
            pulses = std::max(1, std::atoi(argv[++i]));
        } else if (std::strcmp(argv[i], "--threshold") == 0 && i + 1 < argc) {
            threshold = std::atof(argv[++i]);
        } else if (std::strcmp(argv[i], "--out") == 0 && i + 1 < argc) {
            outId = argv[++i];
        } else if (std::strcmp(argv[i], "--in") == 0 && i + 1 < argc) {
            inId = argv[++i];
        }
    }

    auto outBackend = monitoreo::createPlatformAudioBackend();
    auto inBackend = monitoreo::createPlatformAudioBackend();

    if (listOnly) {
        std::printf("=== SALIDAS WASAPI ===\n");
        for (const auto &d : outBackend->listOutputDevices()) {
            std::printf("  %s\"%s\" (canales: %d..%d, sr max: %d Hz)\n",
                        d.isDefault ? "[DEFAULT] " : "", d.name.c_str(),
                        d.minChannels, d.maxChannels, d.nativeSampleRate);
        }
        std::printf("\n=== ENTRADAS (CAPTURA) WASAPI ===\n");
        for (const auto &d : inBackend->listInputDevices()) {
            std::printf("  %s\"%s\" (canales: %d..%d, sr max: %d Hz)\n",
                        d.isDefault ? "[DEFAULT] " : "", d.name.c_str(),
                        d.minChannels, d.maxChannels, d.nativeSampleRate);
        }
        return 0;
    }

    LoopbackState st;
    st.threshold = threshold;

    monitoreo::BackendConfig outCfg{};
    outCfg.deviceId = outId;
    outCfg.preferredChannels = 2;
    monitoreo::BackendConfig inCfg{};
    inCfg.deviceId = inId;
    inCfg.preferredChannels = 1;

    if (outBackend->openOutput(outCfg, onOut, onDisc, &st) != monitoreo::kBackendOk) {
        std::fprintf(stderr, "No se pudo abrir la salida WASAPI.\n");
        return 1;
    }
    if (inBackend->openCapture(inCfg, onIn, onDisc, &st) != monitoreo::kBackendOk) {
        std::fprintf(stderr, "No se pudo abrir la entrada (microfono) WASAPI.\n");
        return 1;
    }

    const auto om = outBackend->metrics();
    st.outSampleRate.store(om.sampleRate > 0 ? om.sampleRate : 48000, std::memory_order_relaxed);
    outBackend->start();
    inBackend->start();

    std::printf("Midiento latencia extremo a extremo (%d pulsos, umbral %.2f)...\n", pulses, threshold);
    std::printf("Acerque el microfono al audifono o conecte un cable de loopback.\n\n");

    std::vector<double> readings;
    for (int p = 1; p <= pulses; ++p) {
        st.lastMeasuredMs.store(-1.0, std::memory_order_release);
        st.triggerPulse.store(true, std::memory_order_release);
        std::this_thread::sleep_for(std::chrono::milliseconds(600));
        const double ms = st.lastMeasuredMs.load(std::memory_order_acquire);
        if (ms > 0.0) {
            readings.push_back(ms);
            std::printf("  Pulso %d/%d: %.2f ms\n", p, pulses, ms);
        } else {
            std::printf("  Pulso %d/%d: no detectado (sube volumen o baja --threshold)\n", p, pulses);
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(400));
    }

    outBackend->close();
    inBackend->close();

    if (readings.empty()) {
        std::printf("\nSin lecturas validas.\n");
        return 2;
    }

    std::sort(readings.begin(), readings.end());
    const double median = readings[readings.size() / 2];
    const bool pass = median <= 30.0;
    std::printf("\nMediana: %.2f ms | Min: %.2f ms | Max: %.2f ms (%zu/%d detectados)\n",
                median, readings.front(), readings.back(), readings.size(), pulses);
    std::printf("Veredicto Fase 0.3: %s (meta: <= 30.0 ms)\n", pass ? "APRUEBA" : "NO APRUEBA");
    return pass ? 0 : 2;
}
