#include "../core/JitterBuffer.h"
#include "../core/PacketProtocol.h"

#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <mmsystem.h>

#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr int32_t kFrameUs = 2500;          // 2.5 ms @ 48 kHz (400 pkt/s)
constexpr uint16_t kSimOpusBytes = 50;      // 160 kbps @ 400 pkt/s = 50 bytes/trama

uint64_t steadyMicros() {
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::microseconds>(
                                         std::chrono::steady_clock::now().time_since_epoch())
                                         .count());
}

void sleepUntilMicros(uint64_t targetUs) {
    while (true) {
        const uint64_t now = steadyMicros();
        if (now >= targetUs) break;
        const uint64_t remain = targetUs - now;
        if (remain > 1500) {
            std::this_thread::sleep_for(std::chrono::microseconds(500));
        } else {
            std::this_thread::yield();
        }
    }
}

int runSender(const char *destIp, uint16_t port, double seconds, int musicians, bool quiet) {
    SOCKET sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (sock == INVALID_SOCKET) {
        std::fprintf(stderr, "No se pudo abrir socket UDP de envio.\n");
        return 1;
    }

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port);
    if (inet_pton(AF_INET, destIp, &addr.sin_addr) != 1) {
        std::fprintf(stderr, "IP destino invalida: %s\n", destIp);
        closesocket(sock);
        return 1;
    }

    const uint32_t totalFrames = static_cast<uint32_t>(seconds * 400.0);
    std::vector<uint8_t> packet(sizeof(monitoreo::WirePacketHeader) + kSimOpusBytes * 2, 0);
    std::vector<uint8_t> currPayload(kSimOpusBytes, 0x5A);
    std::vector<uint8_t> prevPayload(kSimOpusBytes, 0xA5);

    if (!quiet) {
        std::printf("Enviando UDP MSC0 a %s:%u durante %.1f s (%u tramas x %d mezcla(s), 400 pkt/s, N-1 activo)...\n",
                    destIp, port, seconds, totalFrames, musicians);
    }

    const uint64_t startUs = steadyMicros();
    for (uint32_t seq = 0; seq < totalFrames; ++seq) {
        const uint64_t dueUs = startUs + static_cast<uint64_t>(seq) * kFrameUs;
        sleepUntilMicros(dueUs);

        const uint64_t sendNowUs = steadyMicros();
        for (int m = 0; m < musicians; ++m) {
            monitoreo::WirePacketHeader hdr{};
            hdr.magic = monitoreo::kPacketMagic;
            hdr.version = monitoreo::kPacketVersion;
            hdr.mixId = static_cast<uint8_t>(m);
            hdr.flags = seq > 0 ? monitoreo::kFlagHasPrevRedundancy : 0;
            hdr.frameSamplesCode = 120;
            hdr.sequence = seq;
            hdr.senderTimeUs = sendNowUs;
            hdr.currPayloadBytes = kSimOpusBytes;
            hdr.prevPayloadBytes = seq > 0 ? kSimOpusBytes : 0;

            std::memcpy(packet.data(), &hdr, sizeof(hdr));
            std::memcpy(packet.data() + sizeof(hdr), currPayload.data(), kSimOpusBytes);
            int pktLen = static_cast<int>(sizeof(hdr) + kSimOpusBytes);
            if (seq > 0) {
                std::memcpy(packet.data() + pktLen, prevPayload.data(), kSimOpusBytes);
                pktLen += kSimOpusBytes;
            }
            sendto(sock, reinterpret_cast<const char *>(packet.data()), pktLen, 0,
                   reinterpret_cast<sockaddr *>(&addr), sizeof(addr));
        }
    }

    closesocket(sock);
    if (!quiet) std::printf("Envio finalizado (%u tramas por mezcla).\n", totalFrames);
    return 0;
}

