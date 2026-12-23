#include "MixEncoder.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

uint8_t encodeMeter(float peak) {
    if (!(peak > 1e-6f)) return 0;
    const float steps = 255.0f + 40.0f * std::log10(peak); // 20*log10 / 0.5 dB
    return static_cast<uint8_t>(std::clamp(steps, 0.0f, 255.0f));
}

float decodeMeter(uint8_t code) {
    return code == 0 ? 0.0f : std::pow(10.0f, (static_cast<float>(code) - 255.0f) / 40.0f);
}

bool MixEncoder::configure(StreamCodec codec, int32_t bitrateBps, int32_t complexity) {
    mCodec = codec;
    mPrevBytes = 0;
    if (codec == StreamCodec::Pcm16) {
        mOpus.close();
        return true;
    }
    // Más de 400 kbps no cabría dos veces en un datagrama sin fragmentar.
    return mOpus.initEncoder(48000, 2, std::clamp(bitrateBps, 48000, 400000), std::clamp(complexity, 0, 10));
}

int32_t MixEncoder::buildPacket(const float *stereo, uint8_t mixId, uint32_t sequence, uint64_t nowUs,
                                const uint8_t *meters, int32_t meterCount, uint8_t *out, int32_t capacity) {
    if (!stereo || !out || capacity < kMaxDatagram) return 0;

    int32_t bytes = 0;
    if (mCodec == StreamCodec::Pcm16) {
        for (int32_t i = 0; i < kFrame * 2; ++i) {
            const auto v = static_cast<int16_t>(std::lrintf(std::clamp(stereo[i], -1.0f, 1.0f) * 32767.0f));
            std::memcpy(mCurr.data() + static_cast<size_t>(i) * 2, &v, 2);
        }
        bytes = kPcmBytes;
    } else {
        bytes = mOpus.encode(stereo, kFrame, mCurr.data(), static_cast<int32_t>(mCurr.size()));
        if (bytes <= 0) return 0;
    }

    const bool hasPrev = mPrevBytes > 0 && mPrevSeq + 1 == sequence;
    WirePacketHeader hdr;
    hdr.mixId = mixId;
    hdr.flags = static_cast<uint8_t>((hasPrev ? kFlagHasPrevRedundancy : 0) |
                                     (mCodec == StreamCodec::Pcm16 ? kFlagUncompressedPcm : 0) |
                                     (meters && meterCount > 0 ? kFlagHasMeters : 0));
    hdr.sequence = sequence;
    hdr.senderTimeUs = nowUs;
    hdr.currPayloadBytes = static_cast<uint16_t>(bytes);
    hdr.prevPayloadBytes = static_cast<uint16_t>(hasPrev ? mPrevBytes : 0);

    int32_t pos = 0;
    std::memcpy(out, &hdr, sizeof(hdr));
    pos += static_cast<int32_t>(sizeof(hdr));
    std::memcpy(out + pos, mCurr.data(), static_cast<size_t>(bytes));
    pos += bytes;
    if (hasPrev) {
        std::memcpy(out + pos, mPrev.data(), static_cast<size_t>(mPrevBytes));
        pos += mPrevBytes;
    }
    if (hdr.flags & kFlagHasMeters) {
        const int32_t count = std::min(meterCount, kMaxMeters);
        out[pos++] = static_cast<uint8_t>(count);
        std::memcpy(out + pos, meters, static_cast<size_t>(count));
        pos += count;
    }

    std::memcpy(mPrev.data(), mCurr.data(), static_cast<size_t>(bytes));
    mPrevBytes = bytes;
    mPrevSeq = sequence;
    return pos;
}

} // namespace monitoreo
