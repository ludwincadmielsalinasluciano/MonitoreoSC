#include "AudioSource.h"

#include "../platform/AudioBackend.h"
#include "../platform/Log.h"
#include "../platform/windows/AsioDevice.h"

#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include "../third_party/miniaudio_config.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>
#include <thread>

#ifndef CREATE_WAITABLE_TIMER_HIGH_RESOLUTION
#define CREATE_WAITABLE_TIMER_HIGH_RESOLUTION 0x00000002
#endif

namespace monitoreo {

namespace {
constexpr int32_t kRate = 48000;
constexpr int32_t kMaxInputs = 32;

int64_t nowMicros() {
    static const int64_t freq = [] {
        LARGE_INTEGER f;
        QueryPerformanceFrequency(&f);
        return static_cast<int64_t>(f.QuadPart);
    }();
    LARGE_INTEGER c;
    QueryPerformanceCounter(&c);
    return static_cast<int64_t>(c.QuadPart) / freq * 1000000 + static_cast<int64_t>(c.QuadPart) % freq * 1000000 / freq;
}
} // namespace

// ------------------------------------------------------------------ utilidades

MultiChannelRing::MultiChannelRing(int32_t channels, int32_t capacityFrames)
    : mChannels(std::max(1, channels)),
      mCapacity(std::max(256, capacityFrames)),
      mData(static_cast<size_t>(mChannels) * static_cast<size_t>(mCapacity), 0.0f) {}

int64_t MultiChannelRing::available() const {
    const int64_t r = std::max(mRead.load(std::memory_order_acquire), mDiscardTo.load(std::memory_order_acquire));
    return mWrite.load(std::memory_order_acquire) - r;
}

bool MultiChannelRing::push(const float *src, int32_t frames, int32_t srcChannels, int32_t firstChannel) {
    const int64_t w = mWrite.load(std::memory_order_relaxed);
    if (mCapacity - (w - mRead.load(std::memory_order_acquire)) < frames) return false;
    const int32_t usable = std::clamp(srcChannels - firstChannel, 0, mChannels);
    for (int32_t i = 0; i < frames; ++i) {
        float *dst = mData.data() + static_cast<size_t>((w + i) % mCapacity) * static_cast<size_t>(mChannels);
        const float *s = src + static_cast<size_t>(i) * static_cast<size_t>(srcChannels) + firstChannel;
        for (int32_t c = 0; c < usable; ++c) dst[c] = s[c];
        for (int32_t c = usable; c < mChannels; ++c) dst[c] = 0.0f;
    }
    mWrite.store(w + frames, std::memory_order_release);
    return true;
}

void MultiChannelRing::applyDiscard() {
    const int64_t to = mDiscardTo.load(std::memory_order_acquire);
    if (to > mRead.load(std::memory_order_relaxed)) mRead.store(to, std::memory_order_release);
}

bool MultiChannelRing::popPlanar(float *const *planar, int32_t frames) {
    applyDiscard();
    const int64_t r = mRead.load(std::memory_order_relaxed);
    if (mWrite.load(std::memory_order_acquire) - r < frames) return false;
    for (int32_t i = 0; i < frames; ++i) {
        const float *s = mData.data() + static_cast<size_t>((r + i) % mCapacity) * static_cast<size_t>(mChannels);
        for (int32_t c = 0; c < mChannels; ++c) planar[c][i] = s[c];
    }
    mRead.store(r + frames, std::memory_order_release);
    return true;
}

bool MultiChannelRing::popInterleaved(float *out, int32_t frames) {
    applyDiscard();
    const int64_t r = mRead.load(std::memory_order_relaxed);
    if (mWrite.load(std::memory_order_acquire) - r < frames) return false;
    for (int32_t i = 0; i < frames; ++i) {
        const float *s = mData.data() + static_cast<size_t>((r + i) % mCapacity) * static_cast<size_t>(mChannels);
        std::memcpy(out + static_cast<size_t>(i) * static_cast<size_t>(mChannels), s,
                    sizeof(float) * static_cast<size_t>(mChannels));
    }
    mRead.store(r + frames, std::memory_order_release);
    return true;
}

void MultiChannelRing::keepNewest(int64_t frames) {
    const int64_t w = mWrite.load(std::memory_order_acquire);
    if (w - mRead.load(std::memory_order_relaxed) > frames) mRead.store(w - frames, std::memory_order_release);
}

WakeEvent::WakeEvent() : mHandle(CreateEventW(nullptr, FALSE, FALSE, nullptr)) {}
WakeEvent::~WakeEvent() { CloseHandle(mHandle); }
void WakeEvent::signal() { SetEvent(mHandle); }
bool WakeEvent::wait(int32_t timeoutMs) {
    return WaitForSingleObject(mHandle, static_cast<DWORD>(std::max(0, timeoutMs))) == WAIT_OBJECT_0;
}

PacedClock::PacedClock() {
    mTimer = CreateWaitableTimerExW(nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS);
    if (!mTimer) mTimer = CreateWaitableTimerExW(nullptr, nullptr, 0, TIMER_ALL_ACCESS); // antes de Windows 10 1803
}
PacedClock::~PacedClock() {
    if (mTimer) CloseHandle(mTimer);
}

void PacedClock::waitNext(int64_t periodMicros) {
    const int64_t now = nowMicros();
    if (mNextUs == 0 || now - mNextUs > 50000) mNextUs = now; // arranque o suspensión: no recuperar de golpe
    mNextUs += periodMicros;
    const int64_t left = mNextUs - now;
    if (left <= 0) return;
    LARGE_INTEGER due;
    due.QuadPart = -left * 10;
    if (mTimer && SetWaitableTimer(mTimer, &due, 0, nullptr, nullptr, FALSE)) {
        WaitForSingleObject(mTimer, 100);
    } else {
        Sleep(static_cast<DWORD>(left / 1000));
    }
}

struct RateConverter::Impl {
    ma_data_converter converter{};
    bool ready = false;
    ~Impl() {
        if (ready) ma_data_converter_uninit(&converter, nullptr);
    }
};

RateConverter::RateConverter() : mImpl(std::make_unique<Impl>()) {}
RateConverter::~RateConverter() = default;

bool RateConverter::configure(int32_t channels, int32_t inputRate) {
    mImpl = std::make_unique<Impl>();
    mActive = false;
    if (inputRate == kRate) return true;
    ma_data_converter_config cfg = ma_data_converter_config_init(ma_format_f32, ma_format_f32,
                                                                static_cast<ma_uint32>(channels),
                                                                static_cast<ma_uint32>(channels),
                                                                static_cast<ma_uint32>(inputRate), kRate);
    cfg.resampling.linear.lpfOrder = 8;
    if (ma_data_converter_init(&cfg, nullptr, &mImpl->converter) != MA_SUCCESS) return false;
    mImpl->ready = true;
    mActive = true;
    return true;
}

int32_t RateConverter::process(const float *in, int32_t frames, float *out, int32_t capacity) {
    auto inCount = static_cast<ma_uint64>(frames);
    auto outCount = static_cast<ma_uint64>(capacity);
    if (ma_data_converter_process_pcm_frames(&mImpl->converter, in, &inCount, out, &outCount) != MA_SUCCESS) return 0;
    return static_cast<int32_t>(outCount);
}

namespace {

// ------------------------------------------------------------------------ demo

/** Banda sintética de 16 canales para configurar y ensayar sin consola. */
class DemoSource final : public AudioSource {
public:
    bool start() override {
        mClock.reset();
        mPlaying.store(true);
        return true;
    }
    void stop() override {}
    int32_t channels() const override { return 16; }
    void setPlaying(bool playing) override { mPlaying.store(playing); }

