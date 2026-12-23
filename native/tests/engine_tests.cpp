#include "../core/ClockFollower.h"
#include "../core/Dsp.h"
#include "../core/JitterBuffer.h"
#include "../core/MixEncoder.h"
#include "../core/MonitorMixer.h"
#include "../core/OpusCodec.h"
#include "../core/PacketProtocol.h"
#include "../core/PlayoutBuffer.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <chrono>
#include <cstdio>
#include <functional>
#include <memory>
#include <queue>
#include <random>
#include <thread>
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


// ------------------------------------------------------------------ mezclador

void testMixerParameterChangesAreClickFree() {
    monitoreo::MonitorMixer mixer;
    mixer.configure(48000, 1, 1, false, false);
    monitoreo::MonitorMixer::SendParams s{};
    s.gain = 0.7f;
    mixer.setSend(0, 0, s);

    std::vector<float> in(120), out(240);
    const float *ins[1] = {in.data()};
    float *outs[1] = {out.data()};
    float last = 0.0f, maxStep = 0.0f;
    int64_t n = 0;
    for (int b = 0; b < 400; ++b) {
        for (auto &v : in) v = 0.5f * std::sin(6.2831853f * 100.0f * static_cast<float>(n++) / 48000.0f);
        if (b % 40 == 20) {
            s.mute = !s.mute;
            mixer.setSend(0, 0, s);
        }
        mixer.processBlock(ins, outs, 120);
        for (int i = 0; i < 120; ++i) {
            if (b > 0 || i > 0) maxStep = std::max(maxStep, std::fabs(out[i * 2] - last));
            last = out[i * 2];
        }
    }
    // Un corte seco de esta señal daría saltos de hasta 0.25.
    check(maxStep < 0.012f, "Silenciar y activar no produce chasquidos");
    std::printf("[OK] Cambios de mezcla sin chasquidos (salto máximo %.4f)\n", maxStep);
}

void testMixerIsolationAndLimiter() {
    monitoreo::MonitorMixer mixer;
    mixer.configure(48000, 2, 2, false, false);
    monitoreo::MonitorMixer::MasterParams master{};
    master.limiterCeilingDb = -12.0f;
    master.gain = 8.0f;
    mixer.setMaster(0, master);
    std::vector<float> loud(120, 0.9f), nan(120, std::nanf(""));
    const float *ins[2] = {loud.data(), nan.data()};
    std::vector<float> a(240), b(240);
    float *outs[2] = {a.data(), b.data()};
    float peak = 0.0f;
    bool finite = true;
    for (int k = 0; k < 50; ++k) {
        mixer.processBlock(ins, outs, 120);
        for (float v : a) {
            peak = std::max(peak, std::fabs(v));
            finite = finite && std::isfinite(v);
        }
    }
    check(finite, "Un NaN del driver no llega al músico");
    check(peak <= 0.2513f, "El limitador de oído respeta el techo de -12 dBFS");

    mixer.setMusicianActive(1, false);
    mixer.processBlock(ins, outs, 120);
    check(std::all_of(b.begin(), b.end(), [](float v) { return v == 0.0f; }), "Un músico inactivo queda en silencio");
    std::printf("[OK] Limitador de oído (pico %.4f con techo de -12 dBFS)\n", peak);
}

void testEffectsAreStableAndDecay() {
    monitoreo::Reverb reverb;
    reverb.prepare(48000);
    reverb.configure(1.5f, 0.3f, 10.0f);
    monitoreo::StereoDelay delay;
    delay.prepare(48000);
    delay.configure(100.0f, 0.85f, 0.2f);
    std::vector<float> in(120, 0.0f), rv(240), dl(240);
    double early = 0.0, late = 0.0;
    float peakDelay = 0.0f;
    bool finite = true;
    for (int b = 0; b < 400 * 5; ++b) {
        std::fill(in.begin(), in.end(), 0.0f);
        if (b == 0) in[0] = 1.0f;
        reverb.processBlock(in.data(), rv.data(), 120);
        delay.processBlock(in.data(), dl.data(), 120);
        for (int i = 0; i < 240; ++i) {
            finite = finite && std::isfinite(rv[i]) && std::isfinite(dl[i]);
            peakDelay = std::max(peakDelay, std::fabs(dl[i]));
            if (b >= 40 && b < 120) early += static_cast<double>(rv[i]) * rv[i];
            if (b >= 640 && b < 720) late += static_cast<double>(rv[i]) * rv[i]; // 1.5 s después
        }
    }
    const double dropDb = 10.0 * std::log10(early / std::max(late, 1e-30));
    check(finite && peakDelay <= 1.0f, "Reverb y delay son estables");
    check(dropDb > 45.0 && dropDb < 90.0, "La reverb cae unos 60 dB en el tiempo pedido");
    std::printf("[OK] Reverb y delay (caída de %.0f dB en 1.5 s)\n", dropDb);
}

