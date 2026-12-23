#include "MonitorMixer.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

namespace {
constexpr float kQuarterPi = 0.7853981633974483f;
constexpr float kSilence = 1e-6f;

void raisePeak(std::atomic<float> &peak, float value) {
    if (value > peak.load(std::memory_order_relaxed)) peak.store(value, std::memory_order_relaxed);
}

/** Suma `src` mono en un bus estéreo con rampa lineal de ganancia. */
void addRamped(const float *src, float *out, int32_t frames, float l0, float l1, float r0, float r1) {
    if (l0 == l1 && r0 == r1) {
        for (int32_t i = 0; i < frames; ++i) {
            out[i * 2] += src[i] * l0;
            out[i * 2 + 1] += src[i] * r0;
        }
        return;
    }
    const float inv = 1.0f / static_cast<float>(frames);
    const float dl = (l1 - l0) * inv, dr = (r1 - r0) * inv;
    for (int32_t i = 0; i < frames; ++i) {
        const auto t = static_cast<float>(i + 1);
        out[i * 2] += src[i] * (l0 + dl * t);
        out[i * 2 + 1] += src[i] * (r0 + dr * t);
    }
}

void addStereoRamped(const float *src, float *out, int32_t frames, float g0, float g1) {
    const float d = (g1 - g0) / static_cast<float>(frames);
    for (int32_t i = 0; i < frames; ++i) {
        const float g = g0 + d * static_cast<float>(i + 1);
        out[i * 2] += src[i * 2] * g;
        out[i * 2 + 1] += src[i * 2 + 1] * g;
    }
}
} // namespace

MonitorMixer::MonitorMixer()
    : mSharedDsp(kMaxChannels),
      mCustomDsp(static_cast<size_t>(kMaxMusicians) * kMaxChannels),
      mSends(static_cast<size_t>(kMaxMusicians) * kMaxChannels),
      mGainL(mSends.size(), 0.0f),
      mGainR(mSends.size(), 0.0f),
      mTargetL(mSends.size(), 0.0f),
      mTargetR(mSends.size(), 0.0f),
      mProcessedShared(static_cast<size_t>(kMaxChannels) * kMaxBlockFrames, 0.0f),
      mTrimmed(static_cast<size_t>(kMaxChannels) * kMaxBlockFrames, 0.0f),
      mCustomScratch(kMaxBlockFrames, 0.0f),
      mFxIn(static_cast<size_t>(kMaxBlockFrames) * 2, 0.0f),
      mReverbOut(static_cast<size_t>(kMaxBlockFrames) * 2, 0.0f),
      mDelayOut(static_cast<size_t>(kMaxBlockFrames) * 2, 0.0f) {
    mPending.sends.resize(mSends.size());
    mPending.custom.resize(mSends.size());
    mPending.active.fill(true);
}

