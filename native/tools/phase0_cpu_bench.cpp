#include "../MonitorEngine.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

int main(int argc, char **argv) {
    double seconds = 5.0;
    int32_t complexity = 5;
    int32_t bitrate = 160000;
    bool quick = false;

    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--quick") == 0) {
            quick = true;
            seconds = 1.5;
        } else if (std::strcmp(argv[i], "--seconds") == 0 && i + 1 < argc) {
            seconds = std::atof(argv[++i]);
        } else if (std::strcmp(argv[i], "--complexity") == 0 && i + 1 < argc) {
            complexity = std::atoi(argv[++i]);
        } else if (std::strcmp(argv[i], "--bitrate") == 0 && i + 1 < argc) {
            bitrate = std::atoi(argv[++i]);
        }
    }

    const int32_t durationMs = static_cast<int32_t>(seconds * 1000.0);
    std::printf("MonitoreoSC — Benchmark Fase 0.4 (1 nucleo, bloque 128 @ 48 kHz = 2.667 ms)\n");
    std::printf("Duracion por escenario: %.1f s%s | Opus: %d kbps, complejidad %d, tramas 2.5 ms\n\n",
                seconds, quick ? " (modo rapido)" : "", bitrate / 1000, complexity);

    struct MatrixCase { int32_t ch; int32_t mus; };
    const std::vector<MatrixCase> cases = {
            {8, 4},
            {16, 4}, // Meta oficial Fase 0.4
            {16, 8},
            {32, 8},
            {32, 16},
    };

    std::printf("| Canales x musicos | Solo mezcla | DSP compartido + Opus | Peor caso (DSP propio + Opus) | Overruns (16x4 meta) |\n");
    std::printf("|---|---|---|---|---|\n");

    bool phase04Pass = false;
    double refSharedPct = 0.0;
    int32_t refSharedOverruns = 0;

    for (const auto &c : cases) {
        const auto rMix = monitoreo::MonitorEngine::runCpuBenchmark(c.ch, c.mus, durationMs, 0, bitrate, complexity);
        const auto rShared = monitoreo::MonitorEngine::runCpuBenchmark(c.ch, c.mus, durationMs, 1, bitrate, complexity);
        const auto rCustom = monitoreo::MonitorEngine::runCpuBenchmark(c.ch, c.mus, durationMs, 2, bitrate, complexity);

        std::printf("| %d x %d | %.1f %% (max %.2f ms) | %.1f %% (max %.2f ms, p99.9 %.2f ms) | %.1f %% (max %.2f ms, p99.9 %.2f ms) | %d |\n",
                    c.ch, c.mus,
                    rMix.meanCorePercent, rMix.maxBlockMs,
                    rShared.meanCorePercent, rShared.maxBlockMs, rShared.p999BlockMs,
                    rCustom.meanCorePercent, rCustom.maxBlockMs, rCustom.p999BlockMs,
                    rShared.overruns);
        std::fflush(stdout);

        if (c.ch == 16 && c.mus == 4) {
            refSharedPct = rShared.meanCorePercent;
            refSharedOverruns = rShared.overruns;
            phase04Pass = (rShared.meanCorePercent < 50.0 && rShared.overruns == 0);
        }
    }

    std::printf("\nVeredicto Fase 0.4 (16x4 DSP compartido + Opus): %s (%.1f %% de 1 nucleo, %d cortes > 2.667 ms)\n",
                phase04Pass ? "APRUEBA" : "NO APRUEBA", refSharedPct, refSharedOverruns);
    return phase04Pass ? 0 : 2;
}
