#include "JitterBuffer.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

JitterBuffer::JitterBuffer(double nominalFrameMs)
    : mNominalFrameMs(nominalFrameMs > 0.1 ? nominalFrameMs : 2.5) {
    reset();
}

void JitterBuffer::reset() {
    mStarted = false;
    mFirstSeq = 0;
    mHighestSeq = 0;
    mExpectedNextSeq = 0;
    mBaseOffsetUs = 0;
    mHasBaseOffset = false;
    for (auto &s : mSlots) s.occupied = false;
    mJitterSamplesMs.clear();
    mPacketsReceived = 0;
    mDuplicatePackets = 0;
    mLateOrOutOfOrder = 0;
    mUniqueFramesPresent = 0;
    mRecoveredByRedundancy = 0;
    mGrossLostFrames = 0;
    mFinalLostFrames = 0;
    mSumJitterMs = 0.0;
    mMaxJitterMs = 0.0;
}

void JitterBuffer::recordSlotResult(const Slot &slot) {
    if (slot.occupied) {
        mUniqueFramesPresent++;
        if (slot.recovered) {
            mRecoveredByRedundancy++;
            mGrossLostFrames++;
        }
    } else {
        mGrossLostFrames++;
        mFinalLostFrames++;
    }
}

void JitterBuffer::flushBefore(uint32_t newSeq) {
    while (static_cast<int32_t>(newSeq - mExpectedNextSeq) >= static_cast<int32_t>(kWindowSize)) {
        Slot &s = mSlots[mExpectedNextSeq % kWindowSize];
        if (s.occupied && s.seq != mExpectedNextSeq) {
            s.occupied = false;
        }
        recordSlotResult(s);
        s.occupied = false;
        mExpectedNextSeq++;
    }
}

void JitterBuffer::pushPacket(const WirePacketHeader &hdr,
                              const uint8_t *currPayload,
                              const uint8_t *prevPayload,
                              uint64_t arrivalUs) {
    mPacketsReceived++;
    const uint32_t seq = hdr.sequence;

    if (!mStarted) {
        mStarted = true;
        mFirstSeq = seq;
        mHighestSeq = seq;
        mExpectedNextSeq = seq;
    }

    // Medición de variación (jitter respecto al reloj del emisor / cadencia nominal).
    const int64_t offsetUs = static_cast<int64_t>(arrivalUs) - static_cast<int64_t>(hdr.senderTimeUs);
    if (!mHasBaseOffset) {
        mBaseOffsetUs = offsetUs;
        mHasBaseOffset = true;
    } else {
        // Seguimiento lento de la deriva de reloj; las desviaciones rápidas son jitter real.
        if (offsetUs < mBaseOffsetUs) {
            mBaseOffsetUs = offsetUs;
        }
        const double jitterMs = static_cast<double>(offsetUs - mBaseOffsetUs) * 0.001;
        mSumJitterMs += jitterMs;
        if (jitterMs > mMaxJitterMs) mMaxJitterMs = jitterMs;
        if (mJitterSamplesMs.size() < 300000) {
            mJitterSamplesMs.push_back(jitterMs);
        }
    }

    // Paquete más antiguo que la ventana ya contabilizada.
    if (static_cast<int32_t>(seq - mExpectedNextSeq) < 0) {
        mLateOrOutOfOrder++;
        return;
    }

    if (static_cast<int32_t>(seq - mHighestSeq) > 0) {
        mHighestSeq = seq;
    }

    flushBefore(seq);

    // 1) Almacenar la trama principal N.
    Slot &currSlot = mSlots[seq % kWindowSize];
    if (currSlot.occupied && currSlot.seq == seq && !currSlot.recovered) {
        mDuplicatePackets++;
    } else {
        const uint16_t copyBytes = static_cast<uint16_t>(
                std::min<size_t>(hdr.currPayloadBytes, kMaxPayloadBytes));
        currSlot.occupied = true;
        currSlot.recovered = false;
        currSlot.seq = seq;
        currSlot.bytes = copyBytes;
        if (currPayload && copyBytes > 0) {
            std::memcpy(currSlot.payload.data(), currPayload, copyBytes);
        }
    }

    // 2) Recuperar la trama N-1 si viene redundancia y no había llegado.
    const bool hasPrev = (hdr.flags & kFlagHasPrevRedundancy) != 0 &&
                         hdr.prevPayloadBytes > 0 && prevPayload != nullptr && seq > mFirstSeq;
    if (hasPrev) {
        const uint32_t prevSeq = seq - 1;
        if (static_cast<int32_t>(prevSeq - mExpectedNextSeq) >= 0) {
            Slot &prevSlot = mSlots[prevSeq % kWindowSize];
            if (!prevSlot.occupied || prevSlot.seq != prevSeq) {
                const uint16_t copyBytes = static_cast<uint16_t>(
                        std::min<size_t>(hdr.prevPayloadBytes, kMaxPayloadBytes));
                prevSlot.occupied = true;
                prevSlot.recovered = true;
                prevSlot.seq = prevSeq;
                prevSlot.bytes = copyBytes;
                std::memcpy(prevSlot.payload.data(), prevPayload, copyBytes);
            }
        }
    }
}

