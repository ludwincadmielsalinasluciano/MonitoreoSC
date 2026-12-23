#include "../AudioBackend.h"
#include "../Log.h"

#include <oboe/Oboe.h>
#include <cstdlib>

namespace monitoreo {

namespace {

class OboeBackend final : public AudioBackend,
                          public oboe::AudioStreamDataCallback,
                          public oboe::AudioStreamErrorCallback {
public:
    ~OboeBackend() override { close(); }

    std::vector<AudioDeviceInfo> listOutputDevices() override {
        AudioDeviceInfo def;
        def.id = "";
        def.name = "Salida predeterminada de Android";
        def.minChannels = 2;
        def.maxChannels = 2;
        def.isDefault = true;
        def.isInput = false;
        return {def};
    }

    std::vector<AudioDeviceInfo> listInputDevices() override {
        AudioDeviceInfo def;
        def.id = "";
        def.name = "Micrófono predeterminado de Android";
        def.minChannels = 1;
        def.maxChannels = 2;
        def.isDefault = true;
        def.isInput = true;
        return {def};
    }

    int32_t openOutput(const BackendConfig &cfg, RenderCallback onRender,
                       DisconnectCallback onDisconnect, void *userData) override {
        close();
        mOnRender = onRender;
        mOnCapture = nullptr;
        mOnDisconnect = onDisconnect;
        mUserData = userData;
        mIsInput = false;

        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(cfg.exclusiveMode ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
                ->setFormat(oboe::AudioFormat::Float)
                ->setChannelCount(cfg.preferredChannels >= 1 ? cfg.preferredChannels : 2)
                ->setDataCallback(this)
                ->setErrorCallback(this);

        if (cfg.preferredSampleRate > 0) {
            builder.setSampleRate(cfg.preferredSampleRate);
        }
        if (!cfg.deviceId.empty()) {
            const int id = std::atoi(cfg.deviceId.c_str());
            if (id > 0) builder.setDeviceId(id);
        }

        oboe::Result result = builder.openStream(mStream);
        if (result != oboe::Result::OK) {
            LOGE("Oboe openOutput falló: %s", oboe::convertToText(result));
            mStream.reset();
            return static_cast<int32_t>(result);
        }

        const int32_t targetBuffer = cfg.preferredBufferFrames > 0
                                             ? cfg.preferredBufferFrames
                                             : mStream->getFramesPerBurst() * 2;
        auto sizeResult = mStream->setBufferSizeInFrames(targetBuffer);
        if (!sizeResult) {
            LOGE("setBufferSizeInFrames falló: %s", oboe::convertToText(sizeResult.error()));
        }

        // Empieza en dos ráfagas y sube de una en una solo si este teléfono no alcanza.
        if (cfg.preferredBufferFrames <= 0) mTuner = std::make_unique<oboe::LatencyTuner>(*mStream);
        // Avisa al sistema de la fecha límite para que no baje la velocidad del procesador.
        mStream->setPerformanceHintEnabled(true);

        mChannels = mStream->getChannelCount();
        return kBackendOk;
    }

    int32_t openCapture(const BackendConfig &cfg, CaptureCallback onCapture,
                        DisconnectCallback onDisconnect, void *userData) override {
        close();
        mOnRender = nullptr;
        mOnCapture = onCapture;
        mOnDisconnect = onDisconnect;
        mUserData = userData;
        mIsInput = true;

        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Input)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(cfg.exclusiveMode ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
                ->setInputPreset(oboe::InputPreset::Unprocessed)
                ->setFormat(oboe::AudioFormat::Float)
                ->setChannelCount(cfg.preferredChannels >= 1 ? cfg.preferredChannels : 1)
                ->setDataCallback(this)
                ->setErrorCallback(this);

        if (cfg.preferredSampleRate > 0) {
            builder.setSampleRate(cfg.preferredSampleRate);
        }
        if (!cfg.deviceId.empty()) {
            const int id = std::atoi(cfg.deviceId.c_str());
            if (id > 0) builder.setDeviceId(id);
        }

        oboe::Result result = builder.openStream(mStream);
        if (result != oboe::Result::OK) {
            LOGE("Oboe openCapture falló: %s", oboe::convertToText(result));
            mStream.reset();
            return static_cast<int32_t>(result);
        }

        mChannels = mStream->getChannelCount();
        return kBackendOk;
    }

    int32_t start() override {
        if (!mStream) return kBackendErrorClosed;
        return static_cast<int32_t>(mStream->requestStart());
    }

    int32_t stop() override {
        if (!mStream) return kBackendErrorClosed;
        return static_cast<int32_t>(mStream->requestStop());
    }

    void close() override {
        if (mStream) {
            mStream->close();
            mTuner.reset(); // guarda una referencia al flujo
            mStream.reset();
        }
    }

    bool isOpen() const override { return mStream != nullptr; }

    BackendStreamMetrics metrics() const override {
        BackendStreamMetrics m;
        if (!mStream) return m;
        m.audioApi = static_cast<int32_t>(mStream->getAudioApi());
        m.sampleRate = mStream->getSampleRate();
        m.channelCount = mStream->getChannelCount();
        m.framesPerBurst = mStream->getFramesPerBurst();
        m.bufferSizeFrames = mStream->getBufferSizeInFrames();
        m.bufferCapacityFrames = mStream->getBufferCapacityInFrames();
        m.performanceMode = static_cast<int32_t>(mStream->getPerformanceMode());
        m.sharingMode = static_cast<int32_t>(mStream->getSharingMode());
        m.isInput = mIsInput;
        if (mStream->isXRunCountSupported()) {
            auto xruns = mStream->getXRunCount();
            if (xruns) m.xRunCount = xruns.value();
        }
        auto latency = mStream->calculateLatencyMillis();
        if (latency) m.latencyMillis = latency.value();
        return m;
    }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream * /*stream*/, void *audioData,
                                          int32_t numFrames) override {
        if (!audioData) return oboe::DataCallbackResult::Continue;
        if (mTuner) mTuner->tune();
        if (mIsInput) {
            if (mOnCapture) {
                mOnCapture(mUserData, static_cast<const float *>(audioData), numFrames, mChannels);
            }
        } else {
            if (mOnRender) {
                mOnRender(mUserData, static_cast<float *>(audioData), numFrames, mChannels);
            }
        }
        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream * /*stream*/, oboe::Result error) override {
        if (mOnDisconnect) {
            mOnDisconnect(mUserData, static_cast<int32_t>(error));
        }
    }

private:
    std::shared_ptr<oboe::AudioStream> mStream;
    std::unique_ptr<oboe::LatencyTuner> mTuner;
    int32_t mChannels = 2;
    bool mIsInput = false;
    RenderCallback mOnRender = nullptr;
    CaptureCallback mOnCapture = nullptr;
    DisconnectCallback mOnDisconnect = nullptr;
    void *mUserData = nullptr;
};

} // namespace

std::unique_ptr<AudioBackend> createPlatformAudioBackend() {
    return std::make_unique<OboeBackend>();
}

} // namespace monitoreo
