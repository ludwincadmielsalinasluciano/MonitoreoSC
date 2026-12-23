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
}

void ChannelDspStrip::reset() {
    gate.reset();
    comp.reset();
    for (auto &b : eq) b.reset();
}

void ChannelDspStrip::configureDefault(int32_t sampleRate, bool isEnabled) {
    enabled = isEnabled;
    gate.configure(sampleRate, isEnabled, -48.0f, 1.0f, 80.0f);
    comp.configure(sampleRate, isEnabled, -18.0f, 3.5f, 5.0f, 80.0f, 1.5f);
    if (isEnabled) {
        eq[0] = StereoBiquad::highPass(sampleRate, 80.0f);
        eq[1] = StereoBiquad::lowShelf(sampleRate, 160.0f, -1.5f);
        eq[2] = StereoBiquad::peaking(sampleRate, 2400.0f, 2.0f, 1.2f);
        eq[3] = StereoBiquad::highShelf(sampleRate, 8000.0f, 1.5f);
    } else {
        for (auto &b : eq) b = StereoBiquad::bypassed();
    }
}

void ChannelDspStrip::processBlock(const float *in, float *out, int32_t frames) {
    if (!enabled) {
        for (int32_t i = 0; i < frames; ++i) out[i] = in[i];
        return;
    }
    for (int32_t i = 0; i < frames; ++i) {
        float x = gate.processSample(in[i]);
        x = comp.processSample(x);
        for (auto &b : eq) x = b.processMono(x);
        out[i] = x;
    }
}

} // namespace monitoreo