bool JitterBuffer::popFrame(uint32_t sequence, uint8_t *outPayload, uint16_t &outBytes, bool &wasRecovered) {
    Slot &s = mSlots[sequence % kWindowSize];
    if (s.occupied && s.seq == sequence) {
        outBytes = s.bytes;
        wasRecovered = s.recovered;
        if (outPayload && s.bytes > 0) {
            std::memcpy(outPayload, s.payload.data(), s.bytes);
        }
        recordSlotResult(s);
        s.occupied = false;
        if (sequence == mExpectedNextSeq) mExpectedNextSeq++;
        return true;
    }
    outBytes = 0;
    wasRecovered = false;
    mGrossLostFrames++;
    mFinalLostFrames++;
    if (sequence == mExpectedNextSeq) mExpectedNextSeq++;
    return false;
}

JitterStats JitterBuffer::finalizeStats() {
    if (mStarted) {
        while (static_cast<int32_t>(mHighestSeq - mExpectedNextSeq) >= 0) {
            Slot &s = mSlots[mExpectedNextSeq % kWindowSize];
            if (s.occupied && s.seq != mExpectedNextSeq) s.occupied = false;
            recordSlotResult(s);
            s.occupied = false;
            mExpectedNextSeq++;
        }
    }
    return currentStats();
}

JitterStats JitterBuffer::currentStats() const {
    JitterStats st;
    st.packetsReceived = mPacketsReceived;
    st.uniqueFramesPresent = mUniqueFramesPresent;
    st.grossLostFrames = mGrossLostFrames;
    st.recoveredByRedundancy = mRecoveredByRedundancy;
    st.finalLostFrames = mFinalLostFrames;
    st.duplicatePackets = mDuplicatePackets;
    st.lateOrOutOfOrder = mLateOrOutOfOrder;
    st.maxJitterMs = mMaxJitterMs;

    const uint64_t totalExpected = mUniqueFramesPresent + mFinalLostFrames;
    if (totalExpected > 0) {
        st.grossLossPct = 100.0 * static_cast<double>(mGrossLostFrames) / static_cast<double>(totalExpected);
        st.finalLossPct = 100.0 * static_cast<double>(mFinalLostFrames) / static_cast<double>(totalExpected);
    }

    if (!mJitterSamplesMs.empty()) {
        st.meanJitterMs = mSumJitterMs / static_cast<double>(mJitterSamplesMs.size());
        std::vector<double> sorted = mJitterSamplesMs;
        const size_t idx = std::min(sorted.size() - 1,
                                    static_cast<size_t>(std::floor(0.999 * static_cast<double>(sorted.size()))));
        std::nth_element(sorted.begin(), sorted.begin() + static_cast<ptrdiff_t>(idx), sorted.end());
        st.p999JitterMs = sorted[idx];
    }

    const int32_t needed = static_cast<int32_t>(std::ceil(st.p999JitterMs / mNominalFrameMs)) + 1;
    st.recommendedBufferFrames = std::clamp(needed, 2, 16);
    return st;
}

} // namespace monitoreo
