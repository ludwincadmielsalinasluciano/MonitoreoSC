#pragma once

#include "OpusCodec.h"
#include "PacketProtocol.h"

#include <array>
#include <cstdint>

namespace monitoreo {

enum class StreamCodec : int32_t { Opus = 0, Pcm16 = 1 };

/** Convierte la mezcla de un músico en paquetes UDP: trama actual + copia de la anterior. */
class MixEncoder {
public:
    static constexpr int32_t kFrame = OpusCodec::kFrameSamples2_5ms;
    static constexpr int32_t kPcmBytes = kFrame * 2 * 2;
    static constexpr int32_t kMaxMeters = 32;
    static constexpr int32_t kMaxDatagram =
            static_cast<int32_t>(sizeof(WirePacketHeader)) + kPcmBytes * 2 + 1 + kMaxMeters;

    bool configure(StreamCodec codec, int32_t bitrateBps, int32_t complexity);

    /** `stereo`: 120 muestras estéreo a 48 kHz. Devuelve los bytes escritos o 0 si falla. */
    int32_t buildPacket(const float *stereo, uint8_t mixId, uint32_t sequence, uint64_t nowUs,
                        const uint8_t *meters, int32_t meterCount, uint8_t *out, int32_t capacity);

private:
    StreamCodec mCodec = StreamCodec::Opus;
    OpusCodec mOpus;
    std::array<uint8_t, kPcmBytes> mCurr{};
    std::array<uint8_t, kPcmBytes> mPrev{};
    int32_t mPrevBytes = 0;
    uint32_t mPrevSeq = 0;
};

} // namespace monitoreo
