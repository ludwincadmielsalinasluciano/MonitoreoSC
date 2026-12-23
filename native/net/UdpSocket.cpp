#include "UdpSocket.h"

#include <chrono>
#include <cstring>

#if defined(_WIN32)
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <qos2.h>
#ifndef SIO_UDP_CONNRESET
#define SIO_UDP_CONNRESET _WSAIOW(IOC_VENDOR, 12)
#endif
#else
#include <arpa/inet.h>
#include <cerrno>
#include <netinet/in.h>
#include <netinet/ip.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>
#endif

namespace monitoreo {

namespace {

sockaddr_in toSockaddr(const UdpAddress &a) {
    sockaddr_in s{};
    s.sin_family = AF_INET;
    s.sin_addr.s_addr = a.ip;
    s.sin_port = a.port;
    return s;
}

#if defined(_WIN32)
bool ensureWinsock() {
    static const bool ok = [] {
        WSADATA data;
        return WSAStartup(MAKEWORD(2, 2), &data) == 0;
    }();
    return ok;
}
#endif

} // namespace

uint64_t monotonicMicros() {
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::microseconds>(
                                         std::chrono::steady_clock::now().time_since_epoch())
                                         .count());
}

std::string UdpAddress::ipText() const {
    char text[INET_ADDRSTRLEN] = {0};
    in_addr a{};
    a.s_addr = ip;
    if (!inet_ntop(AF_INET, &a, text, sizeof(text))) return {};
    return text;
}

UdpAddress UdpAddress::parse(const std::string &ip, uint16_t port) {
    UdpAddress out;
#if defined(_WIN32)
    if (!ensureWinsock()) return out;
#endif
    in_addr a{};
    if (inet_pton(AF_INET, ip.c_str(), &a) != 1) return out;
    out.ip = a.s_addr;
    out.port = htons(port);
    return out;
}

bool UdpSocket::open(uint16_t port) {
    close();
#if defined(_WIN32)
    if (!ensureWinsock()) return false;
    const SOCKET s = ::socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (s == INVALID_SOCKET) return false;
    // Sin esto, un teléfono que se va hace fallar la recepción de todos los demás.
    BOOL connReset = FALSE;
    DWORD ignored = 0;
    WSAIoctl(s, SIO_UDP_CONNRESET, &connReset, sizeof(connReset), nullptr, 0, &ignored, nullptr, nullptr);
#else
    const int s = ::socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, IPPROTO_UDP);
    if (s < 0) return false;
    const int tos = 0xB8; // DSCP EF: cola de voz (WMM)
    ::setsockopt(s, IPPROTO_IP, IP_TOS, &tos, sizeof(tos));
#endif
    const int size = 512 * 1024;
    ::setsockopt(s, SOL_SOCKET, SO_SNDBUF, reinterpret_cast<const char *>(&size), sizeof(size));
    ::setsockopt(s, SOL_SOCKET, SO_RCVBUF, reinterpret_cast<const char *>(&size), sizeof(size));

    sockaddr_in local{};
    local.sin_family = AF_INET;
    local.sin_addr.s_addr = htonl(INADDR_ANY);
    local.sin_port = htons(port);
    if (::bind(s, reinterpret_cast<sockaddr *>(&local), sizeof(local)) != 0) {
#if defined(_WIN32)
        ::closesocket(s);
#else
        ::close(s);
#endif
        return false;
    }
    mHandle = static_cast<intptr_t>(s);
#if defined(_WIN32)
    QOS_VERSION version = {1, 0};
    HANDLE qos = nullptr;
    if (QOSCreateHandle(&version, &qos)) mQos = qos;
#endif
    return true;
}

void UdpSocket::close() {
    if (mHandle == kInvalid) return;
#if defined(_WIN32)
    if (mQos) {
        QOSCloseHandle(mQos);
        mQos = nullptr;
    }
    ::closesocket(static_cast<SOCKET>(mHandle));
#else
    ::close(static_cast<int>(mHandle));
#endif
    mHandle = kInvalid;
}

