#pragma once

#include <cstdint>

struct OpusEncoder;
struct OpusDecoder;

namespace monitoreo {

/**
 * Envoltura ligera sobre libopus para monitoreo de baja latencia:
 *  - OPUS_APPLICATION_RESTRICTED_LOWDELAY
 *  - 48 kHz estéreo, tramas de 120 muestras (2.5 ms) o 240 muestras (5.0 ms).
 */
class OpusCodec {
public:
    static constexpr int32_t kDefaultSampleRate = 48000;
    static constexpr int32_t kDefaultChannels = 2;
    static constexpr int32_t kFrameSamples2_5ms = 120;
    static constexpr int32_t kFrameSamples5ms = 240;
    static constexpr int32_t kMaxPacketBytes = 1275;

    OpusCodec() = default;
    ~OpusCodec();

    OpusCodec(const OpusCodec &) = delete;
    OpusCodec &operator=(const OpusCodec &) = delete;

    bool initEncoder(int32_t sampleRate = kDefaultSampleRate,
                     int32_t channels = kDefaultChannels,
                     int32_t bitrateBps = 160000,
                     int32_t complexity = 5);
    bool initDecoder(int32_t sampleRate = kDefaultSampleRate,
                     int32_t channels = kDefaultChannels);

    void close();

    /** Codifica `frameSamples` muestras estéreo intercaladas en `outPacket`. Devuelve bytes o <0. */
    int32_t encode(const float *pcmInterleaved, int32_t frameSamples,
                   uint8_t *outPacket, int32_t maxBytes);

    /** Decodifica un paquete Opus en `outPcm`. Devuelve frames decodificados o <0. */
    int32_t decode(const uint8_t *packet, int32_t packetBytes,
                   float *outPcm, int32_t frameSamples);

    /** Ocultación de pérdidas nativa (PLC) cuando falta el paquete actual y su copia N-1. */
    int32_t decodeLostFrame(float *outPcm, int32_t frameSamples);

    /** Olvida el audio anterior sin reservar memoria (apto para el hilo de audio). */
    void resetDecoder();

    int32_t lookaheadSamples() const;

private:
    OpusEncoder *mEncoder = nullptr;
    OpusDecoder *mDecoder = nullptr;
    int32_t mSampleRate = kDefaultSampleRate;
    int32_t mChannels = kDefaultChannels;
};

} // namespace monitoreo
