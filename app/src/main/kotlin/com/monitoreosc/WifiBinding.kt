package com.monitoreosc

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Un router de escenario casi nunca tiene internet, y entonces Android manda el tráfico por los
 * datos móviles. Esto obliga a la app a hablar siempre por el WiFi.
 */
class WifiBinding(context: Context) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var active = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            manager.bindProcessToNetwork(network)
        }

        override fun onLost(network: Network) {
            if (manager.boundNetworkForProcess == network) manager.bindProcessToNetwork(null)
        }
    }

    fun start() {
        if (active) return
        val wifi = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        active = runCatching { manager.requestNetwork(wifi, callback) }.isSuccess
    }

    fun stop() {
        if (!active) return
        active = false
        runCatching { manager.unregisterNetworkCallback(callback) }
        manager.bindProcessToNetwork(null)
    }
}
