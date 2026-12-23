#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace monitoreo {

enum BackendResult : int32_t {
    kBackendOk = 0,
    kBackendErrorClosed = -1,
    kBackendErrorDisconnected = -2,
    kBackendErrorUnavailable = -3,
    kBackendErrorInternal = -4,
};

enum AudioApiCode : int32_t {
    kApiUnspecified = 0,
    kApiOpenSLES = 1,
    kApiAAudio = 2,
    kApiWasapi = 3,
    kApiAsio = 4,
};

enum PerformanceModeCode : int32_t {
    kPerfNone = 10,
    kPerfPowerSaving = 11,
    kPerfLowLatency = 12,
};

enum SharingModeCode : int32_t {
    kShareExclusive = 0,
    kShareShared = 1,
};

struct AudioDeviceInfo {
    std::string id;
    std::string name;
    int32_t minChannels = 1;
    int32_t maxChannels = 2;
    int32_t nativeSampleRate = 0;
    bool isDefault = false;
    bool isInput = false;
};

struct BackendConfig {
    /** Vacío = dispositivo predeterminado del sistema. */
    std::string deviceId;
    /** 0 = tamaño automático de baja latencia del sistema. */
    int32_t preferredBufferFrames = 0;
    /** 0 = usar máximo nativo o 2 en salida; >0 = canales solicitados. */
    int32_t preferredChannels = 2;
    /** 0 = frecuencia nativa del dispositivo. */
    int32_t preferredSampleRate = 0;
    /** false = Shared (estable por defecto); true = intenta Exclusive con fallback a Shared. */
    bool exclusiveMode = false;
    /** true = fallar si `deviceId` no está, en vez de usar otro dispositivo sin avisar. */
    bool strictDevice = false;
};

struct BackendStreamMetrics {
    int32_t audioApi = kApiUnspecified;
    int32_t sampleRate = 0;
    int32_t channelCount = 0;
    int32_t framesPerBurst = 0;
    int32_t bufferSizeFrames = 0;
    int32_t bufferCapacityFrames = 0;
    int32_t performanceMode = kPerfLowLatency;
    int32_t sharingMode = -1;
    int32_t xRunCount = -1;
    double latencyMillis = -1.0;
    bool isInput = false;
};

/**
 * Interfaz abstracta de flujo de audio nativo (salida y captura).
 *  - Windows: WasapiBackend (WASAPI Pro Audio mediante miniaudio).
 *  - Android: OboeBackend (AAudio / OpenSL ES mediante Oboe).
 */
class AudioBackend {
public:
    using RenderCallback = void (*)(void *userData, float *out, int32_t numFrames, int32_t channels);
    using CaptureCallback = void (*)(void *userData, const float *in, int32_t numFrames, int32_t channels);
    using DisconnectCallback = void (*)(void *userData, int32_t errorCode);

    virtual ~AudioBackend() = default;

    virtual std::vector<AudioDeviceInfo> listOutputDevices() = 0;
    virtual std::vector<AudioDeviceInfo> listInputDevices() = 0;

    virtual int32_t openOutput(const BackendConfig &config, RenderCallback onRender,
                               DisconnectCallback onDisconnect, void *userData) = 0;
    virtual int32_t openCapture(const BackendConfig &config, CaptureCallback onCapture,
                                DisconnectCallback onDisconnect, void *userData) = 0;

    virtual int32_t start() = 0;
    virtual int32_t stop() = 0;
    virtual void close() = 0;

    virtual bool isOpen() const = 0;
    virtual BackendStreamMetrics metrics() const = 0;
};

/** Fábrica de backend nativo según la plataforma de compilación. */
std::unique_ptr<AudioBackend> createPlatformAudioBackend();

} // namespace monitoreo