    std::vector<std::string> channelLabels() const override {
        return {"Bombo",    "Tarola",      "Hi-Hat",  "Toms",     "Percusión",  "Bajo",   "Guitarra L", "Guitarra R",
                "Teclado L", "Teclado R", "Pad L",   "Pad R",    "Voz líder", "Coro 1", "Coro 2",     "Click"};
    }

    bool readBlock(float *const *p, int32_t frames, int32_t) override {
        mClock.waitNext(static_cast<int64_t>(frames) * 1000000 / kRate);
        const bool playing = mPlaying.load();
        for (int32_t i = 0; i < frames; ++i) {
            if (playing) {
                renderSample(p, i);
                ++mPos;
            } else {
                for (int32_t c = 0; c < 16; ++c) p[c][i] = 0.0f;
            }
        }
        return true;
    }

    SourceStatus status() const override {
        SourceStatus s;
        s.channels = 16;
        s.blockFrames = 120;
        s.connected = true;
        s.playing = mPlaying.load();
        return s;
    }

private:
    static constexpr double kTwoPi = 6.28318530717958647692;
    static constexpr int64_t kBeat = 28800; // 100 BPM

    float noise() {
        mSeed = mSeed * 1664525u + 1013904223u;
        return static_cast<float>(static_cast<int32_t>(mSeed)) / 2147483648.0f;
    }
    static float env(double t, double decay) { return static_cast<float>(std::exp(-t / decay)); }
    static float tone(double freq, double t) { return static_cast<float>(std::sin(kTwoPi * freq * t)); }
    static double midi(int note) { return 440.0 * std::pow(2.0, (note - 69) / 12.0); }