int runReceiver(uint16_t port, double seconds, monitoreo::JitterStats *outStats, bool quiet) {
    SOCKET sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (sock == INVALID_SOCKET) {
        std::fprintf(stderr, "No se pudo abrir socket UDP de recepcion.\n");
        return 1;
    }

    DWORD timeoutMs = 200;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char *>(&timeoutMs), sizeof(timeoutMs));
    int rcvBuf = 1024 * 1024;
    setsockopt(sock, SOL_SOCKET, SO_RCVBUF, reinterpret_cast<const char *>(&rcvBuf), sizeof(rcvBuf));

    sockaddr_in bindAddr{};
    bindAddr.sin_family = AF_INET;
    bindAddr.sin_port = htons(port);
    bindAddr.sin_addr.s_addr = INADDR_ANY;

    if (bind(sock, reinterpret_cast<sockaddr *>(&bindAddr), sizeof(bindAddr)) == SOCKET_ERROR) {
        std::fprintf(stderr, "No se pudo enlazar el puerto UDP %u.\n", port);
        closesocket(sock);
        return 1;
    }

    if (!quiet) {
        std::printf("Escuchando UDP MSC0 en puerto %u hasta %.1f s...\n", port, seconds);
    }

    monitoreo::JitterBuffer jb(2.5);
    std::vector<uint8_t> buf(2048, 0);
    const uint64_t endUs = steadyMicros() + static_cast<uint64_t>((seconds + 2.0) * 1e6);
    uint64_t lastPacketUs = 0;

    while (steadyMicros() < endUs) {
        sockaddr_in from{};
        int fromLen = sizeof(from);
        const int n = recvfrom(sock, reinterpret_cast<char *>(buf.data()), static_cast<int>(buf.size()), 0,
                               reinterpret_cast<sockaddr *>(&from), &fromLen);
        if (n <= 0) {
            if (lastPacketUs != 0 && (steadyMicros() - lastPacketUs) > 1500000ULL) {
                break; // Emisor terminó.
            }
            continue;
        }
        const uint64_t nowUs = steadyMicros();
        lastPacketUs = nowUs;

        monitoreo::WirePacketHeader hdr{};
        if (!monitoreo::parsePacketHeader(buf.data(), n, hdr)) continue;
        if (hdr.mixId != 0) continue; // Estadística sobre el flujo principal.
        const uint8_t *curr = buf.data() + sizeof(hdr);
        const uint8_t *prev = hdr.prevPayloadBytes > 0 ? (curr + hdr.currPayloadBytes) : nullptr;
        jb.pushPacket(hdr, curr, prev, nowUs);
    }

    closesocket(sock);
    const auto st = jb.finalizeStats();
    if (outStats) *outStats = st;

    const bool pass = (st.packetsReceived > 0 && st.finalLossPct < 0.1 && st.p999JitterMs <= 10.0);
    std::printf("\n--- Resultado Fase 0.2 (UDP 2.5 ms + N-1) ---\n");
    std::printf("Paquetes recibidos:      %llu\n", static_cast<unsigned long long>(st.packetsReceived));
    std::printf("Tramas unicas presentes: %llu\n", static_cast<unsigned long long>(st.uniqueFramesPresent));
    std::printf("Perdida bruta:           %.4f %% (%llu tramas)\n",
                st.grossLossPct, static_cast<unsigned long long>(st.grossLostFrames));
    std::printf("Recuperadas por N-1:     %llu\n", static_cast<unsigned long long>(st.recoveredByRedundancy));
    std::printf("Perdida final:           %.4f %% (%llu tramas)\n",
                st.finalLossPct, static_cast<unsigned long long>(st.finalLostFrames));
    std::printf("Variacion media:         %.3f ms\n", st.meanJitterMs);
    std::printf("Variacion p99.9:         %.3f ms (max %.3f ms)\n", st.p999JitterMs, st.maxJitterMs);
    std::printf("Colchon recomendado:     %d tramas (%.1f ms)\n",
                st.recommendedBufferFrames, st.recommendedBufferFrames * 2.5);
    std::printf("Veredicto Fase 0.2:      %s (meta: perdida < 0.1 %% y p99.9 <= 10.0 ms)\n",
                pass ? "APRUEBA" : "NO APRUEBA");
    return pass ? 0 : 2;
}

} // namespace

int main(int argc, char **argv) {
    WSADATA wsa{};
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) {
        std::fprintf(stderr, "WSAStartup fallo.\n");
        return 1;
    }
    timeBeginPeriod(1);

    bool modeSend = false;
    bool modeRecv = false;
    bool modeSelfTest = false;
    const char *destIp = "127.0.0.1";
    uint16_t port = monitoreo::kDefaultUdpPort;
    double seconds = 600.0;
    int musicians = 1;

    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--send") == 0 && i + 1 < argc) {
            modeSend = true;
            destIp = argv[++i];
        } else if (std::strcmp(argv[i], "--recv") == 0) {
            modeRecv = true;
        } else if (std::strcmp(argv[i], "--selftest") == 0) {
            modeSelfTest = true;
            seconds = 2.0;
        } else if (std::strcmp(argv[i], "--port") == 0 && i + 1 < argc) {
            port = static_cast<uint16_t>(std::atoi(argv[++i]));
        } else if (std::strcmp(argv[i], "--seconds") == 0 && i + 1 < argc) {
            seconds = std::atof(argv[++i]);
        } else if (std::strcmp(argv[i], "--musicians") == 0 && i + 1 < argc) {
            musicians = std::max(1, std::atoi(argv[++i]));
        }
    }

    int code = 0;
    if (modeSelfTest) {
        monitoreo::JitterStats st{};
        int recvCode = 1;
        std::thread recvThread([&]() { recvCode = runReceiver(port, seconds, &st, true); });
        std::this_thread::sleep_for(std::chrono::milliseconds(150));
        runSender("127.0.0.1", port, seconds, 1, true);
        recvThread.join();
        code = (recvCode == 0 && st.packetsReceived >= 700) ? 0 : 1;
    } else if (modeSend) {
        code = runSender(destIp, port, seconds, musicians, false);
    } else if (modeRecv) {
        code = runReceiver(port, seconds, nullptr, false);
    } else {
        std::printf("Uso:\n");
        std::printf("  phase0_wifi_probe.exe --recv [--port 9940] [--seconds 600]\n");
        std::printf("  phase0_wifi_probe.exe --send <IP> [--port 9940] [--seconds 600] [--musicians 1]\n");
        std::printf("  phase0_wifi_probe.exe --selftest\n");
    }

    timeEndPeriod(1);
    WSACleanup();
    return code;
}
