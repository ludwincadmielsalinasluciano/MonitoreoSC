package com.monitoreosc.engine

import java.net.Inet4Address
import java.net.NetworkInterface

actual object PlatformNetwork {
    @Volatile
    var lowLatencyWifiLockFactory: (() -> () -> Unit)? = null

    actual fun localIpv4Addresses(): List<String> {
        return runCatching {
            val out = mutableListOf<String>()
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        out.add(addr.hostAddress ?: continue)
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    actual fun acquireLowLatencyWifiLock(): () -> Unit {
        return lowLatencyWifiLockFactory?.invoke() ?: {}
    }
}
