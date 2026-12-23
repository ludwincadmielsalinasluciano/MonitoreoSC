#pragma once

#include "Dsp.h"

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

namespace monitoreo {

/**
 * Mezclador de monitores con optimización clave de MonitoreoSC (PLAN §3.1):
 *  - Procesa Gate + Comp + EQ4 del técnico UNA sola vez por canal.
 *  - Solo recalcula DSP independiente para los músicos que hayan activado override en ese canal.
 *  - Cero asignaciones de memoria y cero mutex dentro de processBlock().
 */
class MonitorMixer {
public:
    static constexpr int32_t kMaxChannels = 32;
    static constexpr int32_t kMaxMusicians = 16;
    static constexpr int32_t kMaxBlockFrames = 512;

    struct SendParams {
        float gain = 0.5f;
        float pan = 0.0f; // -1..+1 potencia constante
        bool mute = false;
        bool solo = false;
        bool customDsp = false;
    };

    MonitorMixer();

    void configure(int32_t sampleRate, int32_t channels, int32_t musicians,
                   bool sharedDspEnabled, bool customDspForAll);

    void setSend(int32_t musician, int32_t channel, const SendParams &params);
    SendParams getSend(int32_t musician, int32_t channel) const;

    /**
     * `inputs`: arreglo de `mChannels` punteros a buffers mono de `frames` muestras.
     * `outputs`: arreglo de `mMusicians` punteros a buffers estéreo intercalados (2 * frames).
     */
    void processBlock(const float *const *inputs, float *const *outputs, int32_t frames);

    float outputPeak(int32_t musician) const;
    int32_t channelCount() const { return mChannels; }
    int32_t musicianCount() const { return mMusicians; }

private:
    int32_t mSampleRate = 48000;
    int32_t mChannels = 16;
    int32_t mMusicians = 4;
    bool mSharedDspEnabled = true;

    std::vector<ChannelDspStrip> mSharedDsp; // [kMaxChannels]
    std::vector<ChannelDspStrip> mCustomDsp; // [kMaxMusicians * kMaxChannels]
    std::vector<SendParams> mSends;          // [kMaxMusicians * kMaxChannels]
    std::vector<float> mProcessedShared;     // [kMaxChannels * kMaxBlockFrames]
    std::vector<float> mCustomScratch;       // [kMaxBlockFrames]
    std::array<std::atomic<float>, kMaxMusicians> mPeaks{};
};

} // namespace monitoreo
