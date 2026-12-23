#pragma once

#include "Dsp.h"

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <vector>

namespace monitoreo {

/**
 * Mezclador de monitores con la optimización clave de MonitoreoSC (PLAN §3.1):
 *  - Procesa la tira del técnico UNA sola vez por canal y todos la reciben.
 *  - Solo recalcula la tira para el músico que la haya cambiado en ese canal.
 *  - Reverb y delay son compartidos; cada músico decide cuánto retorno escucha.
 *
 * Hilos: los `set*` se llaman desde cualquier hilo de control y dejan el cambio pendiente.
 * processBlock() los recoge con try_lock, así que el hilo de audio nunca espera, y no
 * reserva memoria. Las ganancias se suavizan (~6 ms) para que mover, silenciar o hacer
 * solo no produzca chasquidos.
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

    struct ChannelParams {
        float trim = 1.0f;
        float reverbSend = 0.0f;
        float delaySend = 0.0f;
    };

    struct MasterParams {
        float gain = 1.0f;
        float lowGainDb = 0.0f;
        float midGainDb = 0.0f;
        float highGainDb = 0.0f;
        bool compOn = false;
        /** "Mejorar sonido": realce suave de graves y brillo con compresión ligera. */
        bool enhance = false;
        float limiterCeilingDb = -1.0f;
        float reverbReturn = 1.0f;
        float delayReturn = 1.0f;
    };

    struct FxParams {
        float reverbDecay = 1.8f;
        float reverbDamping = 0.4f;
        float reverbPreDelayMs = 12.0f;
        float delayMs = 350.0f;
        float delayFeedback = 0.3f;
        float delayTone = 0.4f;
    };

    MonitorMixer();

    /** Reinicia todo. No llamar mientras otro hilo esté en processBlock(). */
    void configure(int32_t sampleRate, int32_t channels, int32_t musicians,
                   bool sharedDspEnabled, bool customDspForAll);

    void setSend(int32_t musician, int32_t channel, const SendParams &params);
    /** Reemplaza de una vez los envíos de un músico: el cambio entra completo en un bloque. */
    void setSends(int32_t musician, const SendParams *params, int32_t count);
    SendParams getSend(int32_t musician, int32_t channel) const;

    void setChannel(int32_t channel, const ChannelParams &params);
    void setSharedStrip(int32_t channel, const StripParams &params);
    /** Ajustes de la tira propia; solo suena si el envío tiene `customDsp`. */
    void setCustomStrip(int32_t musician, int32_t channel, const StripParams &params);
    void setMaster(int32_t musician, const MasterParams &params);
    void setFx(const FxParams &params);
    /** Un músico inactivo no gasta CPU y su salida queda en silencio. */
    void setMusicianActive(int32_t musician, bool active);

    /**
     * `inputs`: arreglo de `channelCount()` punteros a buffers mono de `frames` muestras.
     * `outputs`: arreglo de `musicianCount()` punteros a buffers estéreo intercalados (2 * frames).
     */
    void processBlock(const float *const *inputs, float *const *outputs, int32_t frames);

    float outputPeak(int32_t musician) const;
    /** Pico de entrada desde la última lectura; leerlo lo reinicia. */
    float takeInputPeak(int32_t channel);
    float takeOutputPeak(int32_t musician);
    int32_t channelCount() const { return mChannels; }
    int32_t musicianCount() const { return mMusicians; }

private:

    /** Parámetros compartidos entre hilos; siempre bajo mLock. */
    struct Pending {
        std::vector<SendParams> sends;       // [kMaxMusicians * kMaxChannels]
        std::vector<StripParams> custom;     // [kMaxMusicians * kMaxChannels]
        std::array<StripParams, kMaxChannels> strips{};
        std::array<ChannelParams, kMaxChannels> channels{};
        std::array<MasterParams, kMaxMusicians> masters{};
        FxParams fx{};
        std::array<bool, kMaxMusicians> active{};
        std::array<uint32_t, kMaxMusicians> customDirty{};
        uint32_t stripDirty = 0;
        uint32_t sendDirty = 0;
        uint32_t masterDirty = 0;
        bool fxDirty = false;
    };

    struct MasterStrip {
        std::array<StereoBiquad, 4> eq;
        ChannelCompressor comp;
        EarLimiter limiter;
        float gain = 1.0f, targetGain = 1.0f;
        float reverb = 1.0f, targetReverb = 1.0f;
        float delay = 1.0f, targetDelay = 1.0f;
        bool anySolo = false;
        bool active = true;
        bool wasActive = true;
    };

    void applyPending();
    void configureMaster(int32_t musician, const MasterParams &p);
    void updateSendTargets(int32_t musician);
    static size_t index(int32_t musician, int32_t channel) {
        return static_cast<size_t>(musician) * kMaxChannels + static_cast<size_t>(channel);
    }

    int32_t mSampleRate = 48000;
    int32_t mChannels = 16;
    int32_t mMusicians = 4;

    mutable std::mutex mLock;
    Pending mPending;
    std::atomic<bool> mDirty{false};

    // Estado exclusivo del hilo de audio.
    std::vector<ChannelDspStrip> mSharedDsp;
    std::vector<ChannelDspStrip> mCustomDsp;
    std::vector<SendParams> mSends;
    std::vector<float> mGainL, mGainR, mTargetL, mTargetR; // [kMaxMusicians * kMaxChannels]
    std::array<ChannelParams, kMaxChannels> mChannelParams{};
    std::array<MasterStrip, kMaxMusicians> mMaster{};
    Reverb mReverb;
    StereoDelay mDelay;
    int32_t mFxTailBlocks = 0;
    bool mSnapGains = true;

    std::vector<float> mProcessedShared; // [kMaxChannels * kMaxBlockFrames]
    std::vector<float> mTrimmed;         // [kMaxChannels * kMaxBlockFrames]
    std::vector<float> mCustomScratch;
    std::vector<float> mFxIn;
    std::vector<float> mReverbOut, mDelayOut;

    std::array<std::atomic<float>, kMaxMusicians> mPeaks{};
    std::array<std::atomic<float>, kMaxMusicians> mHeldPeaks{};
    std::array<std::atomic<float>, kMaxChannels> mInputPeaks{};
};

} // namespace monitoreo
