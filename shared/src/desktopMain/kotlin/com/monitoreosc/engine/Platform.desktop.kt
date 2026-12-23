package com.monitoreosc.engine

import java.util.prefs.Preferences

actual object LocalStore {
    private val prefs by lazy { Preferences.userRoot().node("monitoreosc") }
    actual fun get(key: String): String? = runCatching { prefs.get(key, null) }.getOrNull()
    actual fun put(key: String, value: String) {
        runCatching { prefs.put(key, value) }
    }
}

actual object DeviceChecks {
    actual fun run(): List<DeviceCheck> = listOf(
        DeviceCheck("Audífonos de cable", null, "Los audífonos Bluetooth añaden más de 100 ms de retraso."),
        DeviceCheck("Red por cable o WiFi de 5 GHz", null, "La banda de 2.4 GHz suele estar saturada."),
    )
}

actual object PlatformSession {
    actual val preferExclusiveOutput = false
    actual fun onConnect(serverName: String) = Unit
    actual fun onDisconnect() = Unit
}
