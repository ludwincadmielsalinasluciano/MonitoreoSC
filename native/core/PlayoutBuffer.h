#pragma once

#include "OpusCodec.h"
#include "PacketProtocol.h"

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

namespace monitoreo {

struct PlayoutTuning {
    /** Tramas de 2.5 ms que deben sobrar en el peor momento observado. */
    float marginFrames = 1.0f;
    /** Cuánto tiempo se recuerda el peor momento antes de volver a arriesgar menos colchón. */
    int32_t holdSeconds = 180;
    /** Rachas de congelaciones de más de 20 ms que deben ocurrir en ese tiempo para recordarlas. */
    int32_t freezesToTrust = 3;
};

struct PlayoutStats {
    int64_t framesPlayed = 0;
    int64_t framesLost = 0;      // ni el paquete ni su copia llegaron
    int64_t framesLate = 0;      // el colchón se vació
    int64_t framesRecovered = 0; // salvadas por la copia N-1
    int64_t dropouts = 0;        // interrupciones audibles (una por racha)
    double bufferMs = 0.0;
    double targetMs = 0.0;
    double jitterMs = 0.0;
    double correctionPpm = 0.0;
    bool playing = false;
};

/**
 * Colchón de reproducción del músico (PLAN §3.3): usa el mínimo que su red permite.
 *
 *  - pushPacket() corre en el hilo de red y render() en el callback de audio, sin bloqueos.
 *  - Cada segundo mide cuánto se atrasó la red respecto a su ritmo normal. El objetivo es que en
 *    el peor bache recordado todavía sobre `marginFrames`; la diferencia se corrige cambiando la
 *    velocidad como máximo un 0.4 %, que también absorbe la deriva entre los dos relojes.
 *  - Una congelación de más de 20 ms ya cortó el sonido: agrandar el colchón solo sirve si se
 *    repite. Dos seguidas lo agrandan mientras dura la mala racha; para que se quede agrandado
 *    hacen falta `freezesToTrust` rachas distintas.
 *  - Si falta una trama se oculta con el PLC de Opus. Si la red se corta, el sonido baja a
 *    silencio en unos milisegundos y vuelve con una entrada suave, en el mismo punto en que
 *    iría si no se hubiera cortado: lo atrasado que llega de golpe no se queda como retraso.
 */
class PlayoutBuffer {
public:
    static constexpr int32_t kFrame = OpusCodec::kFrameSamples2_5ms;
    static constexpr double kFrameMs = 2.5;
    static constexpr int32_t kSlots = 128; // 320 ms
    static constexpr int32_t kMaxPayload = 512;

    PlayoutBuffer();

    /** Llamar antes de arrancar el flujo de audio. */
    void configure(int32_t outputRate, const PlayoutTuning &tuning);
    void setTuning(const PlayoutTuning &tuning);

    /** Hilo de red. */
    void pushPacket(const WirePacketHeader &hdr, const uint8_t *curr, const uint8_t *prev, uint64_t arrivalUs);

    /** Hilo de audio: escribe `frames` muestras en `channels` canales intercalados. */
    void render(float *out, int32_t frames, int32_t channels);

    PlayoutStats stats() const;

private:
    struct Slot {
        std::atomic<int64_t> seq{-1};
        uint16_t bytes = 0;
        bool pcm = false;
        bool recovered = false;
        std::array<uint8_t, kMaxPayload> data{};
    };

    static constexpr int32_t kTaps = 16;
    static constexpr int32_t kHalf = kTaps / 2;
    static constexpr int32_t kPhases = 256;
    static constexpr int32_t kInCapacity = kFrame * 4 + kTaps * 2;
    static constexpr int32_t kWindowFetches = 400; // 1 s
    static constexpr int32_t kMaxHoldSeconds = 900;
    static constexpr int32_t kMaxConcealRun = 8; // 20 ms; más que eso es un corte, no variación
    static constexpr float kFreezeDip = 8.0f;    // 20 ms: hasta aquí es la variación normal de un WiFi
    static constexpr float kUselessDip = 40.0f;  // 100 ms: ningún colchón razonable lo cubre
    static constexpr int32_t kMaxFreezes = 64;   // las más recientes
    static constexpr int32_t kStormSeconds = 10; // dos congelaciones en este tiempo ya son mala racha
    static constexpr int32_t kStormFreezes = 2;
    static constexpr float kStartDip = 6.0f;     // bache que se supone mientras no se conoce la red
    static constexpr int32_t kStartWindows = 30;
    static constexpr int32_t kListenFetches = 40;     // 100 ms de red estable antes de sonar
    static constexpr int32_t kMaxListenFetches = 160; // 400 ms: si nunca se estabiliza, se suena igual

