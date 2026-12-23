package com.monitoreosc.net

import com.monitoreosc.model.DISCOVERY_PORT
import com.monitoreosc.model.DISCOVERY_QUERY
import com.monitoreosc.model.DiscoveryReply
import com.monitoreosc.model.ProtocolJson
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

data class FoundServer(val host: String, val reply: DiscoveryReply)

/** Responde "aquí estoy" a los músicos que preguntan por la red local. */
class DiscoveryResponder(private val port: Int = DISCOVERY_PORT, private val reply: () -> DiscoveryReply) {
    @Volatile private var socket: DatagramSocket? = null

    /** false si el puerto está ocupado; los músicos aún pueden entrar con QR o dirección. */
    fun start(): Boolean {
        stop()
        val s = runCatching {
            DatagramSocket(null).also {
                it.reuseAddress = true
                it.bind(InetSocketAddress(port))
            }
        }.getOrNull() ?: return false
        socket = s
        thread(name = "msc-descubrimiento", isDaemon = true) {
            val buf = ByteArray(256)
            while (!s.isClosed) {
                runCatching {
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    if (String(p.data, 0, p.length, Charsets.UTF_8) == DISCOVERY_QUERY) {
                        val bytes = ProtocolJson.encodeToString(DiscoveryReply.serializer(), reply()).toByteArray()
                        s.send(DatagramPacket(bytes, bytes.size, p.socketAddress))
                    }
                }.onFailure { if (!s.isClosed) Thread.sleep(50) }
            }
        }
        return true
    }

    fun stop() {
        socket?.close()
        socket = null
    }
}

object DiscoveryClient {
    /** Pregunta durante `timeoutMs` y devuelve los servidores que respondan. */
    fun scan(timeoutMs: Int = 900, port: Int = DISCOVERY_PORT, extraHosts: List<String> = emptyList()): List<FoundServer> {
        val found = linkedMapOf<String, FoundServer>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            val query = DISCOVERY_QUERY.toByteArray()
            val targets = broadcastAddresses() + extraHosts.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
            val end = System.nanoTime() + timeoutMs * 1_000_000L
            var nextSend = 0L
            val buf = ByteArray(2048)
            while (System.nanoTime() < end) {
                if (System.nanoTime() >= nextSend) {
                    // Se repite porque el WiFi pierde difusiones con facilidad.
                    targets.forEach { runCatching { socket.send(DatagramPacket(query, query.size, it, port)) } }
                    nextSend = System.nanoTime() + 300_000_000L
                }
                socket.soTimeout = 100
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val reply = ProtocolJson.decodeFromString(DiscoveryReply.serializer(), String(p.data, 0, p.length, Charsets.UTF_8))
                    val host = p.address.hostAddress ?: continue
                    if (reply.app == "MonitoreoSC") found.putIfAbsent(reply.id, FoundServer(host, reply))
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    // Otro programa puede contestar basura en este puerto.
                }
            }
        }
        return found.values.toList()
    }

    private fun broadcastAddresses(): List<InetAddress> = buildList {
        runCatching { add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                iface.interfaceAddresses.mapNotNullTo(this) { it.broadcast }
            }
        }
    }.distinct()
}