    void renderSample(float *const *p, int32_t i) {
        static constexpr int kRoots[4] = {45, 41, 48, 43};                     // Am F C G
        static constexpr int kMinor[4] = {3, 4, 4, 4};                         // tercera de cada acorde
        static constexpr int kMelody[8] = {69, 72, 71, 69, 67, 69, 64, 67};
        const int64_t inBeat = mPos % kBeat;
        const int64_t beat = mPos / kBeat;
        const int64_t inEighth = mPos % (kBeat / 2);
        const int bar = static_cast<int>((beat / 4) % 4);
        const int beatInBar = static_cast<int>(beat % 4);
        const double t = static_cast<double>(mPos) / kRate;
        const double tb = static_cast<double>(inBeat) / kRate;
        const double te = static_cast<double>(inEighth) / kRate;
        const double tBar = static_cast<double>(mPos % (kBeat * 4)) / kRate;
        const int root = kRoots[bar];
        const int chord[3] = {root + 12, root + 12 + kMinor[bar], root + 19};

        const bool kick = beatInBar == 0 || beatInBar == 2;
        p[0][i] = kick ? 0.8f * env(tb, 0.12) * static_cast<float>(std::sin(kTwoPi * (50.0 * tb + 6.0 * (1.0 - std::exp(-tb / 0.03))))) : 0.0f;
        p[1][i] = kick ? 0.0f : 0.5f * env(tb, 0.09) * (0.7f * noise() + 0.5f * tone(190.0, tb));
        p[2][i] = 0.22f * env(te, 0.03) * noise();
        const bool fill = bar == 3 && beatInBar == 3;
        p[3][i] = fill ? 0.5f * env(te, 0.14) * tone(inBeat < kBeat / 2 ? 140.0 : 100.0, te) : 0.0f;
        p[4][i] = 0.12f * env(te, 0.05) * noise() * (inBeat >= kBeat / 2 ? 1.0f : 0.3f);
        const double bass = midi(root - 12);
        p[5][i] = 0.45f * env(te, 0.35) * (tone(bass, t) + 0.35f * tone(bass * 2.0, t) + 0.1f * tone(bass * 3.0, t));

        float strumL = 0.0f, strumR = 0.0f, keysL = 0.0f, keysR = 0.0f, pad = 0.0f;
        for (int n = 0; n < 3; ++n) {
            const double f = midi(chord[n]);
            strumL += tone(f, t) + 0.5f * tone(f * 2.0, t) + 0.3f * tone(f * 3.0, t);
            strumR += tone(f * 1.003, t) + 0.5f * tone(f * 2.004, t) + 0.25f * tone(f * 4.0, t);
            keysL += tone(f * 2.0, t);
            keysR += tone(f * 2.0 * 1.002, t) + 0.2f * tone(f * 4.0, t);
            pad += tone(f, t) + tone(f * 1.004, t);
        }
        p[6][i] = 0.10f * env(te, 0.25) * strumL;
        p[7][i] = 0.10f * env(std::fmod(te + 0.15, 0.3), 0.25) * strumR;
        p[8][i] = 0.10f * env(tb, 0.5) * keysL;
        p[9][i] = 0.10f * env(tb, 0.5) * keysR;
        const float swell = static_cast<float>(0.5 - 0.5 * std::cos(kTwoPi * tBar / (4.0 * kBeat / kRate)));
        p[10][i] = 0.06f * swell * pad;
        p[11][i] = 0.06f * (1.0f - 0.5f * swell) * pad;

        const double voice = midi(kMelody[beat % 8]) * (1.0 + 0.004 * std::sin(kTwoPi * 5.5 * t));
        mVoicePhase = std::fmod(mVoicePhase + voice / kRate, 1.0);
        const float shape = std::min(1.0f, static_cast<float>(tb) * 25.0f) * env(tb, 0.9);
        const float v = 0.6f * tone(1.0, mVoicePhase) + 0.35f * tone(2.0, mVoicePhase) + 0.2f * tone(3.0, mVoicePhase);
        p[12][i] = 0.4f * shape * v;
        p[13][i] = bar >= 2 ? 0.14f * tone(midi(chord[1] + 12), t) * shape : 0.0f;
        p[14][i] = bar >= 2 ? 0.14f * tone(midi(chord[2] + 12), t) * shape : 0.0f;
        p[15][i] = 0.6f * env(tb, 0.008) * tone(beatInBar == 0 ? 1600.0 : 1000.0, tb);
    }