void testMixerConcurrentControl() {
    monitoreo::MonitorMixer mixer;
    mixer.configure(48000, 32, 16, false, false);
    std::atomic<bool> stop{false};
    std::thread control([&] {
        std::mt19937 rng(7);
        while (!stop.load()) {
            monitoreo::StripParams strip = monitoreo::StripParams::evaluationPreset();
            strip.lowGainDb = static_cast<float>(rng() % 12) - 6.0f;
            mixer.setSharedStrip(static_cast<int32_t>(rng() % 32), strip);
            monitoreo::MonitorMixer::SendParams s{};
            s.gain = static_cast<float>(rng() % 100) / 100.0f;
            s.solo = rng() % 8 == 0;
            s.customDsp = rng() % 4 == 0;
            mixer.setSend(static_cast<int32_t>(rng() % 16), static_cast<int32_t>(rng() % 32), s);
        }
    });
    std::vector<std::vector<float>> in(32, std::vector<float>(120, 0.1f)), out(16, std::vector<float>(240));
    const float *ins[32];
    float *outs[16];
    for (int i = 0; i < 32; ++i) ins[i] = in[i].data();
    for (int i = 0; i < 16; ++i) outs[i] = out[i].data();
    bool ok = true;
    for (int b = 0; b < 1500; ++b) {
        mixer.processBlock(ins, outs, 120);
        for (auto &o : out) for (float v : o) ok = ok && std::isfinite(v) && std::fabs(v) <= 1.0f;
    }
    stop.store(true);
    control.join();
    check(ok, "Cambiar la mezcla mientras suena no corrompe el audio");
    std::printf("[OK] Control concurrente del mezclador\n");
}

// ------------------------------------------------------------------- colchón

struct NetworkSim {
    double senderPpm = 0.0;
    int32_t outputRate = 48000;
    int32_t callbackFrames = 192;
    double seconds = 60.0;
    monitoreo::StreamCodec codec = monitoreo::StreamCodec::Pcm16;
    monitoreo::PlayoutTuning tuning;
    std::function<double(double)> delayMs = [](double) { return 1.0; }; // <0 = perdido
    std::function<uint32_t(uint32_t)> sequence = [](uint32_t i) { return i; };
    std::function<void(double, const float *, int32_t)> onAudio;
    std::function<void(double, const monitoreo::PlayoutStats &)> onStats;
};

