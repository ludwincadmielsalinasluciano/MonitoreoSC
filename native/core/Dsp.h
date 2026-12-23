#pragma once

#include <array>
#include <cmath>
#include <cstdint>

namespace monitoreo {

/** Filtro biquad estéreo Direct Form II Transposed (portado de MultitrackApp MixDsp.h). */
struct StereoBiquad {
    float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
    float a1 = 0.0f, a2 = 0.0f;
    float z1L = 0.0f, z2L = 0.0f;
    float z1R = 0.0f, z2R = 0.0f;
    bool bypass = true;

    void reset() { z1L = z2L = z1R = z2R = 0.0f; }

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

/** Compresor de canal ligero sin asignaciones. */
class ChannelCompressor {
public:
    void configure(int32_t sampleRate, bool enabled, float thresholdDb = -18.0f,
                   float ratio = 4.0f, float attackMs = 5.0f, float releaseMs = 80.0f,
                   float makeupDb = 0.0f);
    void reset();

    inline float processSample(float x) {
        if (!mEnabled) return x;
        const float absX = std::fabs(x);
        const float coef = absX > mEnv ? mAttack : mRelease;
        mEnv += coef * (absX - mEnv);
        float gain = mMakeup;
        if (mEnv > mThreshLin) {
            const float over = mEnv / mThreshLin;
            // Aproximación exacta: over^((1/ratio) - 1) sin divisiones extra.
            gain *= std::pow(over, mExponent);
        }
        return x * gain;
    }

private:
    bool mEnabled = false;
    float mThreshLin = 0.12589254f;
    float mExponent = -0.75f;
    float mAttack = 0.01f;
    float mRelease = 0.001f;
    float mMakeup = 1.0f;
    float mEnv = 0.0f;
};

/** Limitador protector de oído sin latencia: lineal hasta -1 dBFS, curva tanh hacia ±1.0. */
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
        return x;
    }

    static inline void processStereo(float &left, float &right) {
        left = softClip(left);
        right = softClip(right);
    }
};

/** Tira completa de DSP por canal mono: Puerta -> Compresor -> EQ de 4 bandas. */
class ChannelDspStrip {
public:
    void reset();
    void configureDefault(int32_t sampleRate, bool enabled);
    void processBlock(const float *in, float *out, int32_t frames);

    NoiseGate gate;
    ChannelCompressor comp;
    std::array<StereoBiquad, 4> eq;
    bool enabled = false;
};

} // namespace monitoreo
