#pragma once

#include "PacketProtocol.h"

#include <array>
#include <cstdint>
#include <vector>

namespace monitoreo {

struct JitterStats {
    uint64_t packetsReceived = 0;
    uint64_t uniqueFramesPresent = 0;
    uint64_t grossLostFrames = 0;
    uint64_t recoveredByRedundancy = 0;
    uint64_t finalLostFrames = 0;
    uint64_t duplicatePackets = 0;
    uint64_t lateOrOutOfOrder = 0;
    double meanJitterMs = 0.0;
    double maxJitterMs = 0.0;
    double p999JitterMs = 0.0;
    double grossLossPct = 0.0;
    double finalLossPct = 0.0;
    int32_t recommendedBufferFrames = 4; // en tramas de 2.5 ms
};

/**
 * Colchón adaptativo con ventana circular de 64 tramas (160 ms @ 2.5 ms)
 * y recuperación automática de pérdidas aisladas mediante copia redundante N-1.
 */
class JitterBuffer {
public:
    static constexpr size_t kWindowSize = 64;
    static constexpr size_t kMaxPayloadBytes = 1400;

    explicit JitterBuffer(double nominalFrameMs = 2.5);

    void reset();

    /** Inserta un paquete recibido (con copia opcional N-1) en el instante `arrivalUs`. */
    void pushPacket(const WirePacketHeader &hdr,
                    const uint8_t *currPayload,
                    const uint8_t *prevPayload,
                    uint64_t arrivalUs);

    /**
     * Extrae la siguiente trama lista para reproducir.
     * Devuelve true si la trama estuvo presente (directa o recuperada por N-1);
     * false si se perdió definitivamente (aplicar PLC).
     */
    bool popFrame(uint32_t sequence, uint8_t *outPayload, uint16_t &outBytes, bool &wasRecovered);

    /** Cierra el contabilizado de las tramas que quedaron dentro de la ventana y devuelve estadísticas. */
    JitterStats finalizeStats();

    JitterStats currentStats() const;

private:
    struct Slot {
        bool occupied = false;
        bool recovered = false;
        uint32_t seq = 0;
        uint16_t bytes = 0;
        std::array<uint8_t, kMaxPayloadBytes> payload{};
    };

    void flushBefore(uint32_t newSeq);
    void recordSlotResult(const Slot &slot);

    double mNominalFrameMs = 2.5;
    bool mStarted = false;
    uint32_t mFirstSeq = 0;
    uint32_t mHighestSeq = 0;
    uint32_t mExpectedNextSeq = 0;
    int64_t mBaseOffsetUs = 0; // arrivalUs - expectedSenderUs para medir variación relativa
    bool mHasBaseOffset = false;

    std::array<Slot, kWindowSize> mSlots{};
    std::vector<double> mJitterSamplesMs;

    uint64_t mPacketsReceived = 0;
    uint64_t mDuplicatePackets = 0;
    uint64_t mLateOrOutOfOrder = 0;
    uint64_t mUniqueFramesPresent = 0;
    uint64_t mRecoveredByRedundancy = 0;
    uint64_t mGrossLostFrames = 0;
    uint64_t mFinalLostFrames = 0;
    double mSumJitterMs = 0.0;
    double mMaxJitterMs = 0.0;
};

} // namespace monitoreo
