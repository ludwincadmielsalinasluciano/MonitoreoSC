#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>

namespace monitoreo {

/** Filtro biquad estéreo Direct Form II Transposed (portado de MultitrackApp MixDsp.h). */
struct StereoBiquad {
    float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
    float a1 = 0.0f, a2 = 0.0f;
    float z1L = 0.0f, z2L = 0.0f;
    float z1R = 0.0f, z2R = 0.0f;
    bool bypass = true;

    void reset() { z1L = z2L = z1R = z2R = 0.0f; }

    /** Cambia los coeficientes conservando el estado, para mover el EQ sin chasquidos. */
    void setCoefficientsFrom(const StereoBiquad &o) {
        if (bypass && !o.bypass) reset();
        b0 = o.b0;
        b1 = o.b1;
        b2 = o.b2;
        a1 = o.a1;
        a2 = o.a2;
        bypass = o.bypass;
    }

    inline void process(float &left, float &right) {
        if (bypass) return;
        const float outL = b0 * left + z1L;
        z1L = b1 * left - a1 * outL + z2L;
        z2L = b2 * left - a2 * outL;

        const float outR = b0 * right + z1R;
        z1R = b1 * right - a1 * outR + z2R;
        z2R = b2 * right - a2 * outR;

        left = outL;
        right = outR;
    }

    inline float processMono(float x) {
        if (bypass) return x;
        const float y = b0 * x + z1L;
        z1L = b1 * x - a1 * y + z2L;
        z2L = b2 * x - a2 * y;
        return y;
    }

    void processMonoBlock(float *x, int32_t frames) {
        if (bypass) return;
        for (int32_t i = 0; i < frames; ++i) x[i] = processMono(x[i]);
    }

    static StereoBiquad bypassed();
    static StereoBiquad highPass(int32_t sampleRate, float freqHz, float q = 0.70710678f);
    static StereoBiquad lowPass(int32_t sampleRate, float freqHz, float q = 0.70710678f);
    static StereoBiquad lowShelf(int32_t sampleRate, float freqHz, float gainDb, float q = 0.70710678f);
    static StereoBiquad peaking(int32_t sampleRate, float freqHz, float gainDb, float q = 1.0f);
    static StereoBiquad highShelf(int32_t sampleRate, float freqHz, float gainDb, float q = 0.70710678f);
};

/** Puerta de ruido ligera por canal mono con histéresis. */
class NoiseGate {
public:
    void configure(int32_t sampleRate, bool enabled, float thresholdDb = -48.0f,
                   float attackMs = 1.0f, float releaseMs = 80.0f);
    void reset();
    bool enabled() const { return mEnabled; }

    inline float processSample(float x) {
        if (!mEnabled) return x;
        const float absX = std::fabs(x);
        const float coef = absX > mEnv ? mEnvAttack : mEnvRelease;
        mEnv += coef * (absX - mEnv);

        const float target = mOpen
                                     ? (mEnv < mCloseThresh ? 0.0f : 1.0f)
                                     : (mEnv > mOpenThresh ? 1.0f : 0.0f);
        mOpen = (target > 0.5f);
        const float gCoef = target > mGain ? mGainAttack : mGainRelease;
        mGain += gCoef * (target - mGain);
        return x * mGain;
    }

private:
    bool mEnabled = false;
    bool mOpen = false;
    float mOpenThresh = 0.004f;
    float mCloseThresh = 0.002f;
    float mEnvAttack = 0.05f;
    float mEnvRelease = 0.005f;
    float mGainAttack = 0.02f;
    float mGainRelease = 0.001f;
    float mEnv = 0.0f;
    float mGain = 1.0f;
};

/**
 * Compresor sin asignaciones. La curva (`pow`) se evalúa una vez cada 8 muestras y se
 * interpola: es lo que más costaba por canal en el benchmark de la Fase 0.4.
 */
class ChannelCompressor {
public:
    static constexpr int32_t kControlPeriod = 8;

    void configure(int32_t sampleRate, bool enabled, float thresholdDb = -18.0f,
                   float ratio = 4.0f, float attackMs = 5.0f, float releaseMs = 80.0f,
                   float makeupDb = 0.0f);
    void reset();
    bool enabled() const { return mEnabled; }

    void processMonoBlock(float *x, int32_t frames);
    /** Detector enlazado: los dos lados reciben la misma ganancia y la imagen no se mueve. */
    void processStereoBlock(float *interleaved, int32_t frames);

private:
    inline float curve() const {
        return mEnv > mThreshLin ? mMakeup * std::pow(mEnv / mThreshLin, mExponent) : mMakeup;
    }

    bool mEnabled = false;
    float mThreshLin = 0.12589254f;
    float mExponent = -0.75f;
    float mAttack = 0.01f;
    float mRelease = 0.001f;
    float mMakeup = 1.0f;
    float mEnv = 0.0f;
    float mGain = 1.0f;
};

/** Recorte suave final sin latencia: lineal hasta -1 dBFS, curva tanh hacia ±1.0. */
struct SafetyLimiter {
    static constexpr float kThreshold = 0.89125094f; // 10^(-1/20) = -1 dBFS
    static constexpr float kHeadroom = 1.0f - kThreshold;