void MonitorMixer::configure(int32_t sampleRate, int32_t channels, int32_t musicians,
                             bool sharedDspEnabled, bool customDspForAll) {
    std::lock_guard<std::mutex> guard(mLock);
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    mChannels = std::clamp(channels, 1, kMaxChannels);
    mMusicians = std::clamp(musicians, 1, kMaxMusicians);

    const StripParams shared = sharedDspEnabled ? StripParams::evaluationPreset() : StripParams{};
    const StripParams custom = customDspForAll ? StripParams::evaluationPreset() : StripParams{};
    mPending.strips.fill(shared);
    std::fill(mPending.custom.begin(), mPending.custom.end(), custom);
    mPending.channels.fill(ChannelParams{});
    mPending.masters.fill(MasterParams{});
    mPending.fx = FxParams{};
    mPending.active.fill(true);

    for (int32_t ch = 0; ch < kMaxChannels; ++ch) {
        mSharedDsp[ch].configure(mSampleRate, shared);
        mSharedDsp[ch].reset();
        mInputPeaks[ch].store(0.0f, std::memory_order_relaxed);
    }

    const float normGain = 1.0f / std::sqrt(static_cast<float>(mChannels));
    for (int32_t m = 0; m < kMaxMusicians; ++m) {
        mPeaks[m].store(0.0f, std::memory_order_relaxed);
        mHeldPeaks[m].store(0.0f, std::memory_order_relaxed);
        for (auto &b : mMaster[m].eq) b = StereoBiquad::bypassed();
        mMaster[m].comp.reset();
        mMaster[m].limiter.reset();
        for (int32_t ch = 0; ch < kMaxChannels; ++ch) {
            const size_t idx = index(m, ch);
            SendParams sp;
            sp.gain = ch < mChannels ? normGain : 0.0f;
            sp.pan = (mChannels == 1)
                             ? 0.0f
                             : std::min(1.0f, static_cast<float>(ch) / static_cast<float>(mChannels - 1)) * 1.4f - 0.7f;
            sp.customDsp = customDspForAll;
            mPending.sends[idx] = sp;
            mCustomDsp[idx].configure(mSampleRate, custom);
            mCustomDsp[idx].reset();
        }
    }

    mReverb.prepare(mSampleRate);
    mDelay.prepare(mSampleRate);
    mFxTailBlocks = 0;

    mPending.stripDirty = 0;
    mPending.customDirty.fill(0);
    mPending.sendDirty = 0xFFFFFFFFu;
    mPending.masterDirty = 0xFFFFFFFFu;
    mPending.fxDirty = true;
    mSnapGains = true;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setSend(int32_t musician, int32_t channel, const SendParams &params) {
    if (musician < 0 || musician >= kMaxMusicians || channel < 0 || channel >= kMaxChannels) return;
    std::lock_guard<std::mutex> guard(mLock);
    mPending.sends[index(musician, channel)] = params;
    mPending.sendDirty |= 1u << musician;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setSends(int32_t musician, const SendParams *params, int32_t count) {
    if (musician < 0 || musician >= kMaxMusicians || !params) return;
    std::lock_guard<std::mutex> guard(mLock);
    std::copy_n(params, std::clamp(count, 0, kMaxChannels), mPending.sends.begin() +
                static_cast<ptrdiff_t>(index(musician, 0)));
    mPending.sendDirty |= 1u << musician;
    mDirty.store(true, std::memory_order_release);
}

MonitorMixer::SendParams MonitorMixer::getSend(int32_t musician, int32_t channel) const {
    if (musician < 0 || musician >= kMaxMusicians || channel < 0 || channel >= kMaxChannels) {
        return SendParams{};
    }
    std::lock_guard<std::mutex> guard(mLock);
    return mPending.sends[index(musician, channel)];
}

void MonitorMixer::setChannel(int32_t channel, const ChannelParams &params) {
    if (channel < 0 || channel >= kMaxChannels) return;
    std::lock_guard<std::mutex> guard(mLock);
    mPending.channels[channel] = params;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setSharedStrip(int32_t channel, const StripParams &params) {
    if (channel < 0 || channel >= kMaxChannels) return;
    std::lock_guard<std::mutex> guard(mLock);
    mPending.strips[channel] = params;
    mPending.stripDirty |= 1u << channel;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setCustomStrip(int32_t musician, int32_t channel, const StripParams &params) {
    if (musician < 0 || musician >= kMaxMusicians || channel < 0 || channel >= kMaxChannels) return;
    std::lock_guard<std::mutex> guard(mLock);
    mPending.custom[index(musician, channel)] = params;
    mPending.customDirty[musician] |= 1u << channel;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setMaster(int32_t musician, const MasterParams &params) {
    if (musician < 0 || musician >= kMaxMusicians) return;
    std::lock_guard<std::mutex> guard(mLock);
    mPending.masters[musician] = params;
    mPending.masterDirty |= 1u << musician;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setFx(const FxParams &params) {
    std::lock_guard<std::mutex> guard(mLock);
    mPending.fx = params;
    mPending.fxDirty = true;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::setMusicianActive(int32_t musician, bool active) {
    if (musician < 0 || musician >= kMaxMusicians) return;
    std::lock_guard<std::mutex> guard(mLock);
    mPending.active[musician] = active;
    mDirty.store(true, std::memory_order_release);
}

void MonitorMixer::updateSendTargets(int32_t m) {
    bool anySolo = false;
    for (int32_t ch = 0; ch < mChannels; ++ch) anySolo = anySolo || mSends[index(m, ch)].solo;
    mMaster[m].anySolo = anySolo;
    for (int32_t ch = 0; ch < mChannels; ++ch) {
        const size_t idx = index(m, ch);
        const SendParams &s = mSends[idx];
        const bool audible = !s.mute && (!anySolo || s.solo) && s.gain > kSilence;
        const float angle = (std::clamp(s.pan, -1.0f, 1.0f) + 1.0f) * kQuarterPi;
        mTargetL[idx] = audible ? s.gain * std::cos(angle) : 0.0f;
        mTargetR[idx] = audible ? s.gain * std::sin(angle) : 0.0f;
    }
}

void MonitorMixer::configureMaster(int32_t m, const MasterParams &p) {
    MasterStrip &ms = mMaster[m];
    ms.targetGain = std::max(0.0f, p.gain);
    ms.targetReverb = std::max(0.0f, p.reverbReturn);
    ms.targetDelay = std::max(0.0f, p.delayReturn);
    ms.eq[0].setCoefficientsFrom(StereoBiquad::lowShelf(mSampleRate, 120.0f, p.lowGainDb));
    ms.eq[1].setCoefficientsFrom(StereoBiquad::peaking(mSampleRate, 1000.0f, p.midGainDb, 0.7f));
    ms.eq[2].setCoefficientsFrom(StereoBiquad::highShelf(mSampleRate, 6500.0f, p.highGainDb));
    ms.eq[3].setCoefficientsFrom(p.enhance ? StereoBiquad::peaking(mSampleRate, 3500.0f, 2.5f, 0.6f)
                                           : StereoBiquad::bypassed());
    if (p.enhance) {
        ms.eq[0].setCoefficientsFrom(StereoBiquad::lowShelf(mSampleRate, 90.0f, p.lowGainDb + 3.0f));
        ms.eq[2].setCoefficientsFrom(StereoBiquad::highShelf(mSampleRate, 9000.0f, p.highGainDb + 2.5f));
    }
    const bool comp = p.compOn || p.enhance;
    ms.comp.configure(mSampleRate, comp, p.compOn ? -20.0f : -16.0f, p.compOn ? 3.0f : 1.8f,
                      12.0f, 160.0f, p.compOn ? 4.0f : 1.5f);
    ms.limiter.configure(mSampleRate, p.limiterCeilingDb);
}

void MonitorMixer::applyPending() {
    if (!mDirty.load(std::memory_order_acquire)) return;
    std::unique_lock<std::mutex> guard(mLock, std::try_to_lock);
    if (!guard.owns_lock()) return; // Un hilo de control está escribiendo: entra en el próximo bloque.

    mChannelParams = mPending.channels;
    for (int32_t ch = 0; ch < kMaxChannels; ++ch) {
        if (mPending.stripDirty & (1u << ch)) mSharedDsp[ch].configure(mSampleRate, mPending.strips[ch]);
    }
    for (int32_t m = 0; m < kMaxMusicians; ++m) {
        mMaster[m].active = mPending.active[m];
        const uint32_t customBits = mPending.customDirty[m];
        if (customBits) {
            for (int32_t ch = 0; ch < kMaxChannels; ++ch) {
                if (customBits & (1u << ch)) {
                    mCustomDsp[index(m, ch)].configure(mSampleRate, mPending.custom[index(m, ch)]);
                }
            }
        }
        if (mPending.sendDirty & (1u << m)) {
            for (int32_t ch = 0; ch < kMaxChannels; ++ch) {
                const size_t idx = index(m, ch);
                if (mPending.sends[idx].customDsp && !mSends[idx].customDsp) mCustomDsp[idx].reset();
                mSends[idx] = mPending.sends[idx];
            }
            updateSendTargets(m);
        }
        if (mPending.masterDirty & (1u << m)) configureMaster(m, mPending.masters[m]);
    }
    if (mPending.fxDirty) {
        const FxParams &fx = mPending.fx;
        mReverb.configure(fx.reverbDecay, fx.reverbDamping, fx.reverbPreDelayMs);
        mDelay.configure(fx.delayMs, fx.delayFeedback, fx.delayTone);
    }
    mPending.customDirty.fill(0);
    mPending.stripDirty = 0;
    mPending.sendDirty = 0;
    mPending.masterDirty = 0;
    mPending.fxDirty = false;
    mDirty.store(false, std::memory_order_release);
}

void MonitorMixer::processBlock(const float *const *inputs, float *const *outputs, int32_t frames) {
    if (!inputs || !outputs || frames <= 0) return;
    const int32_t n = std::min(frames, kMaxBlockFrames);
    applyPending();

    // 1) Ganancia de entrada, medidor y tira del técnico: UNA sola vez por canal.
    float *reverbIn = mFxIn.data();
    float *delayIn = mFxIn.data() + kMaxBlockFrames;
    std::memset(mFxIn.data(), 0, sizeof(float) * mFxIn.size());
    bool fxFed = false;
    for (int32_t ch = 0; ch < mChannels; ++ch) {
        const size_t off = static_cast<size_t>(ch) * kMaxBlockFrames;
        float *raw = mTrimmed.data() + off;
        float *dst = mProcessedShared.data() + off;
        const float *src = inputs[ch];
        const ChannelParams &cp = mChannelParams[ch];
        if (!src) {
            std::memset(raw, 0, sizeof(float) * static_cast<size_t>(n));
            std::memset(dst, 0, sizeof(float) * static_cast<size_t>(n));
            continue;
        }
        float peak = 0.0f;
        for (int32_t i = 0; i < n; ++i) {
            // Un NaN del driver se quedaría para siempre en el estado de los filtros.
            const float v = src[i] * cp.trim;
            raw[i] = std::fabs(v) < 64.0f ? v : 0.0f;
            peak = std::max(peak, std::fabs(raw[i]));
        }
        raisePeak(mInputPeaks[ch], peak);
        mSharedDsp[ch].processBlock(raw, dst, n);

        if (cp.reverbSend > kSilence) {
            fxFed = true;
            for (int32_t i = 0; i < n; ++i) reverbIn[i] += dst[i] * cp.reverbSend;
        }
        if (cp.delaySend > kSilence) {
            fxFed = true;
            for (int32_t i = 0; i < n; ++i) delayIn[i] += dst[i] * cp.delaySend;
        }
    }

    // 2) Efectos compartidos; se apagan solos cuando ya no queda cola que escuchar.
    if (fxFed) {
        mFxTailBlocks = static_cast<int32_t>(10LL * mSampleRate / n);
    } else if (mFxTailBlocks > 0) {
        --mFxTailBlocks;
    }
    const bool fxOn = mFxTailBlocks > 0;
    if (fxOn) {
        mReverb.processBlock(reverbIn, mReverbOut.data(), n);
        mDelay.processBlock(delayIn, mDelayOut.data(), n);
    }

    // 3) Suma por músico.
    for (int32_t m = 0; m < mMusicians; ++m) {
        float *out = outputs[m];
        if (!out) continue;
        std::memset(out, 0, sizeof(float) * static_cast<size_t>(n) * 2);
        MasterStrip &ms = mMaster[m];
        if (!ms.active) {
            ms.wasActive = false;
            mPeaks[m].store(0.0f, std::memory_order_relaxed);
            continue;
        }
        const bool snap = mSnapGains || !ms.wasActive;
        ms.wasActive = true;

        for (int32_t ch = 0; ch < mChannels; ++ch) {
            const size_t idx = index(m, ch);
            const float l0 = snap ? mTargetL[idx] : mGainL[idx];
            const float r0 = snap ? mTargetR[idx] : mGainR[idx];
            float l1 = l0 + 0.35f * (mTargetL[idx] - l0);
            float r1 = r0 + 0.35f * (mTargetR[idx] - r0);
            if (std::fabs(mTargetL[idx] - l1) < 1e-5f) l1 = mTargetL[idx];
            if (std::fabs(mTargetR[idx] - r1) < 1e-5f) r1 = mTargetR[idx];
            mGainL[idx] = l1;
            mGainR[idx] = r1;
            if (std::max(std::max(l0, l1), std::max(r0, r1)) <= kSilence || !inputs[ch]) continue;

            const size_t off = static_cast<size_t>(ch) * kMaxBlockFrames;
            const float *src = mProcessedShared.data() + off;
            if (mSends[idx].customDsp) {
                mCustomDsp[idx].processBlock(mTrimmed.data() + off, mCustomScratch.data(), n);
                src = mCustomScratch.data();
            }
            addRamped(src, out, n, l0, l1, r0, r1);
        }

        // Con un solo activo no se escuchan efectos de los demás canales.
        const float revTarget = ms.anySolo ? 0.0f : ms.targetReverb;
        const float dlyTarget = ms.anySolo ? 0.0f : ms.targetDelay;
        const float rev0 = snap ? revTarget : ms.reverb, dly0 = snap ? dlyTarget : ms.delay;
        ms.reverb = rev0 + 0.35f * (revTarget - rev0);
        ms.delay = dly0 + 0.35f * (dlyTarget - dly0);
        if (fxOn) {
            addStereoRamped(mReverbOut.data(), out, n, rev0, ms.reverb);
            addStereoRamped(mDelayOut.data(), out, n, dly0, ms.delay);
        }

        // 4) Máster del músico y limitador de oído siempre activo.
        ms.comp.processStereoBlock(out, n);
        const float g0 = snap ? ms.targetGain : ms.gain;
        ms.gain = g0 + 0.35f * (ms.targetGain - g0);
        const float dg = (ms.gain - g0) / static_cast<float>(n);
        float peak = 0.0f;
        for (int32_t i = 0; i < n; ++i) {
            const float g = g0 + dg * static_cast<float>(i + 1);
            float l = out[i * 2] * g;
            float r = out[i * 2 + 1] * g;
            for (auto &b : ms.eq) b.process(l, r);
            ms.limiter.process(l, r);
            SafetyLimiter::processStereo(l, r);
            out[i * 2] = l;
            out[i * 2 + 1] = r;
            peak = std::max(peak, std::max(std::fabs(l), std::fabs(r)));
        }
        mPeaks[m].store(peak, std::memory_order_relaxed);
        raisePeak(mHeldPeaks[m], peak);
    }
    mSnapGains = false;
}

float MonitorMixer::outputPeak(int32_t musician) const {
    if (musician < 0 || musician >= kMaxMusicians) return 0.0f;
    return mPeaks[musician].load(std::memory_order_relaxed);
}

float MonitorMixer::takeInputPeak(int32_t channel) {
    if (channel < 0 || channel >= kMaxChannels) return 0.0f;
    return mInputPeaks[channel].exchange(0.0f, std::memory_order_relaxed);
}

float MonitorMixer::takeOutputPeak(int32_t musician) {
    if (musician < 0 || musician >= kMaxMusicians) return 0.0f;
    return mHeldPeaks[musician].exchange(0.0f, std::memory_order_relaxed);
}

} // namespace monitoreo
