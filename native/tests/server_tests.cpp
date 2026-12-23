// Servidor completo y receptores reales por UDP en el mismo equipo. No abre ninguna salida de audio.
#include "../core/PlayoutBuffer.h"
#include "../net/UdpSocket.h"
#include "../platform/windows/AsioDevice.h"
#include "../server/MonitorServer.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <thread>
#include <vector>

#include <windows.h>

using namespace monitoreo;

namespace {

int gChecks = 0, gFailures = 0;
void check(bool ok, const char *msg) {
    ++gChecks;
    if (!ok) {
        ++gFailures;
        std::fprintf(stderr, "[FALLO] %s\n", msg);
    }
}

void sleepMs(int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }

/** Músico simulado: misma lógica de red y colchón que la app, con un "audífono" en memoria. */
class FakeMusician {
public:
    FakeMusician(uint16_t port, uint64_t token) : mToken(token) {
        mServer = UdpAddress::parse("127.0.0.1", port);
        mPlayout->configure(48000, PlayoutTuning{});
        mSocket.open(0);
        mNet = std::thread([this] { network(); });
        mAudio = std::thread([this] { audio(); });
    }
    ~FakeMusician() {
        mStop.store(true);
        mNet.join();
        mAudio.join();
    }
    PlayoutStats stats() const { return mPlayout->stats(); }
    float takePeak() { return mPeak.exchange(0.0f); }
    int64_t packets() const { return mPackets.load(); }
    int meterPackets() const { return mMeterPackets.load(); }
    void setGlitches(int n) { mGlitches.store(n); }

private:
    void network() {
        uint8_t buf[2048];
        uint64_t next = 0;
        while (!mStop.load()) {
            const uint64_t now = monotonicMicros();
            if (now >= next) {
                next = now + 250000;
                const PlayoutStats s = mPlayout->stats();
                KeepAlivePacket k;
                k.token = mToken;
                k.clientTimeUs = now;
                k.framesPlayed = static_cast<uint32_t>(s.framesPlayed);
                k.dropouts = static_cast<uint32_t>(s.dropouts);
                k.bufferMsX10 = static_cast<uint16_t>(s.bufferMs * 10.0);
                if (mGlitches.load() >= 0) {
                    k.deviceGlitchesKnown = 1;
                    k.deviceGlitches = static_cast<uint16_t>(mGlitches.load());
                }
                mSocket.sendTo(mServer, &k, sizeof(k));
            }
            UdpAddress from;
            const int32_t got = mSocket.receiveFrom(buf, sizeof(buf), from, 20);
            WirePacketHeader h;
            if (got <= 0 || !parsePacketHeader(buf, got, h)) continue;
            const uint8_t *curr = buf + sizeof(h);
            mPlayout->pushPacket(h, curr, h.prevPayloadBytes ? curr + h.currPayloadBytes : nullptr, monotonicMicros());
            mPackets.fetch_add(1);
            if (h.flags & kFlagHasMeters) mMeterPackets.fetch_add(1);
        }
    }
    void audio() {
        PacedClock clock;
        std::vector<float> out(480 * 2);
        while (!mStop.load()) {
            clock.waitNext(10000);
            mPlayout->render(out.data(), 480, 2);
            float p = mPeak.load();
            for (float v : out) p = std::max(p, std::fabs(v));
            mPeak.store(p);
        }
    }
    uint64_t mToken;
    UdpAddress mServer;
    UdpSocket mSocket;
    std::unique_ptr<PlayoutBuffer> mPlayout = std::make_unique<PlayoutBuffer>();
    std::thread mNet, mAudio;
    std::atomic<bool> mStop{false};
    std::atomic<float> mPeak{0.0f};
    std::atomic<int64_t> mPackets{0};
    std::atomic<int> mMeterPackets{0};
    std::atomic<int> mGlitches{-1};
};

void openChannels(MonitorServer &server, int32_t slot, float gain) {
    std::vector<MonitorMixer::SendParams> sends(MonitorMixer::kMaxChannels);
    for (auto &s : sends) s.gain = gain;
    server.mixer().setSends(slot, sends.data(), static_cast<int32_t>(sends.size()));
}

void testStreaming(MonitorServer &server, StreamCodec codec) {
    ServerConfig cfg;
    cfg.port = 0;
    cfg.codec = codec;
    check(server.start(cfg) == kServerOk, "El servidor arranca con la fuente demo");
    server.setToken(0, 111);
    server.setToken(1, 222);
    openChannels(server, 0, 0.5f);
    openChannels(server, 1, 0.0f);
    {
        FakeMusician a(server.port(), 111), b(server.port(), 222), intruder(server.port(), 999);
        a.setGlitches(7);
        sleepMs(1500);
        a.takePeak();
        b.takePeak();
        sleepMs(4000);
        const auto s = a.stats();
        check(s.playing && a.takePeak() > 0.1f, "El músico 1 escucha su mezcla por la red");
        check(b.stats().playing && b.takePeak() < 1e-3f, "El músico 2, con todo abajo, recibe silencio y no la mezcla ajena");
        check(intruder.packets() == 0, "Sin un token válido no se recibe audio");
        check(a.meterPackets() > 30, "Los medidores viajan con el audio");
        const auto link = server.link(0);
        check(link.connected && link.address == "127.0.0.1", "El servidor ve al músico conectado");
        check(link.deviceGlitches == 7, "El servidor ve los tropiezos del equipo del músico");
        check(server.link(1).deviceGlitches == -1, "Si el equipo no los cuenta, se sabe que falta el dato");
        const auto st = server.stats();
        check(st.activeMusicians == 2, "El servidor solo trabaja para los 2 músicos conectados");
        std::printf("[OK] Transmisión %s: colchón %.1f ms, %lld cortes, carga %.1f %%, peor bloque %.2f ms\n",
                    codec == StreamCodec::Opus ? "Opus" : "PCM", s.bufferMs, static_cast<long long>(s.dropouts),
                    st.loadPercent, st.worstBlockMs);

        server.setToken(1, 0);
        sleepMs(300);
        const int64_t before = b.packets();
        sleepMs(500);
        check(b.packets() == before, "Al expulsar a un músico deja de recibir audio al instante");
    }
    server.setToken(0, 0);
    server.stop();
}

void testRestartKeepsMix(MonitorServer &server) {
    ServerConfig cfg;
    cfg.port = 0;
    server.start(cfg);
    const uint16_t port = server.port();
    server.setToken(0, 77);
    openChannels(server, 0, 0.5f);
    FakeMusician a(port, 77);
    sleepMs(1200);
    server.stop();
    sleepMs(400);
    check(!a.stats().playing, "Con el servidor detenido el músico queda en silencio");
    cfg.port = port;
    check(server.start(cfg) == kServerOk, "El servidor vuelve a abrir el mismo puerto");
    a.takePeak();
    sleepMs(1500);
    check(a.stats().playing && a.takePeak() > 0.1f, "Tras reiniciar el servidor el músico vuelve solo y conserva su mezcla");
    std::printf("[OK] Reconexión automática\n");
    server.stop();
    server.setToken(0, 0);
}

void testSixteenMusicians(MonitorServer &server) {
    ServerConfig cfg;
    cfg.port = 0;
    check(server.start(cfg) == kServerOk, "El servidor arranca para 16 músicos");
    for (int32_t ch = 0; ch < 16; ++ch) server.mixer().setSharedStrip(ch, StripParams::evaluationPreset());
    std::vector<std::unique_ptr<FakeMusician>> all;
    for (int32_t m = 0; m < 16; ++m) {
        server.setToken(m, 1000 + static_cast<uint64_t>(m));
        openChannels(server, m, 0.3f);
        all.push_back(std::make_unique<FakeMusician>(server.port(), 1000 + static_cast<uint64_t>(m)));
    }
    sleepMs(2000);
    server.stats();
    const int64_t late0 = server.stats().lateBlocks;
    std::vector<int64_t> drops0;
    for (auto &m : all) drops0.push_back(m->stats().dropouts);
    sleepMs(8000);
    const auto st = server.stats();
    int32_t playing = 0;
    int64_t drops = 0;
    double buffer = 0.0;
    for (size_t i = 0; i < all.size(); ++i) {
        const auto s = all[i]->stats();
        playing += s.playing ? 1 : 0;
        drops += s.dropouts - drops0[i];
        buffer = std::max(buffer, s.bufferMs);
    }
    check(playing == 16, "Los 16 músicos escuchan a la vez");
    check(st.loadPercent < 80.0, "16 canales x 16 músicos caben en el bloque de 2.5 ms");
    std::printf("[OK] 16 canales x 16 músicos: carga %.1f %%, peor bloque %.2f ms, %lld tardíos, %lld cortes en 8 s, colchón máx %.1f ms\n",
                st.loadPercent, st.worstBlockMs, static_cast<long long>(st.lateBlocks - late0),
                static_cast<long long>(drops), buffer);
    all.clear();
    for (int32_t m = 0; m < 16; ++m) server.setToken(m, 0);
    for (int32_t ch = 0; ch < 16; ++ch) server.mixer().setSharedStrip(ch, StripParams{});
    server.stop();
}

/** Graba la demo y vuelve a abrir los WAV como archivos multipista, con acentos en la ruta. */
void testRecordAndReplay(MonitorServer &server) {
    char temp[MAX_PATH];
    GetTempPathA(MAX_PATH, temp);
    const std::string dir = std::string(temp) + "monitoreosc-prueba-\xC3\xB1-" + std::to_string(GetCurrentProcessId());
    wchar_t wdir[MAX_PATH];
    MultiByteToWideChar(CP_UTF8, 0, dir.c_str(), -1, wdir, MAX_PATH);
    CreateDirectoryW(wdir, nullptr);

    ServerConfig cfg;
    cfg.port = 0;
    server.start(cfg);
    std::vector<std::string> names, paths;
    for (int i = 1; i <= 16; ++i) {
        names.push_back("pista-\xC3\xA1-" + std::to_string(i) + ".wav");
        paths.push_back(dir + "\\" + names.back());
    }
    check(server.startRecording(dir, names), "La grabación empieza");
    check(!Recorder().start(dir, names), "Una grabación nunca pisa archivos existentes");
    sleepMs(3000);
    const auto rec = server.stats();
    check(rec.recording && rec.recordedSeconds > 2.5 && rec.recordDropped == 0, "Graba los 16 canales sin perder bloques");
    server.stopRecording();
    server.stop();

    cfg.source = SourceKind::Files;
    cfg.files = paths;
    check(server.start(cfg) == kServerOk, "Las grabaciones se abren como multipista");
    const auto labels = server.channelLabels();
    check(labels.size() == 16 && labels[0] == "pista-\xC3\xA1-1", "Los canales toman el nombre del archivo");
    server.setToken(0, 5);
    openChannels(server, 0, 0.5f);
    {
        FakeMusician a(server.port(), 5);
        sleepMs(1500);
        check(a.takePeak() > 0.1f, "El músico escucha las pistas");
        server.setPlaying(false);
        sleepMs(400);
        a.takePeak();
        sleepMs(400);
        check(a.takePeak() < 0.01f, "Pausar detiene el sonido");
        server.seek(1.0);
        sleepMs(200);
        const double pos = server.stats().source.positionSeconds;
        check(std::fabs(pos - 1.0) < 0.1, "Saltar a una posición funciona en pausa");
        server.setPlaying(true);
        sleepMs(3000);
        check(server.stats().source.playing && a.takePeak() > 0.1f, "Las pistas se repiten al terminar");
    }
    const auto st = server.stats();
    std::printf("[OK] Grabar y reproducir multipista (%.1f s, posición %.1f s)\n", rec.recordedSeconds, st.source.positionSeconds);
    server.setToken(0, 0);
    server.stop();
    for (const auto &p : paths) {
        wchar_t w[MAX_PATH];
        MultiByteToWideChar(CP_UTF8, 0, p.c_str(), -1, w, MAX_PATH);
        DeleteFileW(w);
    }
    RemoveDirectoryW(wdir);
}

void testErrors(MonitorServer &server) {
    ServerConfig cfg;
    cfg.source = SourceKind::Files;
    cfg.files = {"C:\\no-existe\\nada.wav"};
    check(server.start(cfg) == kServerErrorSource, "Archivos inexistentes dan un error claro");
    cfg = ServerConfig{};
    cfg.source = SourceKind::Wasapi;
    cfg.capture.deviceId = "{dispositivo-que-no-existe}";
    check(server.start(cfg) == kServerErrorSource, "Una interfaz ausente no se sustituye por otra en silencio");
    UdpSocket busy;
    busy.open(0);
    cfg = ServerConfig{};
    cfg.port = busy.localPort();
    check(server.start(cfg) == kServerErrorPort, "Un puerto ocupado se informa");
    check(!server.isRunning(), "Tras un error el servidor queda detenido");
    std::printf("[OK] Errores de arranque\n");
}

} // namespace

