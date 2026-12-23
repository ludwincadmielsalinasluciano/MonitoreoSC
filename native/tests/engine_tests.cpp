#include "../core/ClockFollower.h"
#include "../core/Dsp.h"
#include "../core/JitterBuffer.h"
#include "../core/MonitorMixer.h"
#include "../core/OpusCodec.h"
#include "../core/PacketProtocol.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

namespace {

int gChecks = 0;
int gFailures = 0;

void check(bool cond, const char *msg) {
    gChecks++;
    if (!cond) {
        gFailures++;
        std::fprintf(stderr, "[FALLO] %s\n", msg);
    }
}

void testClockFollower() {
    monitoreo::ClockFollower cf(48000);
    cf.configure(48000, 44100, 1024);

    static int64_t fakeNanos = 0;
    fakeNanos = 0;
    cf.setClockForTests([]() { return fakeNanos; });

    const int32_t masterBlock = 128;
    std::vector<float> in(masterBlock * 2, 0.25f);
    std::vector<float> out(256 * 2, 0.0f);

    // Simula ~10 s con deriva leve (+120 ppm).
    double slaveAccum = 0.0;
    const double slavePerMaster = (44100.0 / 48000.0) * (1.0 - 0.00012);
    for (int step = 0; step < 3750; ++step) {
        cf.push(in.data(), masterBlock);
        fakeNanos += static_cast<int64_t>((128.0 / 48000.0) * 1e9);
        slaveAccum += masterBlock * slavePerMaster;
        while (slaveAccum >= 128.0) {
            cf.pull(out.data(), 128, 2);
            slaveAccum -= 128.0;
        }
    }
    const auto st = cf.stats();
    check(st.overruns == 0, "ClockFollower sin desbordes con 48k->44.1k y deriva");
    check(st.underruns == 0, "ClockFollower sin underruns despues de priming");
    check(std::fabs(st.fillFrames - st.targetFrames) < 512, "ClockFollower converge cerca del objetivo");
    std::printf("[OK] ClockFollower (fill=%lld, target=%lld, corr=%.1f ppm)\n",
                static_cast<long long>(st.fillFrames),
                static_cast<long long>(st.targetFrames),
                st.correctionPpm);
}

void testDspAndLimiter() {
    auto bq = monitoreo::StereoBiquad::bypassed();
    float l = 0.5f, r = -0.3f;
    bq.process(l, r);
    check(l == 0.5f && r == -0.3f, "StereoBiquad bypass exacto");

    auto hp = monitoreo::StereoBiquad::highPass(48000, 120.0f);
    float peak20 = 0.0f;
    for (int i = 0; i < 4800; ++i) {
        float x = std::sin(2.0f * 3.14159265f * 20.0f * static_cast<float>(i) / 48000.0f);
        float y = hp.processMono(x);
        if (i > 2400) peak20 = std::max(peak20, std::fabs(y));
    }
    check(peak20 < 0.1f, "HPF 120 Hz atenua 20 Hz significativamente");

    float hotL = 4.0f, hotR = -4.0f;
    monitoreo::SafetyLimiter::processStereo(hotL, hotR);
    check(hotL <= 1.0f && hotR >= -1.0f && hotL > 0.89f, "SafetyLimiter contiene +12 dB bajo 1.0");
    std::printf("[OK] DSP y SafetyLimiter (HPF20=%.4f, hot=%.4f)\n", peak20, hotL);
}

void testMonitorMixer() {
    monitoreo::MonitorMixer mixer;
    mixer.configure(48000, 4, 2, true, false);

    // Músico 0 solo escucha canal 0; músico 1 silencia canal 0.
    monitoreo::MonitorMixer::SendParams s{};
    s.gain = 0.8f; s.pan = 0.0f; s.solo = true;
    mixer.setSend(0, 0, s);

    monitoreo::MonitorMixer::SendParams m1{};
    m1.gain = 0.8f; m1.pan = 0.0f; m1.mute = true;
    mixer.setSend(1, 0, m1);
    for (int ch = 1; ch < 4; ++ch) {
        monitoreo::MonitorMixer::SendParams z{};
        z.gain = 0.0f;
        mixer.setSend(1, ch, z);
    }

    std::vector<float> ch0(128, 0.4f), zero(128, 0.0f);
    const float *ins[4] = {ch0.data(), zero.data(), zero.data(), zero.data()};
    std::vector<float> out0(256, 0.0f), out1(256, 0.0f);
    float *outs[2] = {out0.data(), out1.data()};

    mixer.processBlock(ins, outs, 128);
    check(mixer.outputPeak(0) > 0.05f, "MonitorMixer músico 0 recibe señal con solo");
    check(mixer.outputPeak(1) < 1e-6f, "MonitorMixer músico 1 en silencio con mute");

    // Activa DSP custom en músico 0 canal 0 sin afectar estabilidad.
    s.customDsp = true;
    mixer.setSend(0, 0, s);
    mixer.processBlock(ins, outs, 128);
    check(std::isfinite(mixer.outputPeak(0)), "MonitorMixer customDsp produce salida finita");
    std::printf("[OK] MonitorMixer (peak0=%.3f, peak1=%.6f)\n",
                mixer.outputPeak(0), mixer.outputPeak(1));
}

void testOpusRoundtrip() {
    monitoreo::OpusCodec enc, dec;
    check(enc.initEncoder(48000, 2, 160000, 5), "OpusCodec initEncoder 2.5ms");
    check(dec.initDecoder(48000, 2), "OpusCodec initDecoder 2.5ms");

    const int32_t frame = monitoreo::OpusCodec::kFrameSamples2_5ms;
    std::vector<float> pcm(frame * 2), decoded(frame * 2);
    uint8_t pkt[monitoreo::OpusCodec::kMaxPacketBytes];
    float energy = 0.0f;
    bool allFinite = true;
    int lastBytes = 0;

    for (int f = 0; f < 20; ++f) {
        for (int i = 0; i < frame; ++i) {
            const float t = static_cast<float>(f * frame + i) / 48000.0f;
            const float s = 0.4f * std::sin(2.0f * 3.14159265f * 1000.0f * t);
            pcm[i * 2] = s;
            pcm[i * 2 + 1] = -s;
        }
        lastBytes = enc.encode(pcm.data(), frame, pkt, sizeof(pkt));
        check(lastBytes > 0, "Opus encode devuelve bytes > 0");
        const int decSamples = dec.decode(pkt, lastBytes, decoded.data(), frame);
        check(decSamples == frame, "Opus decode devuelve 120 muestras");
        for (float v : decoded) {
            if (!std::isfinite(v)) allFinite = false;
            energy += v * v;
        }
    }

    const int plcSamples = dec.decodeLostFrame(decoded.data(), frame);
    check(plcSamples == frame, "Opus PLC devuelve 120 muestras");
    for (float v : decoded) {
        if (!std::isfinite(v)) allFinite = false;
    }
    check(allFinite && energy > 1.0f, "Opus ida/vuelta y PLC finitos con energía válida");
    std::printf("[OK] OpusCodec 2.5 ms (ultimo paquete=%d bytes, lookahead=%d muestras)\n",
                lastBytes, enc.lookaheadSamples());
}

void testJitterBufferRedundancy() {
    monitoreo::JitterBuffer jb(2.5);
    uint8_t payload[64];
    std::fill(std::begin(payload), std::end(payload), uint8_t(0xAA));

    // Simula 200 paquetes con 2% de pérdida aislada (cada 50 paquetes): N-1 debe recuperarlos todos.
    for (uint32_t seq = 0; seq < 200; ++seq) {
        if (seq > 0 && seq % 50 == 25) continue; // pérdida aislada
        monitoreo::WirePacketHeader hdr{};
        hdr.sequence = seq;
        hdr.senderTimeUs = static_cast<uint64_t>(seq) * 2500ULL;
        hdr.flags = seq > 0 ? monitoreo::kFlagHasPrevRedundancy : 0;
        hdr.currPayloadBytes = sizeof(payload);
        hdr.prevPayloadBytes = seq > 0 ? sizeof(payload) : 0;
        jb.pushPacket(hdr, payload, seq > 0 ? payload : nullptr,
                      hdr.senderTimeUs + (seq % 3 == 0 ? 500ULL : 0ULL));
    }
    auto st = jb.finalizeStats();
    check(st.recoveredByRedundancy == 4, "JitterBuffer recupera las 4 pérdidas aisladas con N-1");
    check(st.finalLostFrames == 0, "JitterBuffer deja 0 pérdidas finales tras recuperación N-1");

    // Ráfaga de 2 paquetes consecutivos perdidos -> 1 pérdida final inevitable.
    jb.reset();
    for (uint32_t seq = 0; seq < 40; ++seq) {
        if (seq == 15 || seq == 16) continue;
        monitoreo::WirePacketHeader hdr{};
        hdr.sequence = seq;
        hdr.senderTimeUs = static_cast<uint64_t>(seq) * 2500ULL;
        hdr.flags = seq > 0 ? monitoreo::kFlagHasPrevRedundancy : 0;
        hdr.currPayloadBytes = sizeof(payload);
        hdr.prevPayloadBytes = seq > 0 ? sizeof(payload) : 0;
        jb.pushPacket(hdr, payload, seq > 0 ? payload : nullptr, hdr.senderTimeUs);
    }
    auto burst = jb.finalizeStats();
    check(burst.recoveredByRedundancy == 1 && burst.finalLostFrames == 1,
          "JitterBuffer en ráfaga de 2 recupera 1 y reporta 1 pérdida final");
    std::printf("[OK] JitterBuffer N-1 (aisladas rec=%llu final=%llu; rafaga rec=%llu final=%llu)\n",
                static_cast<unsigned long long>(st.recoveredByRedundancy),
                static_cast<unsigned long long>(st.finalLostFrames),
                static_cast<unsigned long long>(burst.recoveredByRedundancy),
                static_cast<unsigned long long>(burst.finalLostFrames));
}

} // namespace

int main() {
    testClockFollower();
    testDspAndLimiter();
    testMonitorMixer();
    testOpusRoundtrip();
    testJitterBufferRedundancy();
    std::printf("\nResumen engine_tests: %d comprobaciones, %d fallos.\n", gChecks, gFailures);
    return gFailures == 0 ? 0 : 1;
}