/** Tiempo virtual: simula minutos de red en milisegundos y siempre da el mismo resultado. */
monitoreo::PlayoutStats simulate(const NetworkSim &sim) {
    auto buffer = std::make_unique<monitoreo::PlayoutBuffer>();
    buffer->configure(sim.outputRate, sim.tuning);
    monitoreo::MixEncoder encoder;
    encoder.configure(sim.codec, 160000, 0);

    struct Packet {
        double at;
        std::vector<uint8_t> data;
        bool operator<(const Packet &o) const { return at > o.at; }
    };
    std::priority_queue<Packet> inFlight;
    const double sendPeriod = 0.0025 / (1.0 + sim.senderPpm * 1e-6);
    double nextSend = 0.0;
    uint32_t index = 0;
    int64_t sample = 0;
    std::vector<float> pcm(240), out(static_cast<size_t>(sim.callbackFrames) * 2);
    uint8_t packet[monitoreo::MixEncoder::kMaxDatagram];
    double nextStats = 1.0;

    for (int64_t cb = 0;; ++cb) {
        const double now = 0.02 + static_cast<double>(cb) * sim.callbackFrames / sim.outputRate;
        if (now > sim.seconds) break;
        while (nextSend <= now) {
            for (int i = 0; i < 120; ++i) {
                const float v = 0.5f * static_cast<float>(std::sin(6.283185307179586 * 440.0 * static_cast<double>(sample++) / 48000.0));
                pcm[i * 2] = pcm[i * 2 + 1] = v;
            }
            const int32_t bytes = encoder.buildPacket(pcm.data(), 0, sim.sequence(index), static_cast<uint64_t>(nextSend * 1e6),
                                                      nullptr, 0, packet, sizeof(packet));
            const double d = sim.delayMs(nextSend);
            if (d >= 0.0) inFlight.push({nextSend + d * 0.001, std::vector<uint8_t>(packet, packet + bytes)});
            ++index;
            nextSend += sendPeriod;
        }
        while (!inFlight.empty() && inFlight.top().at <= now) {
            const Packet &p = inFlight.top();
            monitoreo::WirePacketHeader h;
            if (monitoreo::parsePacketHeader(p.data.data(), static_cast<int32_t>(p.data.size()), h)) {
                const uint8_t *curr = p.data.data() + sizeof(h);
                buffer->pushPacket(h, curr, h.prevPayloadBytes ? curr + h.currPayloadBytes : nullptr,
                                   static_cast<uint64_t>(p.at * 1e6));
            }
            inFlight.pop();
        }
        buffer->render(out.data(), sim.callbackFrames, 2);
        if (sim.onAudio) sim.onAudio(now, out.data(), sim.callbackFrames);
        if (sim.onStats && now >= nextStats) {
            nextStats += 1.0;
            sim.onStats(now, buffer->stats());
        }
    }
    return buffer->stats();
}

void testPlayoutCleanNetworkWithDrift() {
    for (const double ppm : {-120.0, 120.0}) {
        std::mt19937 rng(1);
        std::uniform_real_distribution<double> jitter(0.5, 2.0);
        NetworkSim sim;
        sim.senderPpm = ppm;
        sim.seconds = 300.0;
        sim.delayMs = [&](double) { return jitter(rng); };
        double sum = 0.0;
        int count = 0;
        sim.onStats = [&](double t, const monitoreo::PlayoutStats &st) {
            if (t > 120.0) {
                sum += st.correctionPpm;
                ++count;
            }
        };
        const auto s = simulate(sim);
        const double correction = sum / count; // el valor instantáneo oscila: lo que cuenta es la media
        check(s.dropouts == 0, "Red limpia con deriva de relojes: 0 cortes en 5 minutos");
        check(s.bufferMs < 13.0, "Red limpia: el colchón se queda por debajo de 13 ms");
        check(std::fabs(correction - ppm) < 30.0, "La corrección de velocidad sigue la deriva real");
        std::printf("[OK] Colchón, red limpia, deriva %+.0f ppm: %.1f ms, %lld cortes, corrección %+.0f ppm\n", ppm,
                    s.bufferMs, static_cast<long long>(s.dropouts), correction);
    }
}

void testPlayoutTypicalWifi() {
    std::mt19937 rng(42);
    std::exponential_distribution<double> tail(1.0 / 0.8);
    std::uniform_real_distribution<double> u(0.0, 1.0);
    NetworkSim sim;
    sim.seconds = 600.0;
    double stallUntil = 0.0;
    sim.delayMs = [&](double t) {
        if (u(rng) < 0.005) return -1.0; // 0.5 % de pérdida aislada
        if (u(rng) < 0.0004) stallUntil = t + 0.004 + 0.008 * u(rng); // la antena se ocupa 4 a 12 ms
        const double base = 1.0 + tail(rng);
        return t < stallUntil ? std::max(base, (stallUntil - t) * 1000.0 + 0.5) : base;
    };
    int64_t dropoutsAt60 = 0;
    sim.onStats = [&](double t, const monitoreo::PlayoutStats &s) {
        if (t < 60.5) dropoutsAt60 = s.dropouts;
    };
    const auto s = simulate(sim);
    const int64_t later = s.dropouts - dropoutsAt60;
    check(s.framesRecovered > 500, "La copia N-1 recupera las pérdidas aisladas");
    check(later <= 8, "WiFi típico: aprende la red y casi no corta después del primer minuto");
    check(s.bufferMs < 30.0, "WiFi típico: el colchón no crece sin control");
    std::printf("[OK] Colchón, WiFi típico 10 min: %.1f ms, %lld recuperadas, cortes %lld en el primer minuto y %lld después\n",
                s.bufferMs, static_cast<long long>(s.framesRecovered), static_cast<long long>(dropoutsAt60),
                static_cast<long long>(later));
}