/** `--asio <parte del nombre>` abre ese driver y lo mide; toca el hardware, así que no corre solo. */
int runAsio(const std::string &needle) {
    for (const auto &d : AsioDevice::listDrivers()) {
        std::printf("Driver ASIO: %s %s\n", d.name.c_str(), d.id.c_str());
        if (needle.empty() || d.name.find(needle) == std::string::npos) continue;
        MonitorServer server;
        ServerConfig cfg;
        cfg.port = 0;
        cfg.source = SourceKind::Asio;
        cfg.capture.deviceId = d.id;
        const int32_t res = server.start(cfg);
        std::printf("  arranque: %d\n", res);
        if (res != kServerOk) continue;
        const auto labels = server.channelLabels();
        sleepMs(3000);
        const auto st = server.stats();
        std::printf("  %d canales, %d Hz, bloque %d, entrada %.1f ms, %lld bloques en 3 s, desbordes %lld\n",
                    st.source.channels, st.source.sampleRate, st.source.blockFrames, st.source.latencyMs,
                    static_cast<long long>(st.blocks), static_cast<long long>(st.source.overflows));
        for (const auto &l : labels) std::printf("    - %s\n", l.c_str());
        server.stop();
    }
    return 0;
}

/**
 * `--wasapi` abre las entradas de Windows y la salida predeterminada en modo cable, en silencio.
 * Solo cuenta bloques: no guarda ni reproduce lo que entra.
 */
