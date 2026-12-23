#include "../AudioBackend.h"
#include "../Log.h"

#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#define MA_NO_ENCODING
#define MA_NO_GENERATION
#define MA_NO_ENGINE
#define MA_NO_NODE_GRAPH
#define MA_NO_RESOURCE_MANAGER
#define MA_ENABLE_ONLY_SPECIFIC_BACKENDS
#define MA_ENABLE_WASAPI
#include "../../third_party/miniaudio.h"

#include <algorithm>
#include <atomic>
#include <cstring>

namespace monitoreo {

namespace {

std::string wideToUtf8(const wchar_t *wstr) {
    if (!wstr || wstr[0] == L'\0') return {};
    const int needed = WideCharToMultiByte(CP_UTF8, 0, wstr, -1, nullptr, 0, nullptr, nullptr);
    if (needed <= 1) return {};
    std::string out(static_cast<size_t>(needed - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, wstr, -1, out.data(), needed, nullptr, nullptr);
    return out;
}

bool utf8ToWideFixed(const std::string &utf8, wchar_t *dst, size_t dstCount) {
    if (utf8.empty() || !dst || dstCount == 0) return false;
    std::memset(dst, 0, dstCount * sizeof(wchar_t));
    const int written = MultiByteToWideChar(CP_UTF8, 0, utf8.c_str(), -1, dst, static_cast<int>(dstCount));
    return written > 0;
}

class WasapiBackend final : public AudioBackend {
public:
    WasapiBackend() {
        ma_backend backends[] = {ma_backend_wasapi};
        ma_context_config ctxCfg = ma_context_config_init();
        ctxCfg.threadPriority = ma_thread_priority_realtime;
        if (ma_context_init(backends, 1, &ctxCfg, &mContext) == MA_SUCCESS) {
            mContextReady = true;
        } else {
            LOGE("WasapiBackend: ma_context_init falló");
        }
    }

    ~WasapiBackend() override {
        close();
        if (mContextReady) {
            ma_context_uninit(&mContext);
            mContextReady = false;
        }
    }

    std::vector<AudioDeviceInfo> listOutputDevices() override {
        return listDevices(ma_device_type_playback);
    }

    std::vector<AudioDeviceInfo> listInputDevices() override {
        return listDevices(ma_device_type_capture);
    }

    int32_t openOutput(const BackendConfig &cfg, RenderCallback onRender,
                       DisconnectCallback onDisconnect, void *userData) override {
        close();
        if (!mContextReady) return kBackendErrorUnavailable;

        mOnRender = onRender;
        mOnCapture = nullptr;
        mOnDisconnect = onDisconnect;
        mUserData = userData;
        mIsInput = false;
        mClosing.store(false, std::memory_order_release);
        mStarted.store(false, std::memory_order_release);

        ma_device_id explicitId{};
        bool useExplicitId = false;
        if (!cfg.deviceId.empty()) {
            useExplicitId = utf8ToWideFixed(cfg.deviceId, explicitId.wasapi,
                                            sizeof(explicitId.wasapi) / sizeof(explicitId.wasapi[0]));
        }

        auto tryInit = [&](bool exclusive, int32_t channels) -> ma_result {
            ma_device_config devCfg = ma_device_config_init(ma_device_type_playback);
            devCfg.sampleRate = cfg.preferredSampleRate > 0 ? static_cast<ma_uint32>(cfg.preferredSampleRate) : 0;
            devCfg.playback.format = ma_format_f32;
            devCfg.playback.channels = static_cast<ma_uint32>(channels > 0 ? channels : 2);
            devCfg.playback.pDeviceID = useExplicitId ? &explicitId : nullptr;
            devCfg.playback.shareMode = exclusive ? ma_share_mode_exclusive : ma_share_mode_shared;
            devCfg.performanceProfile = ma_performance_profile_low_latency;
            devCfg.noPreSilencedOutputBuffer = MA_TRUE;
            devCfg.noClip = MA_TRUE;
            if (cfg.preferredBufferFrames > 0) {
                devCfg.periodSizeInFrames = static_cast<ma_uint32>(cfg.preferredBufferFrames);
            } else {
                devCfg.periodSizeInMilliseconds = 10;
            }
            devCfg.periods = 2;
            devCfg.wasapi.usage = ma_wasapi_usage_pro_audio;
            devCfg.wasapi.noAutoStreamRouting = MA_TRUE;
            devCfg.dataCallback = &WasapiBackend::dataCallbackStatic;
            devCfg.notificationCallback = &WasapiBackend::notificationCallbackStatic;
            devCfg.pUserData = this;
            return ma_device_init(&mContext, &devCfg, &mDevice);
        };

        const int32_t wantedChannels = cfg.preferredChannels >= 1 ? cfg.preferredChannels : 2;
        ma_result r = tryInit(cfg.exclusiveMode, wantedChannels);
        if (r != MA_SUCCESS && cfg.exclusiveMode) {
            LOGI("WASAPI salida Exclusive rechazado; cayendo a Shared");
            r = tryInit(false, wantedChannels);
        }
        if (r != MA_SUCCESS && wantedChannels > 2) {
            LOGI("WASAPI salida con %d canales no disponible; cayendo a Estéreo", wantedChannels);
            r = tryInit(false, 2);
        }
        if (r != MA_SUCCESS && useExplicitId) {
            LOGI("Dispositivo de salida no disponible; usando predeterminado de Windows");
            useExplicitId = false;
            r = tryInit(false, 2);
        }
        if (r != MA_SUCCESS) {
            LOGE("WasapiBackend: ma_device_init (salida) falló (%d)", static_cast<int>(r));
            return kBackendErrorUnavailable;
        }

        mDeviceOpen = true;
        LOGI("WASAPI salida: \"%s\" sr=%u ch=%u burst=%u periods=%u share=%s",
             mDevice.playback.name, mDevice.sampleRate, mDevice.playback.channels,
             mDevice.playback.internalPeriodSizeInFrames, mDevice.playback.internalPeriods,
             mDevice.playback.shareMode == ma_share_mode_exclusive ? "Exclusive" : "Shared");
        return kBackendOk;
    }

    int32_t openCapture(const BackendConfig &cfg, CaptureCallback onCapture,
                        DisconnectCallback onDisconnect, void *userData) override {
        close();
        if (!mContextReady) return kBackendErrorUnavailable;

        mOnRender = nullptr;
        mOnCapture = onCapture;
        mOnDisconnect = onDisconnect;
        mUserData = userData;
        mIsInput = true;
        mClosing.store(false, std::memory_order_release);
        mStarted.store(false, std::memory_order_release);

        ma_device_id explicitId{};
        bool useExplicitId = false;
        if (!cfg.deviceId.empty()) {
            useExplicitId = utf8ToWideFixed(cfg.deviceId, explicitId.wasapi,
                                            sizeof(explicitId.wasapi) / sizeof(explicitId.wasapi[0]));
        }

        auto tryInit = [&](bool exclusive, int32_t channels) -> ma_result {
            ma_device_config devCfg = ma_device_config_init(ma_device_type_capture);
            devCfg.sampleRate = cfg.preferredSampleRate > 0 ? static_cast<ma_uint32>(cfg.preferredSampleRate) : 0;
            devCfg.capture.format = ma_format_f32;
            devCfg.capture.channels = static_cast<ma_uint32>(channels > 0 ? channels : 0);
            devCfg.capture.pDeviceID = useExplicitId ? &explicitId : nullptr;
            devCfg.capture.shareMode = exclusive ? ma_share_mode_exclusive : ma_share_mode_shared;
            devCfg.performanceProfile = ma_performance_profile_low_latency;
            if (cfg.preferredBufferFrames > 0) {
                devCfg.periodSizeInFrames = static_cast<ma_uint32>(cfg.preferredBufferFrames);
            } else {
                devCfg.periodSizeInMilliseconds = 5;
            }
            devCfg.periods = 2;
            devCfg.wasapi.usage = ma_wasapi_usage_pro_audio;
            devCfg.wasapi.noAutoStreamRouting = MA_TRUE;
            devCfg.dataCallback = &WasapiBackend::dataCallbackStatic;
            devCfg.notificationCallback = &WasapiBackend::notificationCallbackStatic;
            devCfg.pUserData = this;
            return ma_device_init(&mContext, &devCfg, &mDevice);
        };

        // 0 = usar todos los canales nativos de la interfaz si el usuario no pidió un número exacto.
        const int32_t wantedChannels = cfg.preferredChannels;
        ma_result r = tryInit(cfg.exclusiveMode, wantedChannels);
        if (r != MA_SUCCESS && cfg.exclusiveMode) {
            LOGI("WASAPI captura Exclusive rechazado; cayendo a Shared");
            r = tryInit(false, wantedChannels);
        }
        if (r != MA_SUCCESS && wantedChannels != 0 && wantedChannels > 2) {
            LOGI("WASAPI captura con %d canales falló; probando canales nativos", wantedChannels);
            r = tryInit(false, 0);
        }
        if (r != MA_SUCCESS && useExplicitId) {
            LOGI("Dispositivo de captura no disponible; usando predeterminado de Windows");
            useExplicitId = false;
            r = tryInit(false, 0);
        }
        if (r != MA_SUCCESS) {
            LOGE("WasapiBackend: ma_device_init (captura) falló (%d)", static_cast<int>(r));
            return kBackendErrorUnavailable;
        }

        mDeviceOpen = true;
        LOGI("WASAPI captura: \"%s\" sr=%u ch=%u burst=%u periods=%u share=%s",
             mDevice.capture.name, mDevice.sampleRate, mDevice.capture.channels,
             mDevice.capture.internalPeriodSizeInFrames, mDevice.capture.internalPeriods,
             mDevice.capture.shareMode == ma_share_mode_exclusive ? "Exclusive" : "Shared");
        return kBackendOk;
    }

    int32_t start() override {
        if (!mDeviceOpen) return kBackendErrorClosed;
        if (mStarted.load(std::memory_order_acquire)) return kBackendOk;
        ma_result r = ma_device_start(&mDevice);
        if (r != MA_SUCCESS) {
            LOGE("WasapiBackend: ma_device_start falló (%d)", static_cast<int>(r));
            return kBackendErrorInternal;
        }
        mStarted.store(true, std::memory_order_release);
        return kBackendOk;
    }

    int32_t stop() override {
        if (!mDeviceOpen) return kBackendErrorClosed;
        if (!mStarted.load(std::memory_order_acquire)) return kBackendOk;
        mClosing.store(true, std::memory_order_release);
        ma_result r = ma_device_stop(&mDevice);
        mClosing.store(false, std::memory_order_release);
        if (r != MA_SUCCESS) return kBackendErrorInternal;
        mStarted.store(false, std::memory_order_release);
        return kBackendOk;
    }

    void close() override {
        if (!mDeviceOpen) return;
        mClosing.store(true, std::memory_order_release);
        mStarted.store(false, std::memory_order_release);
        ma_device_uninit(&mDevice);
        mDeviceOpen = false;
    }

    bool isOpen() const override { return mDeviceOpen; }

    BackendStreamMetrics metrics() const override {
        BackendStreamMetrics m;
        if (!mDeviceOpen) return m;
        m.audioApi = kApiWasapi;
        m.sampleRate = static_cast<int32_t>(mDevice.sampleRate);
        m.isInput = mIsInput;
        if (mIsInput) {
            m.channelCount = static_cast<int32_t>(mDevice.capture.channels);
            const int32_t burst = static_cast<int32_t>(mDevice.capture.internalPeriodSizeInFrames);
            const int32_t periods = static_cast<int32_t>(
                    mDevice.capture.internalPeriods > 0 ? mDevice.capture.internalPeriods : 2);
            m.framesPerBurst = burst;
            m.bufferSizeFrames = burst * periods;
            m.bufferCapacityFrames = burst * periods;
            m.sharingMode = mDevice.capture.shareMode == ma_share_mode_exclusive ? kShareExclusive : kShareShared;
        } else {
            m.channelCount = static_cast<int32_t>(mDevice.playback.channels);
            const int32_t burst = static_cast<int32_t>(mDevice.playback.internalPeriodSizeInFrames);
            const int32_t periods = static_cast<int32_t>(
                    mDevice.playback.internalPeriods > 0 ? mDevice.playback.internalPeriods : 2);
            m.framesPerBurst = burst;
            m.bufferSizeFrames = burst * periods;
            m.bufferCapacityFrames = burst * periods;
            m.sharingMode = mDevice.playback.shareMode == ma_share_mode_exclusive ? kShareExclusive : kShareShared;
        }
        m.performanceMode = kPerfLowLatency;
        m.xRunCount = 0;
        if (m.sampleRate > 0 && m.bufferSizeFrames > 0) {
            m.latencyMillis = (static_cast<double>(m.bufferSizeFrames) * 1000.0) / static_cast<double>(m.sampleRate);
        }
        return m;
    }

private:
    std::vector<AudioDeviceInfo> listDevices(ma_device_type type) {
        std::vector<AudioDeviceInfo> result;
        if (!mContextReady) return result;

        ma_device_info *playbackInfos = nullptr;
        ma_uint32 playbackCount = 0;
        ma_device_info *captureInfos = nullptr;
        ma_uint32 captureCount = 0;
        if (ma_context_get_devices(&mContext, &playbackInfos, &playbackCount, &captureInfos, &captureCount) !=
            MA_SUCCESS) {
            return result;
        }

        const bool isCapture = (type == ma_device_type_capture);
        ma_device_info *infos = isCapture ? captureInfos : playbackInfos;
        ma_uint32 count = isCapture ? captureCount : playbackCount;

        result.reserve(count);
        for (ma_uint32 i = 0; i < count; ++i) {
            AudioDeviceInfo info;
            info.id = wideToUtf8(infos[i].id.wasapi);
            info.name = infos[i].name;
            info.isDefault = infos[i].isDefault == MA_TRUE;
            info.isInput = isCapture;
            info.minChannels = 1;
            info.maxChannels = isCapture ? 1 : 2;
            info.nativeSampleRate = 0;

            ma_device_info detailed{};
            if (ma_context_get_device_info(&mContext, type, &infos[i].id, &detailed) == MA_SUCCESS) {
                int32_t minCh = 1024;
                int32_t maxCh = 0;
                for (ma_uint32 f = 0; f < detailed.nativeDataFormatCount; ++f) {
                    const int32_t ch = static_cast<int32_t>(detailed.nativeDataFormats[f].channels);
                    const int32_t sr = static_cast<int32_t>(detailed.nativeDataFormats[f].sampleRate);
                    if (ch > 0) {
                        minCh = std::min(minCh, ch);
                        maxCh = std::max(maxCh, ch);
                    }
                    if (sr > info.nativeSampleRate) {
                        info.nativeSampleRate = sr;
                    }
                }
                if (maxCh > 0) {
                    info.minChannels = minCh;
                    info.maxChannels = maxCh;
                }
            }
            result.push_back(std::move(info));
        }
        return result;
    }

    static void dataCallbackStatic(ma_device *pDevice, void *pOutput, const void *pInput,
                                   ma_uint32 frameCount) {
        auto *self = static_cast<WasapiBackend *>(pDevice->pUserData);
        if (!self) return;
        if (self->mIsInput) {
            if (self->mOnCapture && pInput) {
                self->mOnCapture(self->mUserData, static_cast<const float *>(pInput),
                                 static_cast<int32_t>(frameCount),
                                 static_cast<int32_t>(pDevice->capture.channels));
            }
        } else {
            if (self->mOnRender && pOutput) {
                self->mOnRender(self->mUserData, static_cast<float *>(pOutput),
                                static_cast<int32_t>(frameCount),
                                static_cast<int32_t>(pDevice->playback.channels));
            }
        }
    }

    static void notificationCallbackStatic(const ma_device_notification *pNotification) {
        if (!pNotification || !pNotification->pDevice) return;
        auto *self = static_cast<WasapiBackend *>(pNotification->pDevice->pUserData);
        if (!self || self->mClosing.load(std::memory_order_acquire)) return;

        if (pNotification->type == ma_device_notification_type_stopped ||
            pNotification->type == ma_device_notification_type_rerouted ||
            pNotification->type == ma_device_notification_type_interruption_began) {
            if (self->mStarted.exchange(false, std::memory_order_acq_rel) && self->mOnDisconnect) {
                self->mOnDisconnect(self->mUserData, kBackendErrorDisconnected);
            }
        }
    }

    ma_context mContext{};
    bool mContextReady = false;
    ma_device mDevice{};
    bool mDeviceOpen = false;
    bool mIsInput = false;
    std::atomic<bool> mClosing{false};
    std::atomic<bool> mStarted{false};

    RenderCallback mOnRender = nullptr;
    CaptureCallback mOnCapture = nullptr;
    DisconnectCallback mOnDisconnect = nullptr;
    void *mUserData = nullptr;
};

} // namespace

std::unique_ptr<AudioBackend> createPlatformAudioBackend() {
    return std::make_unique<WasapiBackend>();
}

} // namespace monitoreo