void testPlayoutOutageFadesAndReturns() {
    for (const auto codec : {monitoreo::StreamCodec::Pcm16, monitoreo::StreamCodec::Opus}) {
        NetworkSim sim;
        sim.codec = codec;
        sim.seconds = 12.0;
        sim.delayMs = [](double t) { return t > 6.0 && t < 6.5 ? -1.0 : 1.0; };
        float last = 0.0f, maxStep = 0.0f, peakDuring = 0.0f, peakAfter = 0.0f;
        double backAt = 0.0;
        sim.onAudio = [&](double t, const float *x, int32_t n) {
            for (int32_t i = 0; i < n; ++i) {
                if (t > 1.0) maxStep = std::max(maxStep, std::fabs(x[i * 2] - last));
                last = x[i * 2];
                const float a = std::fabs(last);
                if (t > 6.15 && t < 6.5) peakDuring = std::max(peakDuring, a);
                if (t > 6.7) peakAfter = std::max(peakAfter, a);
                if (t > 6.5 && backAt == 0.0 && a > 0.3f) backAt = t;
            }
        };
        const auto s = simulate(sim);
        check(peakDuring < 1e-3f, "Con la red caída el sonido queda en silencio");
        check(peakAfter > 0.4f && backAt > 0.0 && backAt < 6.6, "Al volver la red el sonido regresa en menos de 100 ms");
        check(maxStep < 0.12f, "La caída y el regreso no producen chasquidos");
        check(s.dropouts <= 2, "Un corte de red cuenta como un solo corte");
        std::printf("[OK] Corte de red de 500 ms (%s): regresa a los %.0f ms, salto máximo %.3f\n",
                    codec == monitoreo::StreamCodec::Opus ? "Opus" : "PCM", (backAt - 6.5) * 1000.0, maxStep);
    }
}

void testPlayoutServerRestart() {
    NetworkSim sim;
    sim.seconds = 10.0;
    sim.sequence = [](uint32_t i) { return i < 2000 ? 5'000'000u + i : 100u + i; };
    float peakEnd = 0.0f;
    sim.onAudio = [&](double t, const float *x, int32_t n) {
        if (t > 9.0) for (int32_t i = 0; i < n; ++i) peakEnd = std::max(peakEnd, std::fabs(x[i * 2]));
    };
    const auto s = simulate(sim);
    check(s.playing && peakEnd > 0.4f, "Si el servidor se reinicia, el músico vuelve a escuchar solo");
    std::printf("[OK] Reinicio del servidor\n");
}

void testPlayout44100() {
    NetworkSim sim;
    sim.outputRate = 44100;
    sim.callbackFrames = 480;
    sim.seconds = 60.0;
    int64_t crossings = 0, samples = 0;
    float last = 0.0f;
    sim.onAudio = [&](double t, const float *x, int32_t n) {
        if (t < 10.0) return;
        for (int32_t i = 0; i < n; ++i) {
            if (last <= 0.0f && x[i * 2] > 0.0f) ++crossings;
            last = x[i * 2];
            ++samples;
        }
    };
    const auto s = simulate(sim);
    const double hz = static_cast<double>(crossings) * 44100.0 / static_cast<double>(samples);
    check(s.dropouts == 0 && std::fabs(hz - 440.0) < 1.0, "En un teléfono a 44.1 kHz el tono no cambia de altura");
    std::printf("[OK] Salida a 44.1 kHz: tono medido %.2f Hz, colchón %.1f ms\n", hz, s.bufferMs);
}

} // namespace

int main() {
    testClockFollower();
    testDspAndLimiter();
    testMonitorMixer();
    testOpusRoundtrip();
    testJitterBufferRedundancy();
    testMixerParameterChangesAreClickFree();
    testMixerIsolationAndLimiter();
    testEffectsAreStableAndDecay();
    testMixerConcurrentControl();
    testPlayoutCleanNetworkWithDrift();
    testPlayoutTypicalWifi();
    testPlayoutOutageFadesAndReturns();
    testPlayoutServerRestart();
    testPlayout44100();
    std::printf("\nResumen engine_tests: %d comprobaciones, %d fallos.\n", gChecks, gFailures);
    return gFailures == 0 ? 0 : 1;
}
