package com.monitoreosc.server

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
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.io.File
import java.net.BindException
import java.net.InetSocketAddress
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Canal de control en la red local: entrar, ver y mover la propia mezcla, y la página web.
 *
 * Solo contesta a quien lo llama por su dirección IP y solo acepta JSON con el token en un
 * encabezado, para que una página web ajena abierta en el mismo teléfono no pueda dar órdenes.
 */
class ControlServer(private val hub: MonitorHub, private val pollMs: Long = 10_000) {
    private var server: HttpServer? = null
    private var pool: ThreadPoolExecutor? = null

    val port: Int get() = server?.address?.port ?: 0

    /** Usa el primer puerto libre desde `preferred`. Devuelve 0 si ninguno se pudo abrir. */
    fun start(preferred: Int): Int {
        stop()
        for (candidate in if (preferred == 0) listOf(0) else (preferred..preferred + 9).toList()) {
            val http = try {
                HttpServer.create(InetSocketAddress(candidate), 32)
            } catch (_: BindException) {
                continue
            }
            // Cada músico tiene una consulta en espera; el resto son peticiones cortas.
            val threads = ThreadPoolExecutor(4, 96, 30, TimeUnit.SECONDS, SynchronousQueue()) { r ->
                Thread(r, "msc-control").apply { isDaemon = true }
            }
            http.executor = threads
            http.createContext("/", ::handle)
            http.start()
            server = http
            pool = threads
            hub.setHttpPort(http.address.port)
            return http.address.port
        }
        return 0
    }

    fun stop() {
        server?.stop(0)
        pool?.shutdownNow()
        server = null
        pool = null
    }

    private fun handle(x: HttpExchange) {
        try {
            if (!hostAllowed(x.requestHeaders.getFirst("Host"))) {
                return fail(x, 403, "host", "Entra usando la dirección IP del servidor.")
            }
            route(x)
        } catch (e: HubException) {
            fail(x, e.status, e.code, e.message.orEmpty())
        } catch (_: SerializationException) {
            fail(x, 400, "formato", "Petición no válida.")
        } catch (_: IllegalArgumentException) {
            fail(x, 400, "formato", "Petición no válida.")
        } catch (_: java.io.IOException) {
            // El músico se fue a mitad de la respuesta.
        } finally {
            x.close()
        }
    }

    private fun route(x: HttpExchange) {
        val path = x.requestURI.path
        when ("${x.requestMethod} $path") {
            "POST /api/hello" -> {
                val request = body(x, HelloRequest.serializer())
                reply(x, HelloResponse.serializer(), hub.hello(request, x.remoteAddress.address.hostAddress))
            }
            "GET /api/state" -> {
                val rev = x.requestURI.query?.split('&')?.firstOrNull { it.startsWith("rev=") }?.drop(4)?.toLongOrNull() ?: 0
                reply(x, MusicianState.serializer(), hub.poll(token(x), rev, pollMs))
            }
            "POST /api/mix" -> reply(x, EditResponse.serializer(), hub.edit(token(x), body(x, EditRequest.serializer())))
            "POST /api/bank" -> reply(x, EditResponse.serializer(), hub.bank(token(x), body(x, BankRequest.serializer())))
            "POST /api/assist" -> reply(x, EditResponse.serializer(), hub.assist(token(x), body(x, AssistRequest.serializer())))
            "POST /api/copy" -> reply(x, EditResponse.serializer(), hub.copy(token(x), body(x, CopyRequest.serializer())))
            "GET /api/meters" -> reply(x, MetersResponse.serializer(), hub.meters(token(x)))
            "POST /api/leave" -> {
                requireJson(x)
                reply(x, EditResponse.serializer(), hub.leave(token(x)))
            }
            "GET /" -> resource(x, "index.html", "text/html; charset=utf-8")
            "GET /app.apk" -> apk(x)
            // La página pregunta así si hay app para descargar.
            "HEAD /app.apk" -> x.sendResponseHeaders(if (androidApp() != null) 200 else 404, -1)
            "GET /favicon.ico" -> resource(x, "favicon.ico", "image/x-icon")
            "GET /icono.png" -> resource(x, "icono.png", "image/png")
            else -> fail(x, 404, "ruta", "No existe.")
        }
    }

