package com.monitoreosc

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Solicita WIFI_MODE_FULL_LOW_LATENCY (Android 10+) y MulticastLock mientras la pantalla
 * esta encendida y la app abierta, tal como documenta Android para redes WiFi de baja latencia.
 */
class WifiLowLatencyLock(context: Context) {
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun acquire(): () -> Unit {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifiManager.createWifiLock(mode, "MonitoreoSC:LowLatency").apply {
            setReferenceCounted(false)
            acquire()
        }
        multicastLock = wifiManager.createMulticastLock("MonitoreoSC:Discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
        return ::release
    }

    fun release() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        multicastLock = null
    }
}
