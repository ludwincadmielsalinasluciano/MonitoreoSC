package com.monitoreosc.engine

import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.PowerManager

/** Lo pone la app al arrancar; el código común no conoce el Context de Android. */
object AndroidPlatform {
    @Volatile var context: Context? = null
        private set
    @Volatile var onConnect: ((String) -> Unit)? = null
    @Volatile var onDisconnect: (() -> Unit)? = null

    fun init(context: Context) {
        this.context = context.applicationContext
    }
}

actual object LocalStore {
    private val prefs get() = AndroidPlatform.context?.getSharedPreferences("monitoreosc", Context.MODE_PRIVATE)
    actual fun get(key: String): String? = prefs?.getString(key, null)
    actual fun put(key: String, value: String) {
        prefs?.edit()?.putString(key, value)?.apply()
    }
}

actual object PlatformSession {
    actual val preferExclusiveOutput = true
    actual fun onConnect(serverName: String) {
        AndroidPlatform.onConnect?.invoke(serverName)
    }
    actual fun onDisconnect() {
        AndroidPlatform.onDisconnect?.invoke()
    }
}

actual object DeviceChecks {
    private val wired = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
    private val wireless = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* BLE_HEADSET, Android 12 */)

    actual fun run(): List<DeviceCheck> {
        val context = AndroidPlatform.context ?: return emptyList()
        return listOfNotNull(
            headphones(context), wifi(context), volume(context), powerSaving(context), notifications(context),
        )
    }

    private fun headphones(c: Context): DeviceCheck? = runCatching {
        val types = c.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        when {
            types.any { it in wired } -> DeviceCheck("Audífonos de cable conectados", true, "")
            types.any { it in wireless } -> DeviceCheck("Hay audífonos Bluetooth", false, "Añaden más de 100 ms de retraso. Usa unos de cable.")
            else -> DeviceCheck("Faltan los audífonos", false, "Conecta unos de cable antes de entrar.")
        }
    }.getOrNull()

    @Suppress("DEPRECATION") // La versión nueva pide permiso de ubicación para leer la frecuencia.
    private fun wifi(c: Context): DeviceCheck? = runCatching {
        val mhz = c.getSystemService(WifiManager::class.java).connectionInfo?.frequency ?: 0
        when {
            mhz <= 0 -> DeviceCheck("Sin WiFi", false, "Conéctate a la red del escenario.")
            mhz < 3000 -> DeviceCheck("WiFi de 2.4 GHz", false, "Cámbiate a la red de 5 GHz del mismo router: tiene muchos menos cortes.")
            else -> DeviceCheck("WiFi de 5 GHz", true, "")
        }
    }.getOrNull()

    private fun volume(c: Context): DeviceCheck? = runCatching {
        val audio = c.getSystemService(AudioManager::class.java)
        val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (level >= 0.5f) DeviceCheck("Volumen del teléfono", true, "")
        else DeviceCheck("El volumen del teléfono está bajo", null, "Empieza con el volumen general de la app bajo y sube el del teléfono poco a poco.")
    }.getOrNull()

    private fun powerSaving(c: Context): DeviceCheck? = runCatching {
        val saving = c.getSystemService(PowerManager::class.java).isPowerSaveMode
        if (saving) DeviceCheck("El ahorro de batería está encendido", false, "Apágalo: frena el WiFi y el sonido.") else DeviceCheck("Ahorro de batería apagado", true, "")
    }.getOrNull()

    private fun notifications(c: Context): DeviceCheck? = runCatching {
        val quiet = c.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        if (quiet) DeviceCheck("No molestar está encendido", true, "") else DeviceCheck("Pueden sonar llamadas y avisos", null, "Enciende No molestar antes de tocar.")
    }.getOrNull()
}