int runWasapi() {
    int failures = 0;
    std::vector<AudioDeviceInfo> inputs = createPlatformAudioBackend()->listInputDevices();
    for (int32_t cable = 0; cable < 2; ++cable) {
        for (const auto &d : inputs) {
            if (cable == 1 && !d.isDefault) continue;
            MonitorServer server;
            ServerConfig cfg;
            cfg.port = 0;
            cfg.source = SourceKind::Wasapi;
            cfg.capture.deviceId = d.id;
            cfg.cable = cable ? CableKind::Wasapi : CableKind::None;
            const int32_t res = server.start(cfg);
            std::printf("%s%s\n  arranque: %d\n", d.name.c_str(), cable ? " + salida por cable" : "", res);
            if (res != kServerOk) continue;
            sleepMs(1000);
            const auto a = server.stats();
            sleepMs(4000);
            const auto b = server.stats();
            const double rate = static_cast<double>(b.blocks - a.blocks) / 4.0;
            std::printf("  %d canales, %d Hz, bloque %d, entrada %.1f ms, %.1f bloques/s (ideal 400), desbordes %lld\n",
                        b.source.channels, b.source.sampleRate, b.source.blockFrames, b.source.latencyMs, rate,
                        static_cast<long long>(b.source.overflows));
            if (cable) {
                std::printf("  cable: %d pares, salida %.1f ms, cortes %lld\n", b.cablePairs, b.cableLatencyMs,
                            static_cast<long long>(b.cableUnderruns - a.cableUnderruns));
                if (b.cablePairs < 1 || b.cableUnderruns != a.cableUnderruns) ++failures;
            }
            if (rate < 390.0 || rate > 410.0 || b.source.overflows != a.source.overflows) ++failures;
            server.stop();
        }
    }
    return failures;
}

int main(int argc, char **argv) {
    SetConsoleOutputCP(CP_UTF8);
    if (argc >= 2 && std::strcmp(argv[1], "--wasapi") == 0) return runWasapi();
    if (argc >= 2 && std::strcmp(argv[1], "--asio") == 0) return runAsio(argc >= 3 ? argv[2] : "");
    // Sin argumentos corre todo; con un grupo se pueden lanzar varios procesos a la vez.
    const std::string group = argc >= 2 ? argv[1] : "";
    const auto wants = [&group](const char *name) { return group.empty() || group == name; };
    auto server = std::make_unique<MonitorServer>();
    if (wants("red")) {
        testErrors(*server);
        testStreaming(*server, StreamCodec::Opus);
        testStreaming(*server, StreamCodec::Pcm16);
    }
    if (wants("reinicio")) testRestartKeepsMix(*server);
    if (wants("escala")) testSixteenMusicians(*server);
    if (wants("grabar")) testRecordAndReplay(*server);
    std::printf("\nResumen server_tests: %d comprobaciones, %d fallos.\n", gChecks, gFailures);
    return gFailures == 0 ? 0 : 1;
}