    PacedClock mClock;
    std::atomic<bool> mPlaying{true};
    int64_t mPos = 0;
    double mVoicePhase = 0.0;
    uint32_t mSeed = 0x1234567u;
};

// ------------------------------------------------------------- captura en vivo

/** Parte común de las entradas en vivo: recibe bloques, los pasa a 48 kHz y despierta la mezcla. */
class LiveInput {
public:
    void prepare(int32_t srcChannels, int32_t firstChannel, int32_t wantedChannels, int32_t rate, int32_t block) {
        mSrcChannels = srcChannels;
        mFirst = std::clamp(firstChannel, 0, std::max(0, srcChannels - 1));
        const int32_t usable = srcChannels - mFirst;
        mChannels = std::clamp(wantedChannels > 0 ? std::min(wantedChannels, usable) : usable, 1, kMaxInputs);
        mRing = std::make_unique<MultiChannelRing>(mChannels, kRate / 2);
        mConverter.configure(srcChannels, rate);
        mScratchFrames = std::max(4096, block * 8);
        mScratch.assign(static_cast<size_t>(mScratchFrames) * static_cast<size_t>(srcChannels), 0.0f);
        // Más de esto en cola solo es retraso acumulado por una pausa del sistema.
        mMaxBacklog = std::max<int64_t>(4800, static_cast<int64_t>(block) * 4 * kRate / std::max(1, rate));
    }

    void push(const float *in, int32_t frames) {
        const float *src = in;
        int32_t count = frames;
        if (mConverter.active()) {
            count = mConverter.process(in, frames, mScratch.data(), mScratchFrames);
            src = mScratch.data();
        }
        if (count > 0 && !mRing->push(src, count, mSrcChannels, mFirst)) mOverflows.fetch_add(1);
        mWake.signal();
    }

    bool read(float *const *planar, int32_t frames, int32_t timeoutMs) {
        if (!mRing) return false;
        if (mRing->available() > mMaxBacklog) {
            mRing->keepNewest(frames);
            mOverflows.fetch_add(1);
        }
        const int64_t deadline = nowMicros() + static_cast<int64_t>(timeoutMs) * 1000;
        while (!mRing->popPlanar(planar, frames)) {
            const int64_t left = (deadline - nowMicros()) / 1000;
            if (left <= 0) return false;
            mWake.wait(static_cast<int32_t>(left));
        }
        return true;
    }

    int32_t channels() const { return mChannels; }
    int32_t firstChannel() const { return mFirst; }
    int64_t overflows() const { return mOverflows.load(); }

private:
    std::unique_ptr<MultiChannelRing> mRing;
    RateConverter mConverter;
    std::vector<float> mScratch;
    int32_t mScratchFrames = 0;
    WakeEvent mWake;
    int32_t mSrcChannels = 0, mFirst = 0, mChannels = 0;
    int64_t mMaxBacklog = 4800;
    std::atomic<int64_t> mOverflows{0};
};

class WasapiSource final : public AudioSource {
public:
    explicit WasapiSource(CaptureOptions options) : mOptions(std::move(options)) {}
    ~WasapiSource() override { stop(); }

    bool start() override {
        mBackend = createPlatformAudioBackend();
        if (!mBackend || !openDevice()) return false;
        return true;
    }

    void stop() override {
        if (mBackend) {
            mBackend->stop();
            mBackend->close();
            mBackend.reset();
        }
    }

