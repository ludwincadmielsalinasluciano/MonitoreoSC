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
 *  - Cada segundo mide cuánto bajó el colchón respecto a su media. El objetivo es que en el
 *    peor bache recordado todavía sobre `marginFrames`; la diferencia se corrige cambiando la
 *    velocidad como máximo un 0.4 %, que también absorbe la deriva entre los dos relojes.
 *  - Si falta una trama se oculta con el PLC de Opus. Si la red se corta, el sonido baja a
 *    silencio en unos milisegundos y vuelve con una entrada suave.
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

    void writeSlot(int64_t seq, const uint8_t *data, uint16_t bytes, bool pcm, bool recovered);
    bool readSlot(int64_t seq);
    void fetchFrame(float *dst);
    void enterPriming();
    int32_t primeFrames() const;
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

    // --- Hilo de red ---
    int32_t mForeign = 0;
    uint64_t mLastArrivalUs = 0;
    int64_t mLastArrivalSeq = -1;

    // --- Hilo de audio ---
    OpusCodec mDecoder;
    bool mPlaying = false;
    int32_t mSeenEpoch = 0;
    int64_t mPrimeFrom = -1;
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

    double mAheadSum = 0.0;
    int32_t mAheadMin = 0;
    int32_t mAheadCount = 0;
    int32_t mFetches = 0;
    std::vector<float> mDips; // caída máxima de cada segundo
    int32_t mDipCount = 0;
    int32_t mDipPos = 0;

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
