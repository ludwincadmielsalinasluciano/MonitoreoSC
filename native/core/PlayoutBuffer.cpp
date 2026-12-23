#include "PlayoutBuffer.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr double kMaxCorrection = 0.004;
constexpr int64_t kForeignJump = 4000; // 10 s de tramas: es otra sesión, no un corte
constexpr float kFadeOutStep = 1.0f / 240.0f; // 5 ms
constexpr float kFadeInStep = 1.0f / 480.0f;  // 10 ms

double besselI0(double x) {
    double sum = 1.0, term = 1.0;
    for (int k = 1; k < 24; ++k) {
        term *= (x / (2.0 * k)) * (x / (2.0 * k));
        sum += term;
    }
    return sum;
}

} // namespace

PlayoutBuffer::PlayoutBuffer()
    : mDips(kMaxHoldSeconds, 0.0f),
      mSinc(static_cast<size_t>(kPhases + 1) * kTaps, 0.0f),
      mIn(static_cast<size_t>(kInCapacity) * 2, 0.0f) {
    constexpr double kBeta = 8.0;
    const double norm = besselI0(kBeta);
    for (int32_t p = 0; p <= kPhases; ++p) {
        const double frac = static_cast<double>(p) / kPhases;
        for (int32_t t = 0; t < kTaps; ++t) {
            const double x = static_cast<double>(t - (kHalf - 1)) - frac;
            const double w = x / kHalf;
            const double window = std::fabs(w) < 1.0 ? besselI0(kBeta * std::sqrt(1.0 - w * w)) / norm : 0.0;
            const double sinc = std::fabs(x) < 1e-9 ? 1.0 : std::sin(kPi * x) / (kPi * x);
            mSinc[static_cast<size_t>(p) * kTaps + t] = static_cast<float>(sinc * window);
        }
    }
    configure(48000, PlayoutTuning{});
}

void PlayoutBuffer::configure(int32_t outputRate, const PlayoutTuning &tuning) {
    setTuning(tuning);
    mDecoder.initDecoder(48000, 2);
    mBaseRatio = 48000.0 / static_cast<double>(outputRate > 0 ? outputRate : 48000);
    mCorrection = mCorrectionTarget = 0.0;
    std::fill(mIn.begin(), mIn.end(), 0.0f);
    mInCount = kHalf;
    mInPos = static_cast<double>(kHalf - 1);
    mGain = mGainTarget = 0.0f;
    mDipCount = mDipPos = 0;
    enterPriming();
}

void PlayoutBuffer::setTuning(const PlayoutTuning &t) {
    mMargin.store(std::clamp(t.marginFrames, 0.0f, 20.0f), std::memory_order_relaxed);
    mHoldSeconds.store(std::clamp(t.holdSeconds, 5, kMaxHoldSeconds), std::memory_order_relaxed);
}

// ---------------------------------------------------------------- hilo de red

void PlayoutBuffer::writeSlot(int64_t seq, const uint8_t *data, uint16_t bytes, bool pcm, bool recovered) {
    Slot &s = mSlots[static_cast<size_t>(seq % kSlots)];
    s.seq.store(-1, std::memory_order_relaxed);
    std::atomic_thread_fence(std::memory_order_release);
    std::memcpy(s.data.data(), data, bytes);
    s.bytes = bytes;
    s.pcm = pcm;
    s.recovered = recovered;
    s.seq.store(seq, std::memory_order_release);
}

