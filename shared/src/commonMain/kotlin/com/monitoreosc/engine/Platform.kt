package com.monitoreosc.engine

/** Preferencias pequeñas de este equipo: nombre, último servidor, identificador. */
expect object LocalStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
}

data class DeviceCheck(val title: String, val ok: Boolean?, val hint: String)

/** Lista de preparación: lo que conviene revisar antes de tocar. `ok` nulo = no se puede comprobar solo. */
expect object DeviceChecks {
    fun run(): List<DeviceCheck>
}

/** Cambios del sistema mientras se está conectado: red WiFi, pantalla encendida y servicio en primer plano. */
expect object PlatformSession {
    /** En Android conviene pedir la salida exclusiva; en Windows silenciaría a los demás programas. */
    val preferExclusiveOutput: Boolean
    fun onConnect(serverName: String)
    fun onDisconnect()
}
