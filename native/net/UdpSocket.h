#pragma once

#include <cstdint>
#include <string>

namespace monitoreo {

/** Dirección IPv4 en orden de red, comparable y sin asignaciones. */
struct UdpAddress {
    uint32_t ip = 0;
    uint16_t port = 0;
    bool valid() const { return ip != 0 && port != 0; }
    bool operator==(const UdpAddress &o) const { return ip == o.ip && port == o.port; }
    bool operator!=(const UdpAddress &o) const { return !(*this == o); }
    std::string ipText() const;
    static UdpAddress parse(const std::string &ip, uint16_t port);
};

/** Socket UDP IPv4 mínimo para Windows y Android, marcado como voz (DSCP EF) para el WiFi. */
class UdpSocket {
public:
    UdpSocket() = default;
    ~UdpSocket() { close(); }
    UdpSocket(const UdpSocket &) = delete;
    UdpSocket &operator=(const UdpSocket &) = delete;

    /** `port` 0 = cualquiera libre. */
    bool open(uint16_t port);
    void close();
    bool isOpen() const { return mHandle != kInvalid; }
    uint16_t localPort() const;

    bool sendTo(const UdpAddress &to, const void *data, int32_t bytes);
    /** Bytes recibidos, 0 si pasó `timeoutMs` sin datos y <0 si el socket falló. */
    int32_t receiveFrom(void *data, int32_t capacity, UdpAddress &from, int32_t timeoutMs);

    /** Windows ignora DSCP por socket: hay que declarar un flujo de voz por destino (qWAVE). */
    uint32_t addVoiceFlow(const UdpAddress &to);
    void removeVoiceFlow(uint32_t flow);

private:
    static constexpr intptr_t kInvalid = -1;
    intptr_t mHandle = kInvalid;
    void *mQos = nullptr;
};

uint64_t monotonicMicros();

} // namespace monitoreo