void PlayoutBuffer::pushPacket(const WirePacketHeader &hdr, const uint8_t *curr, const uint8_t *prev,
                               uint64_t arrivalUs) {
    if (!curr || hdr.currPayloadBytes == 0 || hdr.currPayloadBytes > kMaxPayload) return;
    const auto seq = static_cast<int64_t>(hdr.sequence);
    int64_t highest = mHighest.load(std::memory_order_relaxed);
    const bool pcm = (hdr.flags & kFlagUncompressedPcm) != 0;

    if (highest >= 0 && (seq > highest + kForeignJump || seq < highest - kSlots)) {
        // Tres seguidos fuera de rango = el servidor se reinició. Uno suelto se ignora.
        if (++mForeign < 3) return;
        mEpoch.fetch_add(1, std::memory_order_acq_rel);
        highest = -1;
    }
    mForeign = 0;

    if (mLastArrivalSeq >= 0 && seq > mLastArrivalSeq && seq - mLastArrivalSeq < 40) {
        const double expected = static_cast<double>(seq - mLastArrivalSeq) * kFrameMs;
        const double actual = static_cast<double>(static_cast<int64_t>(arrivalUs - mLastArrivalUs)) * 0.001;
        const float j = mJitterMs.load(std::memory_order_relaxed);
        mJitterMs.store(j + (static_cast<float>(std::fabs(actual - expected)) - j) / 32.0f,
                        std::memory_order_relaxed);
    }
    mLastArrivalSeq = seq;
    mLastArrivalUs = arrivalUs;

    if (mSlots[static_cast<size_t>(seq % kSlots)].seq.load(std::memory_order_relaxed) != seq) {
        writeSlot(seq, curr, hdr.currPayloadBytes, pcm, false);
    }
    if ((hdr.flags & kFlagHasPrevRedundancy) && prev && seq > 0 && hdr.prevPayloadBytes > 0 &&
        hdr.prevPayloadBytes <= kMaxPayload &&
        mSlots[static_cast<size_t>((seq - 1) % kSlots)].seq.load(std::memory_order_relaxed) != seq - 1) {
        writeSlot(seq - 1, prev, hdr.prevPayloadBytes, pcm, true);
    }
    if (seq > highest) mHighest.store(seq, std::memory_order_release);
}

// -------------------------------------------------------------- hilo de audio

bool PlayoutBuffer::readSlot(int64_t seq) {
    Slot &s = mSlots[static_cast<size_t>(seq % kSlots)];
    if (s.seq.load(std::memory_order_acquire) != seq) return false;
    mPayloadBytes = std::min<int32_t>(s.bytes, kMaxPayload);
    mPayloadPcm = s.pcm;
    mPayloadRecovered = s.recovered;
    std::memcpy(mPayload.data(), s.data.data(), static_cast<size_t>(mPayloadBytes));
    std::atomic_thread_fence(std::memory_order_acquire);
    return s.seq.load(std::memory_order_relaxed) == seq; // nadie la reescribió mientras se copiaba
}

void PlayoutBuffer::enterPriming() {
    mPlaying = false;
    mPrimeFrom = -1;
    mRun = 0;
    mGainTarget = 0.0f;
    mAheadSum = 0.0;
    mAheadCount = 0;
    mAheadMin = kSlots;
    mFetches = 0;
    mPlayingFlag.store(false, std::memory_order_relaxed);
}

int32_t PlayoutBuffer::primeFrames() const {
    if (mDipCount == 0) return 4; // 10 ms hasta conocer la red
    const float worst = *std::max_element(mDips.begin(), mDips.begin() + mDipCount);
    return std::clamp(static_cast<int32_t>(std::ceil(mMargin.load(std::memory_order_relaxed) + worst)) + 1, 2, 48);
}

void PlayoutBuffer::decodeCurrent(float *dst) {
    bool ok = false;
    if (mPayloadPcm) {
        if (mPayloadBytes == kFrame * 4) {
            for (int32_t i = 0; i < kFrame * 2; ++i) {
                int16_t v = 0;
                std::memcpy(&v, mPayload.data() + static_cast<size_t>(i) * 2, 2);
                dst[i] = static_cast<float>(v) * (1.0f / 32767.0f);
            }
            ok = true;
        }
    } else {
        ok = mDecoder.decode(mPayload.data(), mPayloadBytes, dst, kFrame) == kFrame;
    }
    if (!ok) std::memset(dst, 0, sizeof(float) * kFrame * 2);
    mLastPcm = mPayloadPcm;
    if (mBlendNext) {
        for (int32_t i = 0; i < kFrame; ++i) {
            const float t = static_cast<float>(i + 1) / kFrame;
            dst[i * 2] = mBlend[i * 2] + t * (dst[i * 2] - mBlend[i * 2]);
            dst[i * 2 + 1] = mBlend[i * 2 + 1] + t * (dst[i * 2 + 1] - mBlend[i * 2 + 1]);
        }
        mBlendNext = false;
    }
    std::memcpy(mLast.data(), dst, sizeof(float) * kFrame * 2);
}

