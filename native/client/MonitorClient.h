#pragma once

#include "../core/PlayoutBuffer.h"
#include "../net/UdpSocket.h"
#include "../platform/AudioBackend.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>

namespace monitoreo {

struct ClientConfig {
    std::string serverIp;
    uint16_t serverPort = kDefaultUdpPort;
    uint64_t token = 0;
    std::string deviceId;
    int32_t bufferFrames = 0;
    bool exclusive = false;
    PlayoutTuning tuning;
};

struct ClientStats {
    PlayoutStats playout;
    BackendStreamMetrics output;
    double rttMs = -1.0;
    float outputPeak = 0.0f;
    int64_t packetsReceived = 0;
    int32_t msSinceLastPacket = -1;
    bool running = false;
    bool audioOpen = false;
};

/** Receptor de un músico: el mismo código en Android (Oboe) y en Windows (WASAPI). */
class MonitorClient {
public:
    static constexpr int32_t kMaxMeters = 32;

    MonitorClient();
    ~MonitorClient();

    int32_t start(const ClientConfig &config);
    void stop();
    bool isRunning() const { return mRunning.load(std::memory_order_acquire); }

    void setTuning(const PlayoutTuning &tuning) { mPlayout.setTuning(tuning); }
    void setVolume(float gain) { mVolume.store(std::clamp(gain, 0.0f, 1.0f), std::memory_order_relaxed); }

    ClientStats stats();
    /** Medidores por canal (0..1) que manda el servidor junto al audio. */
    int32_t readMeters(float *out, int32_t capacity) const;

private:
    static void renderStatic(void *user, float *out, int32_t frames, int32_t channels);
    static void disconnectStatic(void *user, int32_t error);
    void networkLoop();
    void sendKeepAlive();
    bool openAudio();
    void closeAudio();
    void handleDatagram(const uint8_t *data, int32_t bytes);

    ClientConfig mConfig;
    UdpAddress mServer;
    UdpSocket mSocket;
    std::thread mThread;
    std::atomic<bool> mRunning{false};

    std::mutex mAudioLock; // protege mBackend; el callback de audio no lo toma
    std::unique_ptr<AudioBackend> mBackend;
    std::atomic<bool> mAudioOpen{false};
    std::atomic<bool> mAudioLost{false};
    uint64_t mNextAudioRetryUs = 0;
    BackendStreamMetrics mLastMetrics;

    PlayoutBuffer mPlayout;
    std::atomic<float> mVolume{1.0f};
    float mVolumeNow = 1.0f;
    std::atomic<float> mPeak{0.0f};
    std::atomic<double> mRttMs{-1.0};
    std::atomic<int64_t> mPackets{0};
    std::atomic<uint64_t> mLastPacketUs{0};
    std::array<std::atomic<uint8_t>, kMaxMeters> mMeters{};
    std::atomic<int32_t> mMeterCount{0};
};

} // namespace monitoreo
