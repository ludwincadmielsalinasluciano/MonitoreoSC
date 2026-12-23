#include "Dsp.h"

#include <algorithm>
#include <cmath>

namespace monitoreo {

namespace {

constexpr double kPi = 3.14159265358979323846;

inline float dbToLinear(float db) {
    return std::pow(10.0f, db * 0.05f);
}

inline float msToCoeff(float ms, int32_t sampleRate) {
    const float sr = sampleRate > 0 ? static_cast<float>(sampleRate) : 48000.0f;
    const float safeMs = std::max(ms, 0.1f);
    return 1.0f - std::exp(-1.0f / (0.001f * safeMs * sr));
}

StereoBiquad normalize(double b0, double b1, double b2, double a0, double a1, double a2) {
    if (std::fabs(a0) < 1e-12) return StereoBiquad::bypassed();
    StereoBiquad f;
    const double invA0 = 1.0 / a0;
    f.b0 = static_cast<float>(b0 * invA0);
    f.b1 = static_cast<float>(b1 * invA0);
    f.b2 = static_cast<float>(b2 * invA0);
    f.a1 = static_cast<float>(a1 * invA0);
    f.a2 = static_cast<float>(a2 * invA0);
    f.bypass = false;
    return f;
}

} // namespace

StereoBiquad StereoBiquad::bypassed() {
    return StereoBiquad{};
}

StereoBiquad StereoBiquad::highPass(int32_t sampleRate, float freqHz, float q) {
    const double sr = sampleRate > 0 ? static_cast<double>(sampleRate) : 48000.0;
    const double fc = std::clamp(static_cast<double>(freqHz), 10.0, sr * 0.45);
    const double w0 = 2.0 * kPi * fc / sr;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * std::max(0.1, static_cast<double>(q)));
    return normalize((1.0 + cw) * 0.5, -(1.0 + cw), (1.0 + cw) * 0.5,
                     1.0 + alpha, -2.0 * cw, 1.0 - alpha);
}

StereoBiquad StereoBiquad::lowPass(int32_t sampleRate, float freqHz, float q) {
    const double sr = sampleRate > 0 ? static_cast<double>(sampleRate) : 48000.0;
    const double fc = std::clamp(static_cast<double>(freqHz), 10.0, sr * 0.45);
    const double w0 = 2.0 * kPi * fc / sr;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * std::max(0.1, static_cast<double>(q)));
    return normalize((1.0 - cw) * 0.5, 1.0 - cw, (1.0 - cw) * 0.5,
                     1.0 + alpha, -2.0 * cw, 1.0 - alpha);
}