    void writeSlot(int64_t seq, const uint8_t *data, uint16_t bytes, bool pcm, bool recovered);
    bool hasSlot(int64_t seq) const;
    bool readSlot(int64_t seq);
    void fetchFrame(float *dst);
    void enterPriming();
    void forgetNetwork();
    bool readyToPlay(int64_t highest);
    void watchFreeze(double level);
    float repeatedFreeze(int32_t seconds, int32_t times, int32_t episodeSeconds) const;
    void updateWorst();
    double targetFrames() const;
    void decodeCurrent(float *dst);
    void conceal(float *dst);
    void closeWindow();

    // --- Compartido entre hilos ---
    std::array<Slot, kSlots> mSlots{};
    std::atomic<int64_t> mHighest{-1};
    std::atomic<int32_t> mEpoch{0};
    std::atomic<float> mJitterMs{0.0f};
    std::atomic<float> mMargin{1.0f};
    std::atomic<int32_t> mHoldSeconds{180};
    std::atomic<int32_t> mFreezesToTrust{3};

    // --- Hilo de red ---
    int32_t mForeign = 0;
    uint64_t mLastArrivalUs = 0;
    int64_t mLastArrivalSeq = -1;

    // --- Hilo de audio ---
    OpusCodec mDecoder;
    bool mPlaying = false;
    int32_t mSeenEpoch = 0;
    int64_t mNext = 0;
    int32_t mRun = 0;
    bool mLastPcm = false;
    bool mBlendNext = false;
    float mGain = 0.0f;
    float mGainTarget = 0.0f;
    std::array<uint8_t, kMaxPayload> mPayload{};
    int32_t mPayloadBytes = 0;
    bool mPayloadPcm = false;
    bool mPayloadRecovered = false;
    std::array<float, kFrame * 2> mLast{};
    std::array<float, kFrame * 2> mBlend{};

    // El reloj avanza uno por trama pedida, suene o no. La última trama recibida menos el reloj es
    // el nivel de la red: no cambia aunque el sonido espere o salte, así que mide solo a la red.
    int64_t mClock = 0;
    double mLevel = 0.0; // nivel normal
    bool mLevelKnown = false;
    double mLevelSum = 0.0;
    double mLevelMin = 0.0;
    int32_t mLevelCount = 0;
    double mAheadSum = 0.0; // tramas en espera mientras suena
    int32_t mAheadCount = 0;
    int32_t mFetches = 0;
    std::vector<float> mDips; // variación normal: atraso máximo de cada segundo sin congelaciones
    int32_t mDipCount = 0;
    int32_t mDipPos = 0;
    int32_t mWindows = 0;
    struct Freeze {
        int64_t at = 0; // mClock
        float depth = 0.0f;
    };
    std::array<Freeze, kMaxFreezes> mFreezes{};
    int32_t mFreezeCount = 0;
    int32_t mFreezePos = 0;
    float mFreezeDepth = 0.0f; // la que está ocurriendo; 0 = ninguna
    bool mFrozeInWindow = false;
    float mWorst = kStartDip; // bache que cubre el colchón

    // Escucha antes de sonar.
    int64_t mHeardLast = -1;
    int32_t mHeard = 0;   // tramas seguidas con la red estable
    int32_t mWaited = 0;  // desde que empezó a llegar algo
    int32_t mSilent = 0;  // desde que se cortó
    double mHeardSum = 0.0;
    double mHeardMin = 0.0;
    double mHeardMax = 0.0;

    double mBaseRatio = 1.0;
    double mCorrection = 0.0;
    double mCorrectionTarget = 0.0;
    std::vector<float> mSinc; // [(kPhases + 1) * kTaps]
    std::vector<float> mIn;   // estéreo intercalado
    int32_t mInCount = 0;
    double mInPos = 0.0;

    // --- Telemetría ---
    std::atomic<int64_t> mPlayed{0}, mLost{0}, mLate{0}, mRecovered{0}, mDropouts{0};
    std::atomic<float> mBufferMs{0.0f}, mTargetMs{0.0f}, mPpm{0.0f};
    std::atomic<bool> mPlayingFlag{false};
};

} // namespace monitoreo
