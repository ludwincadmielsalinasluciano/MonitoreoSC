#include "MonitorMixer.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

namespace {
constexpr float kQuarterPi = 0.7853981633974483f;
} // namespace

MonitorMixer::MonitorMixer()
    : mSharedDsp(kMaxChannels),
      mCustomDsp(static_cast<size_t>(kMaxMusicians) * kMaxChannels),
      mSends(static_cast<size_t>(kMaxMusicians) * kMaxChannels),
      mProcessedShared(static_cast<size_t>(kMaxChannels) * kMaxBlockFrames, 0.0f),
      mCustomScratch(kMaxBlockFrames, 0.0f) {
    for (auto &p : mPeaks) p.store(0.0f, std::memory_order_relaxed);
}

void MonitorMixer::configure(int32_t sampleRate, int32_t channels, int32_t musicians,
                             bool sharedDspEnabled, bool customDspForAll) {
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    mChannels = std::clamp(channels, 1, kMaxChannels);
    mMusicians = std::clamp(musicians, 1, kMaxMusicians);
    mSharedDspEnabled = sharedDspEnabled;

    for (int32_t ch = 0; ch < mChannels; ++ch) {
        mSharedDsp[ch].reset();
        mSharedDsp[ch].configureDefault(mSampleRate, sharedDspEnabled);
    }

    const float normGain = 1.0f / std::sqrt(static_cast<float>(mChannels));
    for (int32_t m = 0; m < mMusicians; ++m) {
        mPeaks[m].store(0.0f, std::memory_order_relaxed);
        for (int32_t ch = 0; ch < mChannels; ++ch) {
            const size_t idx = static_cast<size_t>(m) * kMaxChannels + ch;
            SendParams sp;
            sp.gain = normGain;
            sp.pan = (mChannels == 1)
                             ? 0.0f
                             : (static_cast<float>(ch) / static_cast<float>(mChannels - 1)) * 1.4f - 0.7f;
            sp.mute = false;
            sp.solo = false;
            sp.customDsp = customDspForAll;
            mSends[idx] = sp;
            mCustomDsp[idx].reset();
            mCustomDsp[idx].configureDefault(mSampleRate, customDspForAll);
        }
    }
}

void MonitorMixer::setSend(int32_t musician, int32_t channel, const SendParams &params) {
    if (musician < 0 || musician >= kMaxMusicians || channel < 0 || channel >= kMaxChannels) return;
    const size_t idx = static_cast<size_t>(musician) * kMaxChannels + channel;
    const bool wasCustom = mSends[idx].customDsp;
    mSends[idx] = params;
    if (params.customDsp && !wasCustom) {
        mCustomDsp[idx].reset();
        mCustomDsp[idx].configureDefault(mSampleRate, true);
    } else if (!params.customDsp && wasCustom) {
        mCustomDsp[idx].configureDefault(mSampleRate, false);
    }
}

MonitorMixer::SendParams MonitorMixer::getSend(int32_t musician, int32_t channel) const {
    if (musician < 0 || musician >= kMaxMusicians || channel < 0 || channel >= kMaxChannels) {
        return SendParams{};
    }
    return mSends[static_cast<size_t>(musician) * kMaxChannels + channel];
}

void MonitorMixer::processBlock(const float *const *inputs, float *const *outputs, int32_t frames) {
    if (!inputs || !outputs || frames <= 0) return;
    const int32_t blockFrames = std::min(frames, kMaxBlockFrames);

    // 1) Procesar el DSP base del técnico UNA sola vez por canal.
    for (int32_t ch = 0; ch < mChannels; ++ch) {
        float *dst = mProcessedShared.data() + static_cast<size_t>(ch) * kMaxBlockFrames;
        const float *src = inputs[ch];
        if (!src) {
            std::memset(dst, 0, sizeof(float) * static_cast<size_t>(blockFrames));
            continue;
        }
        mSharedDsp[ch].processBlock(src, dst, blockFrames);
    }

    // 2) Sumar para cada músico (reutilizando canales compartidos o recalculando solo custom).
    for (int32_t m = 0; m < mMusicians; ++m) {
        float *out = outputs[m];
        if (!out) continue;
        std::memset(out, 0, sizeof(float) * static_cast<size_t>(blockFrames) * 2);

        bool anySolo = false;
        const size_t row = static_cast<size_t>(m) * kMaxChannels;
        for (int32_t ch = 0; ch < mChannels; ++ch) {
            if (mSends[row + ch].solo) {
                anySolo = true;
                break;
            }
        }

        for (int32_t ch = 0; ch < mChannels; ++ch) {
            const SendParams &s = mSends[row + ch];
            const bool audible = !s.mute && (!anySolo || s.solo);
            if (!audible || s.gain <= 1e-6f || !inputs[ch]) continue;

            const float *src = nullptr;
            if (s.customDsp) {
                mCustomDsp[row + ch].processBlock(inputs[ch], mCustomScratch.data(), blockFrames);
                src = mCustomScratch.data();
            } else {
                src = mProcessedShared.data() + static_cast<size_t>(ch) * kMaxBlockFrames;
            }

            const float pan = std::clamp(s.pan, -1.0f, 1.0f);
            const float angle = (pan + 1.0f) * kQuarterPi;
            const float gainL = s.gain * std::cos(angle);
            const float gainR = s.gain * std::sin(angle);

            for (int32_t i = 0; i < blockFrames; ++i) {
                const float x = src[i];
                out[i * 2] += x * gainL;
                out[i * 2 + 1] += x * gainR;
            }
        }

        // 3) Limitador protector de oído siempre activo en cada mezcla.
        float peak = 0.0f;
        for (int32_t i = 0; i < blockFrames; ++i) {
            float l = out[i * 2];
            float r = out[i * 2 + 1];
            SafetyLimiter::processStereo(l, r);
            out[i * 2] = l;
            out[i * 2 + 1] = r;
            peak = std::max(peak, std::max(std::fabs(l), std::fabs(r)));
        }
        mPeaks[m].store(peak, std::memory_order_relaxed);
    }
}

float MonitorMixer::outputPeak(int32_t musician) const {
    if (musician < 0 || musician >= kMaxMusicians) return 0.0f;
    return mPeaks[musician].load(std::memory_order_relaxed);
}

} // namespace monitoreo