StereoBiquad StereoBiquad::lowShelf(int32_t sampleRate, float freqHz, float gainDb, float q) {
    if (std::fabs(gainDb) < 0.01f) return bypassed();
    const double sr = sampleRate > 0 ? static_cast<double>(sampleRate) : 48000.0;
    const double fc = std::clamp(static_cast<double>(freqHz), 10.0, sr * 0.45);
    const double A = std::pow(10.0, static_cast<double>(gainDb) / 40.0);
    const double w0 = 2.0 * kPi * fc / sr;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * std::max(0.1, static_cast<double>(q)));
    const double twoSqrtAAlpha = 2.0 * std::sqrt(A) * alpha;
    return normalize(A * ((A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha),
                     2.0 * A * ((A - 1.0) - (A + 1.0) * cw),
                     A * ((A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha),
                     (A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha,
                     -2.0 * ((A - 1.0) + (A + 1.0) * cw),
                     (A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha);
}

StereoBiquad StereoBiquad::peaking(int32_t sampleRate, float freqHz, float gainDb, float q) {
    if (std::fabs(gainDb) < 0.01f) return bypassed();
    const double sr = sampleRate > 0 ? static_cast<double>(sampleRate) : 48000.0;
    const double fc = std::clamp(static_cast<double>(freqHz), 10.0, sr * 0.45);
    const double A = std::pow(10.0, static_cast<double>(gainDb) / 40.0);
    const double w0 = 2.0 * kPi * fc / sr;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * std::max(0.1, static_cast<double>(q)));
    return normalize(1.0 + alpha * A, -2.0 * cw, 1.0 - alpha * A,
                     1.0 + alpha / A, -2.0 * cw, 1.0 - alpha / A);
}

StereoBiquad StereoBiquad::highShelf(int32_t sampleRate, float freqHz, float gainDb, float q) {
    if (std::fabs(gainDb) < 0.01f) return bypassed();
    const double sr = sampleRate > 0 ? static_cast<double>(sampleRate) : 48000.0;
    const double fc = std::clamp(static_cast<double>(freqHz), 10.0, sr * 0.45);
    const double A = std::pow(10.0, static_cast<double>(gainDb) / 40.0);
    const double w0 = 2.0 * kPi * fc / sr;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * std::max(0.1, static_cast<double>(q)));
    const double twoSqrtAAlpha = 2.0 * std::sqrt(A) * alpha;
    return normalize(A * ((A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha),
                     -2.0 * A * ((A - 1.0) + (A + 1.0) * cw),
                     A * ((A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha),
                     (A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha,
                     2.0 * ((A - 1.0) - (A + 1.0) * cw),
                     (A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha);
}

void NoiseGate::configure(int32_t sampleRate, bool enabled, float thresholdDb,
                          float attackMs, float releaseMs) {
    mEnabled = enabled;
    mOpenThresh = dbToLinear(thresholdDb);
    mCloseThresh = dbToLinear(thresholdDb - 6.0f);
    mEnvAttack = msToCoeff(0.5f, sampleRate);
    mEnvRelease = msToCoeff(releaseMs, sampleRate);
    mGainAttack = msToCoeff(attackMs, sampleRate);
    mGainRelease = msToCoeff(releaseMs, sampleRate);
}

void NoiseGate::reset() {
    mEnv = 0.0f;
    mGain = 1.0f;
    mOpen = false;
}

void ChannelCompressor::configure(int32_t sampleRate, bool enabled, float thresholdDb,
                                  float ratio, float attackMs, float releaseMs, float makeupDb) {
    mEnabled = enabled;
    mThreshLin = dbToLinear(thresholdDb);
    const float safeRatio = std::max(ratio, 1.0f);
    mExponent = (1.0f / safeRatio) - 1.0f;
    mAttack = msToCoeff(attackMs, sampleRate);
    mRelease = msToCoeff(releaseMs, sampleRate);
    mMakeup = dbToLinear(makeupDb);
}

void ChannelCompressor::reset() {
    mEnv = 0.0f;
    mGain = mMakeup;
}

void ChannelCompressor::processMonoBlock(float *x, int32_t frames) {
    if (!mEnabled) return;
    for (int32_t start = 0; start < frames; start += kControlPeriod) {
        const int32_t n = std::min(kControlPeriod, frames - start);
        float *p = x + start;
        for (int32_t i = 0; i < n; ++i) {
            const float a = std::fabs(p[i]);
            mEnv += (a > mEnv ? mAttack : mRelease) * (a - mEnv);
        }
        const float step = (curve() - mGain) / static_cast<float>(n);
        for (int32_t i = 0; i < n; ++i) {
            mGain += step;
            p[i] *= mGain;
        }
    }
}

void ChannelCompressor::processStereoBlock(float *x, int32_t frames) {
    if (!mEnabled) return;
    for (int32_t start = 0; start < frames; start += kControlPeriod) {
        const int32_t n = std::min(kControlPeriod, frames - start);
        float *p = x + static_cast<size_t>(start) * 2;
        for (int32_t i = 0; i < n; ++i) {
            const float a = std::max(std::fabs(p[i * 2]), std::fabs(p[i * 2 + 1]));
            mEnv += (a > mEnv ? mAttack : mRelease) * (a - mEnv);
        }
        const float step = (curve() - mGain) / static_cast<float>(n);
        for (int32_t i = 0; i < n; ++i) {
            mGain += step;
            p[i * 2] *= mGain;
            p[i * 2 + 1] *= mGain;
        }
    }
}

void EarLimiter::configure(int32_t sampleRate, float ceilingDb, float releaseMs) {
    // -1 dBFS es el máximo: por encima empieza el recorte suave final.
    mCeiling = dbToLinear(std::clamp(ceilingDb, -30.0f, -1.0f));
    mRelease = msToCoeff(releaseMs, sampleRate);
}

StripParams StripParams::evaluationPreset() {
    StripParams p;
    p.gateOn = true;
    p.compOn = true;
    p.compRatio = 3.5f;
    p.compAttackMs = 5.0f;
    p.compReleaseMs = 80.0f;
    p.compMakeupDb = 1.5f;
    p.hpfOn = true;
    p.lowHz = 160.0f;
    p.lowGainDb = -1.5f;
    p.lowMidGainDb = -1.0f;
    p.highMidHz = 2400.0f;
    p.highMidQ = 1.2f;
    p.highMidGainDb = 2.0f;
    p.highGainDb = 1.5f;
    return p;
}

void ChannelDspStrip::reset() {
    gate.reset();
    comp.reset();
    for (auto &b : eq) b.reset();
}

void ChannelDspStrip::configure(int32_t sampleRate, const StripParams &p) {
    enabled = p.anyActive();
    gate.configure(sampleRate, p.gateOn, p.gateThresholdDb, 1.0f, p.gateReleaseMs);
    comp.configure(sampleRate, p.compOn, p.compThresholdDb, p.compRatio,
                   p.compAttackMs, p.compReleaseMs, p.compMakeupDb);
    eq[0].setCoefficientsFrom(p.hpfOn ? StereoBiquad::highPass(sampleRate, p.hpfHz)
                                      : StereoBiquad::bypassed());
    eq[1].setCoefficientsFrom(StereoBiquad::lowShelf(sampleRate, p.lowHz, p.lowGainDb));
    eq[2].setCoefficientsFrom(StereoBiquad::peaking(sampleRate, p.lowMidHz, p.lowMidGainDb, p.lowMidQ));
    eq[3].setCoefficientsFrom(StereoBiquad::peaking(sampleRate, p.highMidHz, p.highMidGainDb, p.highMidQ));
    eq[4].setCoefficientsFrom(StereoBiquad::highShelf(sampleRate, p.highHz, p.highGainDb));
}

void ChannelDspStrip::configureDefault(int32_t sampleRate, bool isEnabled) {
    configure(sampleRate, isEnabled ? StripParams::evaluationPreset() : StripParams{});
}

void ChannelDspStrip::processBlock(const float *in, float *out, int32_t frames) {
    if (in != out) std::copy(in, in + frames, out);
    if (!enabled) return;
    if (gate.enabled()) {
        for (int32_t i = 0; i < frames; ++i) out[i] = gate.processSample(out[i]);
    }
    comp.processMonoBlock(out, frames);
    for (auto &b : eq) b.processMonoBlock(out, frames);
}

void Reverb::prepare(int32_t sampleRate) {
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    // Longitudes primas a 48 kHz para no reforzar ninguna resonancia.
    static constexpr int32_t kBase[kLines] = {1433, 1601, 1867, 2053, 2251, 2399, 2617, 2797};
    for (int32_t i = 0; i < kLines; ++i) {
        const auto len = static_cast<int32_t>(static_cast<int64_t>(kBase[i]) * mSampleRate / 48000);
        mLine[i].assign(static_cast<size_t>(std::max(len, 16)), 0.0f);
    }
    mPreDelay.assign(static_cast<size_t>(mSampleRate / 5) + 1, 0.0f); // hasta 200 ms
    reset();
    configure(1.8f, 0.4f, 12.0f);
}

void Reverb::configure(float decaySeconds, float damping, float preDelayMs) {
    const float decay = std::clamp(decaySeconds, 0.2f, 8.0f);
    for (int32_t i = 0; i < kLines; ++i) {
        const float seconds = static_cast<float>(mLine[i].size()) / static_cast<float>(mSampleRate);
        mFeedback[i] = std::pow(10.0f, -3.0f * seconds / decay); // -60 dB en `decay` segundos
    }
    mDamp = std::clamp(damping, 0.0f, 0.95f);
    const auto maxLen = static_cast<int32_t>(mPreDelay.size()) - 1;
    mPreLen = std::clamp(static_cast<int32_t>(preDelayMs * 0.001f * static_cast<float>(mSampleRate)), 1,
                         std::max(1, maxLen));
}

void Reverb::reset() {
    for (auto &l : mLine) std::fill(l.begin(), l.end(), 0.0f);
    std::fill(mPreDelay.begin(), mPreDelay.end(), 0.0f);
    mPos.fill(0);
    mLp.fill(0.0f);
    mPrePos = 0;
}

void Reverb::processBlock(const float *in, float *out, int32_t frames) {
    const auto preSize = static_cast<int32_t>(mPreDelay.size());
    constexpr float kNorm = 0.35355339f; // 1/sqrt(8)
    for (int32_t n = 0; n < frames; ++n) {
        mPreDelay[mPrePos] = in[n];
        int32_t readPos = mPrePos - mPreLen;
        if (readPos < 0) readPos += preSize;
        const float x = mPreDelay[readPos] * kNorm;
        if (++mPrePos >= preSize) mPrePos = 0;

        float v[kLines];
        for (int32_t i = 0; i < kLines; ++i) {
            const float s = mLine[i][mPos[i]];
            mLp[i] += (1.0f - mDamp) * (s - mLp[i]);
            v[i] = mLp[i] * mFeedback[i];
        }
        out[n * 2] = v[0] - v[2] + v[4] - v[6];
        out[n * 2 + 1] = v[1] - v[3] + v[5] - v[7];

        // Transformada rápida de Hadamard: mezcla las 8 líneas sin ganar energía.
        for (int32_t half = 1; half < kLines; half *= 2) {
            for (int32_t i = 0; i < kLines; i += half * 2) {
                for (int32_t j = i; j < i + half; ++j) {
                    const float a = v[j], b = v[j + half];
                    v[j] = a + b;
                    v[j + half] = a - b;
                }
            }
        }
        for (int32_t i = 0; i < kLines; ++i) {
            mLine[i][mPos[i]] = x + v[i] * kNorm;
            if (++mPos[i] >= static_cast<int32_t>(mLine[i].size())) mPos[i] = 0;
        }
    }
}

void StereoDelay::prepare(int32_t sampleRate) {
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    const auto cap = static_cast<size_t>(kMaxMs * 0.001f * static_cast<float>(mSampleRate)) + 2;
    mL.assign(cap, 0.0f);
    mR.assign(cap, 0.0f);
    reset();
    configure(350.0f, 0.3f, 0.4f);
}

void StereoDelay::configure(float timeMs, float feedback, float tone) {
    const float ms = std::clamp(timeMs, 20.0f, kMaxMs);
    mLen = std::clamp(static_cast<int32_t>(ms * 0.001f * static_cast<float>(mSampleRate)), 1,
                      std::max<int32_t>(1, static_cast<int32_t>(mL.size()) - 1));
    mFeedback = std::clamp(feedback, 0.0f, 0.85f);
    mTone = std::clamp(tone, 0.0f, 0.95f);
}

void StereoDelay::reset() {
    std::fill(mL.begin(), mL.end(), 0.0f);
    std::fill(mR.begin(), mR.end(), 0.0f);
    mPos = 0;
    mLpL = mLpR = 0.0f;
}

void StereoDelay::processBlock(const float *in, float *out, int32_t frames) {
    const auto size = static_cast<int32_t>(mL.size());
    for (int32_t n = 0; n < frames; ++n) {
        int32_t r = mPos - mLen;
        if (r < 0) r += size;
        mLpL += (1.0f - mTone) * (mL[r] - mLpL);
        mLpR += (1.0f - mTone) * (mR[r] - mLpR);
        out[n * 2] = mLpL;
        out[n * 2 + 1] = mLpR;
        mL[mPos] = in[n] + mLpR * mFeedback; // cruza los lados: primero izquierda, luego derecha
        mR[mPos] = mLpL * std::max(mFeedback, 0.5f);
        if (++mPos >= size) mPos = 0;
    }
}

} // namespace monitoreo
