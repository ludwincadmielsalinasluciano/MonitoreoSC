#pragma once

#include <cstdint>
#include <cstring>

namespace monitoreo {

static constexpr uint32_t kPacketMagic = 0x4D534330u; // "MSC0"
static constexpr uint8_t kPacketVersion = 1;
static constexpr uint8_t kFlagHasPrevRedundancy = 0x01;
static constexpr uint8_t kFlagUncompressedPcm = 0x02;
static constexpr uint16_t kDefaultUdpPort = 9940;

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
#pragma pack(pop)

static_assert(sizeof(WirePacketHeader) == 24, "WirePacketHeader debe medir exactamente 24 bytes");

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
