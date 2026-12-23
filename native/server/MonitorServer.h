#pragma once

#include "../core/MixEncoder.h"
#include "../core/MonitorMixer.h"
#include "../net/UdpSocket.h"
#include "AudioSource.h"
#include "CableOutput.h"
#include "Recorder.h"
#include "WorkerPool.h"

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace monitoreo {

enum class SourceKind : int32_t { Demo = 0, Files = 1, Wasapi = 2, Asio = 3 };
enum class CableKind : int32_t { None = 0, Wasapi = 1, SameAsio = 2 };

enum ServerError : int32_t {
    kServerOk = 0,
    kServerErrorSource = -10,
    kServerErrorPort = -11,
    kServerErrorCable = -12,
};

struct ServerConfig {
    SourceKind source = SourceKind::Demo;
    CaptureOptions capture;
    std::vector<std::string> files;
    uint16_t port = kDefaultUdpPort;
    StreamCodec codec = StreamCodec::Opus;
    int32_t bitrateBps = 160000;
    int32_t complexity = 5;
    CableKind cable = CableKind::None;
    std::string cableDeviceId;
};

struct ServerStats {
    bool running = false;
    SourceStatus source;
    double loadPercent = 0.0;  // del presupuesto de 2.5 ms, media reciente
    double worstBlockMs = 0.0; // desde la última lectura
    int64_t lateBlocks = 0;    // bloques que tardaron más de 2.5 ms
    int64_t blocks = 0;
    int32_t activeMusicians = 0;
    int32_t cablePairs = 0;
    double cableLatencyMs = 0.0;
    int64_t cableUnderruns = 0;
    bool recording = false;
    double recordedSeconds = 0.0;
    int64_t recordDropped = 0;
    bool recordDiskError = false;
};

struct MusicianLink {
    bool connected = false;
    std::string address;
    int32_t msSinceSeen = -1;
    uint32_t framesPlayed = 0;
    uint32_t framesLost = 0;
    uint32_t framesRecovered = 0;
    uint32_t dropouts = 0;
    double bufferMs = 0.0;
    double jitterMs = 0.0;
    double outputLatencyMs = 0.0;
    double rttMs = 0.0;
    int32_t deviceGlitches = -1; // -1 = su equipo no lo informa
};

/**
 * Servidor de monitoreo: fuente -> mezcla por músico -> Opus -> UDP, en bloques de 2.5 ms.
 *
 * Los ajustes del mezclador viven aquí y sobreviven a detener y arrancar el servidor.
 */
class MonitorServer {
public:
    static constexpr int32_t kBlock = MixEncoder::kFrame;
    static constexpr int32_t kMaxMusicians = MonitorMixer::kMaxMusicians;
    static constexpr int32_t kMaxChannels = MonitorMixer::kMaxChannels;

    MonitorServer();
    ~MonitorServer();

    int32_t start(const ServerConfig &config);
    void stop();
    bool isRunning() const { return mRunning.load(std::memory_order_acquire); }

    MonitorMixer &mixer() { return mMixer; }
    std::vector<std::string> channelLabels();

    /** Reserva la mezcla `slot` para quien presente ese token. 0 = liberar. */
    void setToken(int32_t slot, uint64_t token);
    void setCablePair(int32_t pair, int32_t slot);

    void setPlaying(bool playing);
    void setLooping(bool looping);
    void seek(double seconds);

    bool startRecording(const std::string &directory, const std::vector<std::string> &names);
    void stopRecording() { mRecorder.stop(); }
    void showAsioPanel();

    ServerStats stats();
    MusicianLink link(int32_t slot) const;
    /** Entradas (32) seguidas de salidas por músico (16), de 0 a 1. */
    void readMeters(float *out48) const;
    uint16_t port() const { return mPort; }

private:
    struct Slot {
        std::atomic<uint64_t> token{0};
        std::atomic<uint64_t> address{0}; // ip << 16 | puerto, para leerla de una vez
        std::atomic<uint64_t> lastSeenUs{0};
        std::atomic<uint32_t> played{0}, lost{0}, recovered{0}, dropouts{0};
        std::atomic<uint16_t> buffer{0}, jitter{0}, latency{0}, rtt{0};
        std::atomic<int32_t> glitches{-1};
        uint32_t flow = 0; // solo hilo de recepción
        MixEncoder encoder;
    };

    void mixLoop();
    void receiveLoop();
    static void encodeJob(void *context, int32_t index);
    static void asioProcess(void *user, const float *in, int32_t inputs, float *out, int32_t outputs, int32_t frames);

    MonitorMixer mMixer;
    std::array<Slot, kMaxMusicians> mSlots;
    std::array<std::atomic<int32_t>, CableOutput::kMaxPairs> mCableMap;

    std::mutex mControl; // start/stop y acceso a mSource desde hilos de control
    ServerConfig mConfig;
    std::unique_ptr<AudioSource> mSource;
    std::shared_ptr<AsioDevice> mAsio;
    CableOutput mCable;
    Recorder mRecorder;
    std::unique_ptr<WorkerPool> mPool;
    UdpSocket mSocket;
    uint16_t mPort = 0;
    std::thread mMixThread, mReceiveThread;
    std::atomic<bool> mRunning{false};

    // Hilo de mezcla.
    std::vector<float> mPlanar, mMixes;
    std::array<int32_t, kMaxMusicians> mJobs{};
    uint32_t mSequence = 0;
    uint64_t mBlockTimeUs = 0;
    int32_t mMeterCountToSend = 0;
    std::array<uint8_t, kMaxChannels> mMeterBytes{};

    std::array<std::atomic<float>, kMaxChannels + kMaxMusicians> mMeters{};
    std::atomic<float> mLoad{0.0f}, mWorstMs{0.0f};
    std::atomic<int64_t> mLateBlocks{0}, mBlocks{0};
    std::atomic<int32_t> mActive{0};
};

} // namespace monitoreo