    int32_t channels() const override { return mInput.channels(); }

    std::vector<std::string> channelLabels() const override {
        std::vector<std::string> out;
        for (int32_t i = 0; i < mInput.channels(); ++i) out.push_back("Canal " + std::to_string(mInput.firstChannel() + i + 1));
        return out;
    }

    bool readBlock(float *const *planar, int32_t frames, int32_t timeoutMs) override {
        if (mLost.load(std::memory_order_acquire)) {
            // Desconectaron la interfaz: se reintenta cada segundo sin detener el servidor.
            Sleep(static_cast<DWORD>(timeoutMs));
            const int64_t now = nowMicros();
            if (now >= mRetryAt) {
                mRetryAt = now + 1000000;
                mBackend->close();
                openDevice();
            }
            return false;
        }
        return mInput.read(planar, frames, timeoutMs);
    }

    SourceStatus status() const override {
        SourceStatus s;
        s.channels = mInput.channels();
        s.sampleRate = mMetrics.sampleRate;
        s.blockFrames = mMetrics.framesPerBurst;
        s.latencyMs = mMetrics.sampleRate > 0 ? 1000.0 * mMetrics.framesPerBurst / mMetrics.sampleRate : 0.0;
        s.overflows = mInput.overflows();
        s.connected = !mLost.load(std::memory_order_acquire);
        return s;
    }

private:
    bool openDevice() {
        BackendConfig cfg;
        cfg.deviceId = mOptions.deviceId;
        cfg.preferredBufferFrames = mOptions.bufferFrames;
        cfg.preferredChannels = 0;
        cfg.preferredSampleRate = kRate; // miniaudio convierte si la interfaz va a otra frecuencia
        cfg.exclusiveMode = mOptions.exclusive;
        cfg.strictDevice = !mOptions.deviceId.empty();
        if (mBackend->openCapture(cfg, &WasapiSource::onCapture, &WasapiSource::onLost, this) != kBackendOk) return false;
        const BackendStreamMetrics m = mBackend->metrics();
        // En una reconexión el hilo de mezcla ya usa la cola: solo se prepara si cambió algo.
        if (!mPrepared || m.channelCount != mMetrics.channelCount) {
            if (mPrepared) {
                LOGE("WASAPI: la interfaz volvió con otro número de canales; reinicia el servidor");
                mBackend->close();
                return false;
            }
            mInput.prepare(m.channelCount, mOptions.firstChannel, mOptions.channels, kRate, std::max(m.framesPerBurst, 480));
            mPrepared = true;
        }
        mMetrics = m;
        mLost.store(false, std::memory_order_release);
        if (mBackend->start() != kBackendOk) {
            mBackend->close();
            mLost.store(true, std::memory_order_release);
            return false;
        }
        return true;
    }

    static void onCapture(void *user, const float *in, int32_t frames, int32_t) {
        static_cast<WasapiSource *>(user)->mInput.push(in, frames);
    }
    static void onLost(void *user, int32_t) { static_cast<WasapiSource *>(user)->mLost.store(true, std::memory_order_release); }

    CaptureOptions mOptions;
    std::unique_ptr<AudioBackend> mBackend;
    LiveInput mInput;
    BackendStreamMetrics mMetrics;
    std::atomic<bool> mLost{false};
    bool mPrepared = false;
    int64_t mRetryAt = 0;
};

/** El dispositivo ASIO lo abre el servidor porque también puede llevar las salidas por cable. */
class AsioSource final : public AudioSource {
public:
    AsioSource(CaptureOptions options, std::shared_ptr<AsioDevice> device)
        : mOptions(std::move(options)), mDevice(std::move(device)) {
        mInfo = mDevice->info();
        mInput.prepare(std::max(1, mInfo.inputs), mOptions.firstChannel, mOptions.channels, mInfo.sampleRate,
                       mInfo.bufferFrames);
    }
    bool start() override { return mInfo.inputs > 0; }
    void stop() override {}
    int32_t channels() const override { return mInput.channels(); }

    std::vector<std::string> channelLabels() const override {
        std::vector<std::string> out;
        for (int32_t i = 0; i < mInput.channels(); ++i) {
            const auto idx = static_cast<size_t>(mInput.firstChannel() + i);
            const bool named = idx < mInfo.inputNames.size() && !mInfo.inputNames[idx].empty();
            out.push_back(named ? mInfo.inputNames[idx] : "Canal " + std::to_string(idx + 1));
        }
        return out;
    }