void PlayoutBuffer::conceal(float *dst) {
    if (!mLastPcm) {
        if (mDecoder.decodeLostFrame(dst, kFrame) != kFrame) std::memset(dst, 0, sizeof(float) * kFrame * 2);
        return;
    }
    // Sin códec no hay PLC: se refleja la última trama, que empalma sin salto, y se atenúa.
    for (int32_t i = 0; i < kFrame; ++i) {
        dst[i * 2] = mLast[(kFrame - 1 - i) * 2] * 0.8f;
        dst[i * 2 + 1] = mLast[(kFrame - 1 - i) * 2 + 1] * 0.8f;
    }
    std::memcpy(mLast.data(), dst, sizeof(float) * kFrame * 2);
    for (int32_t i = 0; i < kFrame; ++i) {
        mBlend[i * 2] = mLast[(kFrame - 1 - i) * 2];
        mBlend[i * 2 + 1] = mLast[(kFrame - 1 - i) * 2 + 1];
    }
    mBlendNext = true;
}

void PlayoutBuffer::closeWindow() {
    if (mAheadCount < kWindowFetches / 2) return;
    const double avg = mAheadSum / mAheadCount;
    const auto dip = static_cast<float>(std::clamp(avg - mAheadMin, 0.0, 40.0));
    const int32_t hold = mHoldSeconds.load(std::memory_order_relaxed);
    if (mDipPos >= hold) mDipPos = 0;
    mDips[mDipPos] = dip;
    mDipPos = (mDipPos + 1) % hold;
    mDipCount = std::min(std::max(mDipCount, mDipPos == 0 ? hold : mDipPos), hold);

    const float worst = *std::max_element(mDips.begin(), mDips.begin() + mDipCount);
    const double target = mMargin.load(std::memory_order_relaxed) + worst;
    double error = avg - target;
    if (error > 8.0) {
        // Demasiado retraso acumulado para recuperarlo por velocidad: se salta con fundido.
        const auto jump = static_cast<int64_t>(error);
        conceal(mBlend.data());
        mBlendNext = true;
        mNext += jump;
        error -= static_cast<double>(jump);
    }
    mCorrectionTarget = std::clamp(0.001 * error, -kMaxCorrection, kMaxCorrection);
    mBufferMs.store(static_cast<float>((avg + 1.0) * kFrameMs), std::memory_order_relaxed);
    mTargetMs.store(static_cast<float>((target + 1.0) * kFrameMs), std::memory_order_relaxed);
    mAheadSum = 0.0;
    mAheadCount = 0;
    mAheadMin = kSlots;
}

void PlayoutBuffer::fetchFrame(float *dst) {
    const int32_t epoch = mEpoch.load(std::memory_order_acquire);
    if (epoch != mSeenEpoch) {
        mSeenEpoch = epoch;
        enterPriming();
    }
    const int64_t highest = mHighest.load(std::memory_order_acquire);

    if (!mPlaying) {
        std::memset(dst, 0, sizeof(float) * kFrame * 2);
        mGain = 0.0f;
        if (highest < 0) return;
        if (mPrimeFrom < 0 || highest < mPrimeFrom) mPrimeFrom = highest;
        const int32_t need = primeFrames();
        if (highest - mPrimeFrom + 1 < need) return;
        mNext = highest - need + 1;
        mPlaying = true;
        mBlendNext = false;
        mDecoder.resetDecoder();
        mPlayingFlag.store(true, std::memory_order_relaxed);
    }

    const int64_t ahead = highest - mNext;
    if (ahead >= kSlots - 4) {
        // Llegó una ráfaga enorme tras un corte: esas tramas ya no sirven en vivo.
        mDropouts.fetch_add(1, std::memory_order_relaxed);
        std::memset(dst, 0, sizeof(float) * kFrame * 2);
        enterPriming();
        return;
    }

    if (ahead >= 0) {
        mAheadSum += static_cast<double>(ahead);
        mAheadCount++;
        mAheadMin = std::min(mAheadMin, static_cast<int32_t>(ahead));
    }

    if (ahead >= 0 && readSlot(mNext)) {
        decodeCurrent(dst);
        mNext++;
        mRun = 0;
        mGainTarget = 1.0f;
        mPlayed.fetch_add(1, std::memory_order_relaxed);
        if (mPayloadRecovered) mRecovered.fetch_add(1, std::memory_order_relaxed);
    } else {
        conceal(dst);
        if (mRun++ == 0) mDropouts.fetch_add(1, std::memory_order_relaxed);
        if (ahead > 0) {
            mLost.fetch_add(1, std::memory_order_relaxed);
            mNext++;
        } else {
            // La trama aún puede llegar: no se avanza, y el colchón crece justo lo que faltó.
            mLate.fetch_add(1, std::memory_order_relaxed);
            mAheadMin = std::min(mAheadMin, -mRun);
        }
        if (mRun >= 3) mGainTarget = 0.0f;
    }

    for (int32_t i = 0; i < kFrame; ++i) {
        if (mGain < mGainTarget) mGain = std::min(mGainTarget, mGain + kFadeInStep);
        else if (mGain > mGainTarget) mGain = std::max(mGainTarget, mGain - kFadeOutStep);
        dst[i * 2] *= mGain;
        dst[i * 2 + 1] *= mGain;
    }

    if (mRun > kMaxConcealRun) {
        enterPriming();
        return;
    }
    if (++mFetches >= kWindowFetches) {
        mFetches = 0;
        closeWindow();
    }
}

