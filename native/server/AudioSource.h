#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace monitoreo {

struct SourceStatus {
    int32_t channels = 0;
    int32_t sampleRate = 48000;
    int32_t blockFrames = 0;
    double latencyMs = 0.0;
    int64_t overflows = 0;
    bool connected = false;
    // Solo para archivos multipista.
    bool playing = false;
    double positionSeconds = 0.0;
    double lengthSeconds = 0.0;
};

/** De dónde salen los canales. Siempre entrega 48 kHz, en bloques planos por canal. */
class AudioSource {
public:
    virtual ~AudioSource() = default;
    virtual bool start() = 0;
    virtual void stop() = 0;
    virtual int32_t channels() const = 0;
    virtual std::vector<std::string> channelLabels() const = 0;
    /** Espera hasta `timeoutMs` un bloque completo. false = todavía no hay audio. */
    virtual bool readBlock(float *const *planar, int32_t frames, int32_t timeoutMs) = 0;
    virtual SourceStatus status() const = 0;

    virtual void setPlaying(bool /*playing*/) {}
    virtual void setLooping(bool /*looping*/) {}
    virtual void seek(double /*seconds*/) {}
};

/** Cola SPSC intercalada de N canales entre el callback del dispositivo y el hilo de mezcla. */
class MultiChannelRing {
public:
    MultiChannelRing(int32_t channels, int32_t capacityFrames);

    int32_t channels() const { return mChannels; }
    int64_t available() const;
    /** Espacio que el productor puede usar ya; lo descartado cuenta cuando el consumidor lo suelta. */
    int64_t freeFrames() const {
        return mCapacity - (mWrite.load(std::memory_order_relaxed) - mRead.load(std::memory_order_acquire));
    }
    int64_t writeIndex() const { return mWrite.load(std::memory_order_acquire); }
    int64_t readIndex() const { return mRead.load(std::memory_order_acquire); }

    /** Copia desde un bloque intercalado de `srcChannels`, empezando en `firstChannel`. */
    bool push(const float *interleaved, int32_t frames, int32_t srcChannels, int32_t firstChannel);
    bool popPlanar(float *const *planar, int32_t frames);
    bool popInterleaved(float *out, int32_t frames);
    /** El productor pide tirar todo lo escrito hasta ahora (para saltar de posición). */
    void discardWritten() { mDiscardTo.store(mWrite.load(std::memory_order_relaxed), std::memory_order_release); }
    /** El consumidor conserva solo lo más reciente si se atrasó. */
    void keepNewest(int64_t frames);
    /** Hilo consumidor: suelta lo descartado aunque ahora no vaya a leer (en pausa). */
    void applyDiscard();

private:
    const int32_t mChannels;
    const int64_t mCapacity;
    std::vector<float> mData;
    std::atomic<int64_t> mWrite{0};
    std::atomic<int64_t> mRead{0};
    std::atomic<int64_t> mDiscardTo{0};
};

/** Evento de Windows con reinicio automático; se puede señalar desde un callback de audio. */
class WakeEvent {
public:
    WakeEvent();
    ~WakeEvent();
    WakeEvent(const WakeEvent &) = delete;
    WakeEvent &operator=(const WakeEvent &) = delete;
    void signal();
    bool wait(int32_t timeoutMs);

private:
    void *mHandle = nullptr;
};

/** Marca el paso cuando no hay dispositivo de entrada (demo y archivos). */
class PacedClock {
public:
    PacedClock();
    ~PacedClock();
    PacedClock(const PacedClock &) = delete;
    PacedClock &operator=(const PacedClock &) = delete;
    void waitNext(int64_t periodMicros);
    void reset() { mNextUs = 0; }

private:
    void *mTimer = nullptr;
    int64_t mNextUs = 0;
};

/** Convierte bloques intercalados de N canales a 48 kHz cuando la consola usa otra frecuencia. */
class RateConverter {
public:
    RateConverter();
    ~RateConverter();
    bool configure(int32_t channels, int32_t inputRate);
    bool active() const { return mActive; }
    /** Devuelve las muestras escritas en `out` (con espacio para `capacity`). */
    int32_t process(const float *in, int32_t frames, float *out, int32_t capacity);

private:
    struct Impl;
    std::unique_ptr<Impl> mImpl;
    bool mActive = false;
};

struct CaptureOptions {
    std::string deviceId;
    int32_t bufferFrames = 0;
    bool exclusive = false;
    int32_t firstChannel = 0;
    int32_t channels = 0; // 0 = todos (máximo 32)
};

class AsioDevice;

std::unique_ptr<AudioSource> createDemoSource();
std::unique_ptr<AudioSource> createWasapiSource(const CaptureOptions &options);
std::unique_ptr<AudioSource> createAsioSource(const CaptureOptions &options, std::shared_ptr<AsioDevice> device);
/** Entrega a una fuente creada con createAsioSource() el bloque que llegó del driver. */
void pushToAsioSource(AudioSource *source, const float *in, int32_t frames);
std::unique_ptr<AudioSource> createMultitrackSource(const std::vector<std::string> &files);

} // namespace monitoreo