uint16_t UdpSocket::localPort() const {
    if (mHandle == kInvalid) return 0;
    sockaddr_in a{};
    socklen_t len = sizeof(a);
#if defined(_WIN32)
    if (::getsockname(static_cast<SOCKET>(mHandle), reinterpret_cast<sockaddr *>(&a), &len) != 0) return 0;
#else
    if (::getsockname(static_cast<int>(mHandle), reinterpret_cast<sockaddr *>(&a), &len) != 0) return 0;
#endif
    return ntohs(a.sin_port);
}

bool UdpSocket::sendTo(const UdpAddress &to, const void *data, int32_t bytes) {
    if (mHandle == kInvalid || !to.valid()) return false;
    const sockaddr_in a = toSockaddr(to);
#if defined(_WIN32)
    return ::sendto(static_cast<SOCKET>(mHandle), static_cast<const char *>(data), bytes, 0,
                    reinterpret_cast<const sockaddr *>(&a), sizeof(a)) == bytes;
#else
    return ::sendto(static_cast<int>(mHandle), data, static_cast<size_t>(bytes), MSG_DONTWAIT,
                    reinterpret_cast<const sockaddr *>(&a), sizeof(a)) == bytes;
#endif
}

int32_t UdpSocket::receiveFrom(void *data, int32_t capacity, UdpAddress &from, int32_t timeoutMs) {
    if (mHandle == kInvalid) return -1;
    sockaddr_in a{};
    socklen_t len = sizeof(a);
#if defined(_WIN32)
    WSAPOLLFD pfd{};
    pfd.fd = static_cast<SOCKET>(mHandle);
    pfd.events = POLLRDNORM;
    const int ready = WSAPoll(&pfd, 1, timeoutMs);
    if (ready == 0) return 0;
    if (ready < 0) return -1;
    const int got = ::recvfrom(static_cast<SOCKET>(mHandle), static_cast<char *>(data), capacity, 0,
                               reinterpret_cast<sockaddr *>(&a), &len);
    if (got == SOCKET_ERROR) {
        const int err = WSAGetLastError();
        return (err == WSAECONNRESET || err == WSAEMSGSIZE || err == WSAEWOULDBLOCK || err == WSAENETRESET) ? 0 : -1;
    }
#else
    pollfd pfd{};
    pfd.fd = static_cast<int>(mHandle);
    pfd.events = POLLIN;
    const int ready = ::poll(&pfd, 1, timeoutMs);
    if (ready == 0) return 0;
    if (ready < 0) return errno == EINTR ? 0 : -1;
    const auto got = static_cast<int>(::recvfrom(static_cast<int>(mHandle), data, static_cast<size_t>(capacity), 0,
                                                 reinterpret_cast<sockaddr *>(&a), &len));
    if (got < 0) return (errno == EAGAIN || errno == EINTR || errno == ECONNREFUSED) ? 0 : -1;
#endif
    from.ip = a.sin_addr.s_addr;
    from.port = a.sin_port;
    return got;
}

uint32_t UdpSocket::addVoiceFlow(const UdpAddress &to) {
#if defined(_WIN32)
    if (!mQos || mHandle == kInvalid) return 0;
    sockaddr_in a = toSockaddr(to);
    QOS_FLOWID flow = 0;
    if (QOSAddSocketToFlow(mQos, static_cast<SOCKET>(mHandle), reinterpret_cast<PSOCKADDR>(&a),
                           QOSTrafficTypeVoice, QOS_NON_ADAPTIVE_FLOW, &flow)) {
        return flow;
    }
#else
    (void) to;
#endif
    return 0;
}

void UdpSocket::removeVoiceFlow(uint32_t flow) {
#if defined(_WIN32)
    if (mQos && flow != 0) QOSRemoveSocketFromFlow(mQos, 0, flow, 0);
#else
    (void) flow;
#endif
}

} // namespace monitoreo