    bool readBlock(float *const *planar, int32_t frames, int32_t timeoutMs) override {
        return mInput.read(planar, frames, timeoutMs);
    }

    SourceStatus status() const override {
        SourceStatus s;
        s.channels = mInput.channels();
        s.sampleRate = mInfo.sampleRate;
        s.blockFrames = mInfo.bufferFrames;
        s.latencyMs = mInfo.inputLatencyMs;
        s.overflows = mInput.overflows();
        s.connected = mDevice->isOpen() && !mDevice->needsRestart();
        return s;
    }

    void push(const float *in, int32_t frames) { mInput.push(in, frames); }

private:
    CaptureOptions mOptions;
    std::shared_ptr<AsioDevice> mDevice;
    AsioInfo mInfo;
    LiveInput mInput;
};

// --------------------------------------------------------- archivos multipista

class MultitrackSource final : public AudioSource {
public:
    explicit MultitrackSource(std::vector<std::string> files) : mFiles(std::move(files)) {}
    ~MultitrackSource() override {
        stop();
        for (auto &t : mTracks) ma_decoder_uninit(&t->decoder);
    }

    bool start() override {
        for (const auto &file : mFiles) {
            if (mChannels >= kMaxInputs) break;
            wchar_t wide[1024];
            if (MultiByteToWideChar(CP_UTF8, 0, file.c_str(), -1, wide, 1024) <= 0) continue;
            auto track = std::make_unique<Track>();
            ma_decoder_config cfg = ma_decoder_config_init(ma_format_f32, 0, kRate);
            if (ma_decoder_init_file_w(wide, &cfg, &track->decoder) != MA_SUCCESS) {
                LOGE("No se pudo abrir la pista: %s", file.c_str());
                continue;
            }
            track->fileChannels = static_cast<int32_t>(track->decoder.outputChannels);
            track->inputs = std::min(std::min(track->fileChannels, 2), kMaxInputs - mChannels);
            track->first = mChannels;
            ma_uint64 length = 0;
            ma_decoder_get_length_in_pcm_frames(&track->decoder, &length);
            mLength = std::max(mLength, static_cast<int64_t>(length));

            const size_t slash = file.find_last_of("\\/");
            std::string name = file.substr(slash == std::string::npos ? 0 : slash + 1);
            const size_t dot = name.find_last_of('.');
            if (dot != std::string::npos && dot > 0) name.resize(dot);
            if (track->inputs == 2) {
                mLabels.push_back(name + " L");
                mLabels.push_back(name + " R");
            } else {
                mLabels.push_back(name);
            }
            mChannels += track->inputs;
            mTracks.push_back(std::move(track));
        }
        if (mTracks.empty() || mLength <= 0) return false;
        mRing = std::make_unique<MultiChannelRing>(mChannels, kRate * 2);
        mRunning.store(true);
        mReader = std::thread([this] { readLoop(); });
        return true;
    }

    void stop() override {
        mRunning.store(false);
        mWakeReader.signal();
        if (mReader.joinable()) mReader.join();
    }

    int32_t channels() const override { return mChannels; }
    std::vector<std::string> channelLabels() const override { return mLabels; }

    void setPlaying(bool playing) override {
        mPlaying.store(playing);
        mWakeReader.signal();
    }
    void setLooping(bool looping) override { mLooping.store(looping); }
    void seek(double seconds) override {
        mSeekTo.store(std::clamp<int64_t>(static_cast<int64_t>(seconds * kRate), 0, std::max<int64_t>(0, mLength - 1)));
        mWakeReader.signal();
    }

    bool readBlock(float *const *planar, int32_t frames, int32_t) override {
        mClock.waitNext(static_cast<int64_t>(frames) * 1000000 / kRate);
        mRing->applyDiscard();
        const bool hadAudio = mPlaying.load() && mRing->popPlanar(planar, frames);
        if (!hadAudio) {
            for (int32_t c = 0; c < mChannels; ++c) std::memset(planar[c], 0, sizeof(float) * static_cast<size_t>(frames));
            if (mPlaying.load() && mEnded.load() && mRing->available() < frames) {
                mPlaying.store(false);
                seek(0.0);
            }
        }
        mWakeReader.signal();
        return true;
    }