    static inline float softClip(float x) {
        if (x > kThreshold) {
            return kThreshold + kHeadroom * std::tanh((x - kThreshold) / kHeadroom);
        }
        if (x < -kThreshold) {
            return -kThreshold - kHeadroom * std::tanh((-x - kThreshold) / kHeadroom);
        }
        // Un NaN o infinito nunca debe llegar al oído.
        return x == x ? x : 0.0f;
    }

    static inline void processStereo(float &left, float &right) {
        left = softClip(left);
        right = softClip(right);
    }
};

/**
 * Limitador de oído: ataque inmediato y liberación lenta contra un techo ajustable.
 * Sigue al más fuerte de los dos lados para no mover la imagen estéreo.
 */
class EarLimiter {
public:
    void configure(int32_t sampleRate, float ceilingDb, float releaseMs = 120.0f);
    void reset() { mEnv = 0.0f; }

    inline void process(float &left, float &right) {
        if (!std::isfinite(left)) left = 0.0f;
        if (!std::isfinite(right)) right = 0.0f;
        const float peak = std::max(std::fabs(left), std::fabs(right));
        mEnv = peak > mEnv ? peak : mEnv + mRelease * (peak - mEnv);
        if (mEnv > mCeiling) {
            const float g = mCeiling / mEnv;
            left *= g;
            right *= g;
        }
    }

    float ceiling() const { return mCeiling; }

private:
    float mCeiling = 0.89125094f;
    float mRelease = 0.0002f;
    float mEnv = 0.0f;
};

/** Ajustes de la tira de un canal: puerta, compresor, pasa-altos y EQ de 4 bandas. */
struct StripParams {
    bool gateOn = false;
    float gateThresholdDb = -48.0f;
    float gateReleaseMs = 80.0f;

    bool compOn = false;
    float compThresholdDb = -18.0f;
    float compRatio = 3.0f;
    float compAttackMs = 8.0f;
    float compReleaseMs = 120.0f;
    float compMakeupDb = 0.0f;

    bool hpfOn = false;
    float hpfHz = 80.0f;
    float lowGainDb = 0.0f;
    float lowHz = 120.0f;
    float lowMidGainDb = 0.0f;
    float lowMidHz = 400.0f;
    float lowMidQ = 1.0f;
    float highMidGainDb = 0.0f;
    float highMidHz = 2500.0f;
    float highMidQ = 1.0f;
    float highGainDb = 0.0f;
    float highHz = 8000.0f;

    bool anyActive() const {
        return gateOn || compOn || hpfOn || std::fabs(lowGainDb) >= 0.01f ||
               std::fabs(lowMidGainDb) >= 0.01f || std::fabs(highMidGainDb) >= 0.01f ||
               std::fabs(highGainDb) >= 0.01f;
    }

    static StripParams evaluationPreset();
};

/** Tira completa de DSP por canal mono: Puerta -> Compresor -> pasa-altos + EQ de 4 bandas. */
class ChannelDspStrip {
public:
    void reset();
    void configure(int32_t sampleRate, const StripParams &params);
    /** Ajuste con todo encendido que usa el benchmark de la Fase 0.4. */
    void configureDefault(int32_t sampleRate, bool enabled);
    void processBlock(const float *in, float *out, int32_t frames);

    NoiseGate gate;
    ChannelCompressor comp;
    std::array<StereoBiquad, 5> eq;
    bool enabled = false;
};

/** Reverb de 8 líneas con realimentación (FDN) y matriz de Hadamard. Entrada mono, salida estéreo. */
class Reverb {
public:
    void prepare(int32_t sampleRate);
    void configure(float decaySeconds, float damping, float preDelayMs);
    void reset();
    void processBlock(const float *in, float *outStereo, int32_t frames);

private:
    static constexpr int32_t kLines = 8;
    int32_t mSampleRate = 48000;
    std::array<std::vector<float>, kLines> mLine;
    std::array<int32_t, kLines> mPos{};
    std::array<float, kLines> mFeedback{};
    std::array<float, kLines> mLp{};
    float mDamp = 0.35f;
    std::vector<float> mPreDelay;
    int32_t mPrePos = 0;
    int32_t mPreLen = 1;
};

/** Eco estéreo alternado (ping-pong) con filtro en la realimentación. */
class StereoDelay {
public:
    static constexpr float kMaxMs = 1200.0f;

    void prepare(int32_t sampleRate);
    void configure(float timeMs, float feedback, float tone);
    void reset();
    void processBlock(const float *in, float *outStereo, int32_t frames);

private:
    int32_t mSampleRate = 48000;
    std::vector<float> mL, mR;
    int32_t mPos = 0;
    int32_t mLen = 16800;
    float mFeedback = 0.3f;
    float mTone = 0.4f;
    float mLpL = 0.0f, mLpR = 0.0f;
};

inline float dbToGain(float db) { return db <= -90.0f ? 0.0f : std::pow(10.0f, db * 0.05f); }

} // namespace monitoreo
