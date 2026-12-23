#include "OpusCodec.h"

#include <opus.h>

namespace monitoreo {

OpusCodec::~OpusCodec() {
    close();
}

bool OpusCodec::initEncoder(int32_t sampleRate, int32_t channels, int32_t bitrateBps, int32_t complexity) {
    if (mEncoder) {
        opus_encoder_destroy(mEncoder);
        mEncoder = nullptr;
    }
    int err = OPUS_OK;
    mEncoder = opus_encoder_create(sampleRate, channels, OPUS_APPLICATION_RESTRICTED_LOWDELAY, &err);
    if (err != OPUS_OK || !mEncoder) {
        mEncoder = nullptr;
        return false;
    }
    mSampleRate = sampleRate;
    mChannels = channels;
    opus_encoder_ctl(mEncoder, OPUS_SET_BITRATE(bitrateBps));
    opus_encoder_ctl(mEncoder, OPUS_SET_COMPLEXITY(complexity));
    opus_encoder_ctl(mEncoder, OPUS_SET_SIGNAL(OPUS_SIGNAL_MUSIC));
    opus_encoder_ctl(mEncoder, OPUS_SET_VBR(0)); // CBR predecible para red WiFi local.
    return true;
}

bool OpusCodec::initDecoder(int32_t sampleRate, int32_t channels) {
    if (mDecoder) {
        opus_decoder_destroy(mDecoder);
        mDecoder = nullptr;
    }
    int err = OPUS_OK;
    mDecoder = opus_decoder_create(sampleRate, channels, &err);
    if (err != OPUS_OK || !mDecoder) {
        mDecoder = nullptr;
        return false;
    }
    mSampleRate = sampleRate;
    mChannels = channels;
    return true;
}

void OpusCodec::close() {
    if (mEncoder) {
        opus_encoder_destroy(mEncoder);
        mEncoder = nullptr;
    }
    if (mDecoder) {
        opus_decoder_destroy(mDecoder);
        mDecoder = nullptr;
    }
}

int32_t OpusCodec::encode(const float *pcmInterleaved, int32_t frameSamples,
                          uint8_t *outPacket, int32_t maxBytes) {
    if (!mEncoder || !pcmInterleaved || !outPacket) return -1;
    return opus_encode_float(mEncoder, pcmInterleaved, frameSamples, outPacket, maxBytes);
}

int32_t OpusCodec::decode(const uint8_t *packet, int32_t packetBytes,
                          float *outPcm, int32_t frameSamples) {
    if (!mDecoder || !packet || packetBytes <= 0 || !outPcm) return -1;
    return opus_decode_float(mDecoder, packet, packetBytes, outPcm, frameSamples, 0);
}

int32_t OpusCodec::decodeLostFrame(float *outPcm, int32_t frameSamples) {
    if (!mDecoder || !outPcm) return -1;
    return opus_decode_float(mDecoder, nullptr, 0, outPcm, frameSamples, 0);
}

void OpusCodec::resetDecoder() {
    if (mDecoder) opus_decoder_ctl(mDecoder, OPUS_RESET_STATE);
}

int32_t OpusCodec::lookaheadSamples() const {
    if (!mEncoder) return 0;
    opus_int32 delay = 0;
    if (opus_encoder_ctl(mEncoder, OPUS_GET_LOOKAHEAD(&delay)) != OPUS_OK) return 0;
    return static_cast<int32_t>(delay);
}

} // namespace monitoreo