    SourceStatus status() const override {
        SourceStatus s;
        s.channels = mChannels;
        s.blockFrames = 120;
        s.connected = true;
        s.playing = mPlaying.load();
        s.lengthSeconds = static_cast<double>(mLength) / kRate;
        int64_t pos = mFilePos.load() - (mRing ? mRing->available() : 0);
        while (pos < 0) pos += mLength;
        s.positionSeconds = static_cast<double>(pos % std::max<int64_t>(1, mLength)) / kRate;
        return s;
    }

private:
    struct Track {
        ma_decoder decoder{};
        int32_t fileChannels = 1;
        int32_t inputs = 1;
        int32_t first = 0;
    };
    static constexpr int32_t kChunk = 2048;

    void readLoop() {
        std::vector<float> mix(static_cast<size_t>(kChunk) * static_cast<size_t>(mChannels));
        std::vector<float> raw(static_cast<size_t>(kChunk) * 8);
        int64_t pos = 0;
        while (mRunning.load()) {
            const int64_t target = mSeekTo.exchange(-1);
            if (target >= 0) {
                for (auto &t : mTracks) ma_decoder_seek_to_pcm_frame(&t->decoder, static_cast<ma_uint64>(target));
                pos = target;
                mEnded.store(false);
                mRing->discardWritten();
                mFilePos.store(pos);
            }
            if (mEnded.load() || mRing->freeFrames() < kChunk + 256) {
                mWakeReader.wait(100);
                continue;
            }
            const auto want = static_cast<int32_t>(std::min<int64_t>(kChunk, mLength - pos));
            std::fill(mix.begin(), mix.end(), 0.0f);
            for (auto &t : mTracks) {
                const int32_t fc = t->fileChannels;
                if (raw.size() < static_cast<size_t>(want) * static_cast<size_t>(fc)) {
                    raw.resize(static_cast<size_t>(kChunk) * static_cast<size_t>(fc));
                }
                ma_uint64 got = 0;
                ma_decoder_read_pcm_frames(&t->decoder, raw.data(), static_cast<ma_uint64>(want), &got);
                for (ma_uint64 i = 0; i < got; ++i) {
                    for (int32_t c = 0; c < t->inputs; ++c) {
                        mix[i * static_cast<size_t>(mChannels) + static_cast<size_t>(t->first + c)] =
                                raw[i * static_cast<size_t>(fc) + static_cast<size_t>(c)];
                    }
                }
            }
            if (want > 0) mRing->push(mix.data(), want, mChannels, 0);
            pos += want;
            if (pos >= mLength) {
                if (mLooping.load()) {
                    for (auto &t : mTracks) ma_decoder_seek_to_pcm_frame(&t->decoder, 0);
                    pos = 0;
                } else {
                    mEnded.store(true);
                }
            }
            mFilePos.store(pos);
        }
    }

    std::vector<std::string> mFiles;
    std::vector<std::unique_ptr<Track>> mTracks;
    std::vector<std::string> mLabels;
    std::unique_ptr<MultiChannelRing> mRing;
    std::thread mReader;
    WakeEvent mWakeReader;
    PacedClock mClock;
    int32_t mChannels = 0;
    int64_t mLength = 0;
    std::atomic<bool> mRunning{false}, mPlaying{true}, mLooping{true}, mEnded{false};
    std::atomic<int64_t> mSeekTo{-1}, mFilePos{0};
};

} // namespace

std::unique_ptr<AudioSource> createDemoSource() { return std::make_unique<DemoSource>(); }

std::unique_ptr<AudioSource> createWasapiSource(const CaptureOptions &options) {
    return std::make_unique<WasapiSource>(options);
}

std::unique_ptr<AudioSource> createAsioSource(const CaptureOptions &options, std::shared_ptr<AsioDevice> device) {
    return std::make_unique<AsioSource>(options, std::move(device));
}

void pushToAsioSource(AudioSource *source, const float *in, int32_t frames) {
    static_cast<AsioSource *>(source)->push(in, frames);
}

std::unique_ptr<AudioSource> createMultitrackSource(const std::vector<std::string> &files) {
    return std::make_unique<MultitrackSource>(files);
}

} // namespace monitoreo
