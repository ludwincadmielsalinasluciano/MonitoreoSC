package com.monitoreosc.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val CONTROL_PORT = 9942
const val DISCOVERY_PORT = 9941
const val PROTOCOL_VERSION = 1

/** Encabezado con el que cada petición demuestra quién es. Nunca va en la dirección web. */
const val TOKEN_HEADER = "X-MonitoreoSC-Token"

val ProtocolJson = Json {
    ignoreUnknownKeys = true
    // La página web lee este mismo JSON y no conoce los valores por defecto de Kotlin.
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
data class HelloRequest(
    val clientId: String,
    val name: String,
    val pin: String = "",
    /** false = solo controla (página web o modo cable); no recibe audio por la red. */
    val audio: Boolean = true,
    val version: Int = PROTOCOL_VERSION,
)

@Serializable
data class HelloResponse(
    val token: String,
    val serverName: String,
    val udpPort: Int,
    val slot: Int,
    val name: String,
)

@Serializable
data class ErrorResponse(val error: String, val message: String)

/** Lo que un músico necesita saber de un canal para dibujarlo. */
@Serializable
data class ChannelView(
    val index: Int,
    val name: String,
    val icon: String = "",
    val stereo: Boolean = false,
    val group: Int = 0,
    val locked: Boolean = false,
)

@Serializable
data class MusicianState(
    val rev: Long,
    val serverName: String = "",
    val running: Boolean = false,
    val sourceConnected: Boolean = true,
    val channels: List<ChannelView> = emptyList(),
    val groupNames: List<String> = emptyList(),
    val mix: MixSettings = MixSettings(),
    val banks: List<String> = emptyList(),
    /** Salida física asignada (1 = par 1-2), o 0 si escucha por WiFi. */
    val cablePair: Int = 0,
)

@Serializable
data class EditRequest(val rev: Long, val edits: List<MixEdit>)

/**
 * `applied` es la revisión que ya incluye estos cambios. `rev` es la que el músico puede dar por
 * vista: si el técnico cambió algo a la vez, no avanza y la siguiente consulta trae todo.
 */
@Serializable
data class EditResponse(val rev: Long, val applied: Long = rev)

@Serializable
data class BankRequest(val action: String, val name: String) {
    companion object {
        const val SAVE = "save"
        const val LOAD = "load"
        const val DELETE = "delete"
    }
}

@Serializable
data class MetersResponse(val inputs: List<Float>, val output: Float, val source: Boolean = true)

@Serializable
data class DiscoveryReply(
    val app: String = "MonitoreoSC",
    val id: String,
    val name: String,
    val port: Int,
    val pin: Boolean = false,
    val version: Int = PROTOCOL_VERSION,
)

const val DISCOVERY_QUERY = "MSC-BUSCAR-1"
