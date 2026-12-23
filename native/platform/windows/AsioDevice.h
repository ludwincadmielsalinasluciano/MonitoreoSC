#pragma once

#include "../AudioBackend.h"

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace monitoreo {

struct AsioInfo {
    int32_t inputs = 0;
    int32_t outputs = 0;
    int32_t sampleRate = 0;
    int32_t bufferFrames = 0;
    double inputLatencyMs = 0.0;
    double outputLatencyMs = 0.0;
    std::vector<std::string> inputNames;
};

/**
 * Driver ASIO en dúplex: muchas consolas solo entregan todos sus canales por ASIO.
 *
 * ASIO no pasa datos de usuario a sus callbacks y sus drivers son objetos COM de un solo
 * hilo, así que hay un único dispositivo abierto a la vez y todo se ejecuta en un hilo propio
 * con cola de mensajes.
 */
class AsioDevice {
public:
    /** `in` y `out` vienen intercalados. `out` llega en silencio y puede ser nulo. */
    using ProcessCallback = void (*)(void *user, const float *in, int32_t inputs, float *out, int32_t outputs,
                                     int32_t frames);

    AsioDevice();
    ~AsioDevice();
    AsioDevice(const AsioDevice &) = delete;
    AsioDevice &operator=(const AsioDevice &) = delete;

    static std::vector<AudioDeviceInfo> listDrivers();

    /** Intenta 48 kHz; si la consola manda el reloj, conserva la frecuencia que tenga. */
    int32_t open(const std::string &driverId, int32_t preferredFrames);
    int32_t start(ProcessCallback callback, void *user);
    void close();
    void showControlPanel();

    bool isOpen() const;
    /** true si el driver pidió reiniciarse (cambio de frecuencia o de búfer) o se desconectó. */
    bool needsRestart() const;
    AsioInfo info() const;

private:
    struct Impl;
    std::unique_ptr<Impl> mImpl;
};

} // namespace monitoreo
