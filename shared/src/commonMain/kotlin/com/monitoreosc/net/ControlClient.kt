package com.monitoreosc.net

import com.monitoreosc.model.AssistRequest
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.CopyRequest
import com.monitoreosc.model.EditRequest
import com.monitoreosc.model.EditResponse
import com.monitoreosc.model.ErrorResponse
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.HelloResponse
import com.monitoreosc.model.MetersResponse
import com.monitoreosc.model.MusicianState
import com.monitoreosc.model.ProtocolJson
import com.monitoreosc.model.TOKEN_HEADER
import kotlinx.serialization.KSerializer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** El servidor contestó con un error entendible (PIN incorrecto, lleno, sesión vencida…). */
class ControlException(val status: Int, val code: String, message: String) : IOException(message)

/** Cliente HTTP del canal de control. Bloquea: úsalo en un hilo de E/S. */
class ControlClient(host: String, port: Int) {
    private val base = "http://$host:$port/api"
    @Volatile var token: String = ""

    fun hello(request: HelloRequest): HelloResponse {
        token = ""
        val reply = call("POST", "/hello", HelloRequest.serializer(), request, HelloResponse.serializer(), 4000)
        token = reply.token
        return reply
    }

    /** Espera hasta que algo cambie después de `rev`; el servidor contesta como máximo a los 10 s. */
    fun state(rev: Long): MusicianState =
        call("GET", "/state?rev=$rev", null as KSerializer<Unit>?, null, MusicianState.serializer(), 15000)

    fun edit(request: EditRequest): EditResponse =
        call("POST", "/mix", EditRequest.serializer(), request, EditResponse.serializer(), 4000)

    fun bank(request: BankRequest): EditResponse =
        call("POST", "/bank", BankRequest.serializer(), request, EditResponse.serializer(), 4000)

    fun assist(request: AssistRequest): EditResponse =
        call("POST", "/assist", AssistRequest.serializer(), request, EditResponse.serializer(), 4000)

    fun copy(request: CopyRequest): EditResponse =
        call("POST", "/copy", CopyRequest.serializer(), request, EditResponse.serializer(), 4000)

    fun meters(): MetersResponse =
        call("GET", "/meters", null as KSerializer<Unit>?, null, MetersResponse.serializer(), 2000)

    fun leave() {
        runCatching { call("POST", "/leave", null as KSerializer<Unit>?, null, EditResponse.serializer(), 1500) }
    }

    private fun <Q, R> call(
        method: String, path: String, requestType: KSerializer<Q>?, body: Q?, responseType: KSerializer<R>, readTimeoutMs: Int,
    ): R {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 3000
            c.readTimeout = readTimeoutMs
            c.useCaches = false
            if (token.isNotEmpty()) c.setRequestProperty(TOKEN_HEADER, token)
            if (method == "POST") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                val json = if (requestType != null && body != null) ProtocolJson.encodeToString(requestType, body) else "{}"
                c.outputStream.use { it.write(json.toByteArray()) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (status >= 400) {
                val e = runCatching { ProtocolJson.decodeFromString(ErrorResponse.serializer(), text) }
                    .getOrElse { ErrorResponse("http", "El servidor respondió con el error $status") }
                throw ControlException(status, e.error, e.message)
            }
            return ProtocolJson.decodeFromString(responseType, text)
        } finally {
            if (method == "GET" && c.readTimeout > 10000) c.disconnect()
        }
    }
}
