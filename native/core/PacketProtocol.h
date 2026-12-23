#pragma once

#include <cstdint>
#include <cstring>

namespace monitoreo {

static constexpr uint32_t kPacketMagic = 0x4D534330u; // "MSC0"
static constexpr uint8_t kPacketVersion = 1;
static constexpr uint8_t kFlagHasPrevRedundancy = 0x01;
static constexpr uint8_t kFlagUncompressedPcm = 0x02;
/** Tras las dos tramas va un bloque de medidores: 1 byte con la cantidad y 1 byte por canal. */
static constexpr uint8_t kFlagHasMeters = 0x04;
static constexpr uint16_t kDefaultUdpPort = 9940;

static constexpr uint32_t kKeepAliveMagic = 0x4D534B31u; // "MSK1" músico -> servidor
static constexpr uint32_t kEchoMagic = 0x4D534531u;      // "MSE1" servidor -> músico

#pragma pack(push, 1)
struct WirePacketHeader {
    uint32_t magic = kPacketMagic;
    uint8_t version = kPacketVersion;
    uint8_t mixId = 0;
    uint8_t flags = 0;
    uint8_t frameSamplesCode = 120; // 120 = 2.5 ms @ 48 kHz
    uint32_t sequence = 0;
    uint64_t senderTimeUs = 0;
    uint16_t currPayloadBytes = 0;
    uint16_t prevPayloadBytes = 0;
};

/**
 * El músico lo envía cada 250 ms. Con él el servidor aprende (y actualiza, si cambia de red)
 * la dirección a la que mandar audio, así el teléfono nunca necesita abrir puertos.
 */
struct KeepAlivePacket {
    uint32_t magic = kKeepAliveMagic;
    uint8_t version = kPacketVersion;
    /** 1 si el equipo sabe contar sus tropiezos. Una versión vieja manda 0: "no se sabe". */
    uint8_t deviceGlitchesKnown = 0;
    /** Veces que el equipo no entregó el sonido a tiempo a su salida. No dependen de la red. */
    uint16_t deviceGlitches = 0;
    uint64_t token = 0;
    uint64_t clientTimeUs = 0;
    uint32_t framesPlayed = 0;
    uint32_t framesLost = 0;
    uint32_t framesRecovered = 0;
    uint32_t dropouts = 0;
    uint16_t bufferMsX10 = 0;
    uint16_t jitterMsX10 = 0;
    uint16_t outputLatencyMsX10 = 0;
    uint16_t rttMsX10 = 0;
};

struct EchoPacket {
    uint32_t magic = kEchoMagic;
    uint8_t version = kPacketVersion;
    uint8_t reserved[3] = {0, 0, 0};
    uint64_t clientTimeUs = 0;
};
#pragma pack(pop)

static_assert(sizeof(WirePacketHeader) == 24, "WirePacketHeader debe medir exactamente 24 bytes");
static_assert(sizeof(KeepAlivePacket) == 48, "KeepAlivePacket debe medir exactamente 48 bytes");
static_assert(sizeof(EchoPacket) == 16, "EchoPacket debe medir exactamente 16 bytes");

/** Nivel 0..1 -> 1 byte con 0.5 dB por paso (0 = silencio, 255 = 0 dBFS). */
uint8_t encodeMeter(float peak);
float decodeMeter(uint8_t code);

inline bool parsePacketHeader(const uint8_t *data, int32_t size, WirePacketHeader &out) {
    if (!data || size < static_cast<int32_t>(sizeof(WirePacketHeader))) return false;
    std::memcpy(&out, data, sizeof(WirePacketHeader));
    if (out.magic != kPacketMagic || out.version != kPacketVersion) return false;
    const int32_t expected = static_cast<int32_t>(sizeof(WirePacketHeader)) +
                             static_cast<int32_t>(out.currPayloadBytes) +
                             static_cast<int32_t>(out.prevPayloadBytes);
    return size >= expected;
}

} // namespace monitoreo