    private fun token(x: HttpExchange) = x.requestHeaders.getFirst(TOKEN_HEADER).orEmpty()

    private fun requireJson(x: HttpExchange) {
        val type = x.requestHeaders.getFirst("Content-Type").orEmpty().substringBefore(';').trim()
        if (!type.equals("application/json", ignoreCase = true)) throw HubException(415, "tipo", "Se esperaba JSON.")
    }

    private fun <T> body(x: HttpExchange, type: KSerializer<T>): T {
        requireJson(x)
        val bytes = x.requestBody.readNBytes(MAX_BODY + 1)
        if (bytes.size > MAX_BODY) throw HubException(413, "largo", "Petición demasiado grande.")
        return ProtocolJson.decodeFromString(type, bytes.decodeToString())
    }

    private fun <T> reply(x: HttpExchange, type: KSerializer<T>, value: T) =
        send(x, 200, JSON_TYPE, ProtocolJson.encodeToString(type, value).toByteArray())

    private fun fail(x: HttpExchange, status: Int, code: String, message: String) {
        runCatching {
            // Con el cuerpo sin leer, la conexión no se puede reutilizar.
            x.responseHeaders["Connection"] = "close"
            send(x, status, JSON_TYPE, ProtocolJson.encodeToString(ErrorResponse.serializer(), ErrorResponse(code, message)).toByteArray())
        }
    }

    private fun send(x: HttpExchange, status: Int, type: String, bytes: ByteArray) {
        x.responseHeaders.apply {
            set("Content-Type", type)
            set("Cache-Control", "no-store")
            set("X-Content-Type-Options", "nosniff")
            set("X-Frame-Options", "DENY")
            set("Referrer-Policy", "no-referrer")
            set("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; frame-ancestors 'none'")
        }
        x.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) x.responseBody.use { it.write(bytes) }
    }

    private fun resource(x: HttpExchange, name: String, type: String) {
        val bytes = ControlServer::class.java.getResourceAsStream("/web/$name")?.use { it.readBytes() }
            ?: return fail(x, 404, "ruta", "No existe.")
        send(x, 200, type, bytes)
    }

    private fun apk(x: HttpExchange) {
        val file = androidApp() ?: return fail(x, 404, "apk", "Este servidor no incluye la app de Android.")
        x.responseHeaders["Content-Type"] = "application/vnd.android.package-archive"
        x.responseHeaders["Content-Disposition"] = "attachment; filename=\"MonitoreoSC.apk\""
        x.sendResponseHeaders(200, file.length())
        file.inputStream().use { input -> x.responseBody.use { input.copyTo(it) } }
    }

    companion object {
        private const val MAX_BODY = 64 * 1024
        private const val JSON_TYPE = "application/json; charset=utf-8"

        init {
            // Se leen una sola vez, al crear el primer servidor del proceso.
            System.setProperty("sun.net.httpserver.nodelay", "true")
            System.setProperty("sun.net.httpserver.maxReqTime", "10")
            System.setProperty("sun.net.httpserver.maxReqHeaders", "50")
        }

        /** La app de Android que viaja junto al instalador, para bajarla sin internet. */
        fun androidApp(): File? = listOfNotNull(
            System.getProperty("compose.application.resources.dir")?.let { File(it, "MonitoreoSC.apk") },
            File(ShowStore.defaultRoot().toFile(), "MonitoreoSC.apk"),
        ).firstOrNull { it.isFile }

        /** Un nombre de dominio aquí significa que una página ajena apuntó su dominio a esta PC. */
        internal fun hostAllowed(host: String?): Boolean {
            val name = host?.substringBeforeLast(':', host)?.lowercase() ?: return false
            return name == "localhost" || Regex("\\d{1,3}(\\.\\d{1,3}){3}").matches(name)
        }
    }
}