void PlayoutBuffer::render(float *out, int32_t frames, int32_t channels) {
    if (!out || frames <= 0 || channels <= 0) return;
    for (int32_t n = 0; n < frames; ++n) {
        auto idx = static_cast<int32_t>(mInPos);
        while (idx + kHalf >= mInCount) {
            const int32_t keepFrom = std::max(0, idx - (kHalf - 1));
            if (keepFrom > 0) {
                std::memmove(mIn.data(), mIn.data() + static_cast<size_t>(keepFrom) * 2,
                             sizeof(float) * static_cast<size_t>(mInCount - keepFrom) * 2);
                mInCount -= keepFrom;
                mInPos -= keepFrom;
                idx -= keepFrom;
            }
            fetchFrame(mIn.data() + static_cast<size_t>(mInCount) * 2);
            mInCount += kFrame;
        }

        const double frac = mInPos - idx;
        const double phase = frac * kPhases;
        const auto p = static_cast<int32_t>(phase);
        const auto mix = static_cast<float>(phase - p);
        const float *h0 = mSinc.data() + static_cast<size_t>(p) * kTaps;
        const float *h1 = h0 + kTaps;
        const float *x = mIn.data() + static_cast<size_t>(idx - (kHalf - 1)) * 2;
        float l = 0.0f, r = 0.0f;
        for (int32_t t = 0; t < kTaps; ++t) {
            const float h = h0[t] + mix * (h1[t] - h0[t]);
            l += h * x[t * 2];
            r += h * x[t * 2 + 1];
        }

        float *o = out + static_cast<size_t>(n) * static_cast<size_t>(channels);
        if (channels == 1) {
            o[0] = 0.5f * (l + r);
        } else {
            o[0] = l;
            o[1] = r;
            for (int32_t c = 2; c < channels; ++c) o[c] = 0.0f;
        }

        mCorrection += 0.0002 * (mCorrectionTarget - mCorrection);
        mInPos += mBaseRatio * (1.0 + mCorrection);
    }
    mPpm.store(static_cast<float>(mCorrection * 1e6), std::memory_order_relaxed);
}

PlayoutStats PlayoutBuffer::stats() const {
    PlayoutStats s;
    s.framesPlayed = mPlayed.load(std::memory_order_relaxed);
    s.framesLost = mLost.load(std::memory_order_relaxed);
    s.framesLate = mLate.load(std::memory_order_relaxed);
    s.framesRecovered = mRecovered.load(std::memory_order_relaxed);
    s.dropouts = mDropouts.load(std::memory_order_relaxed);
    s.bufferMs = mBufferMs.load(std::memory_order_relaxed);
    s.targetMs = mTargetMs.load(std::memory_order_relaxed);
    s.jitterMs = mJitterMs.load(std::memory_order_relaxed);
    s.correctionPpm = mPpm.load(std::memory_order_relaxed);
    s.playing = mPlayingFlag.load(std::memory_order_relaxed);
    return s;
}

} // namespace monitoreo
