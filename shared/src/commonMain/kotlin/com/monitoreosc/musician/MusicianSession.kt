package com.monitoreosc.musician

import com.monitoreosc.engine.ClientStats
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.engine.LocalStore
import com.monitoreosc.engine.NativeClient
import com.monitoreosc.engine.PlatformSession
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.ChannelView
import com.monitoreosc.model.CONTROL_PORT
import com.monitoreosc.model.EditRequest
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MetersResponse
import com.monitoreosc.model.MixEdit
import com.monitoreosc.model.MixSettings
import com.monitoreosc.model.MusicianState
import com.monitoreosc.model.apply
import com.monitoreosc.net.ControlClient
import com.monitoreosc.net.ControlException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

data class ServerAddress(val host: String, val port: Int = CONTROL_PORT, val pin: String = "")

enum class LinkStatus { Idle, Connecting, Connected, Reconnecting, Rejected }

data class MusicianUi(
    val status: LinkStatus = LinkStatus.Idle,
    val message: String = "",
    val server: ServerAddress? = null,
    val state: MusicianState = MusicianState(0),
    /** Mezcla con los cambios propios ya aplicados, aunque el servidor todavía no conteste. */
    val mix: MixSettings = MixSettings(),
    val audio: Boolean = true,
) {
    val inMixer get() = status == LinkStatus.Connected || (status == LinkStatus.Reconnecting && state.channels.isNotEmpty())
}

/** Lo que la sesión necesita del receptor de audio. Las pruebas usan uno falso. */
interface AudioReceiver {
    fun start(ip: String, port: Int, token: Long, profile: LatencyProfile): Int
    fun stop()
}

object NativeAudioReceiver : AudioReceiver {
    @Volatile var deviceId: String = ""
    override fun start(ip: String, port: Int, token: Long, profile: LatencyProfile) =
        NativeClient.start(ip, port, token, deviceId, 0, PlatformSession.preferExclusiveOutput, profile)

    override fun stop() = NativeClient.stop()
}

/**
 * Sesión de un músico: entra, mantiene la mezcla sincronizada y vuelve a entrar sola si algo
 * falla. El audio va aparte por UDP, así que un tropiezo del control no lo interrumpe.
 */
class MusicianSession(
    private val scope: CoroutineScope,
    private val receiver: AudioReceiver = NativeAudioReceiver,
    private val clientId: String = storedClientId(),
) {
    private val _ui = MutableStateFlow(MusicianUi())
    val ui: StateFlow<MusicianUi> = _ui.asStateFlow()

    @Volatile var profile: LatencyProfile = LatencyProfile.entries.firstOrNull { it.name == LocalStore.get("profile") } ?: LatencyProfile.Balanced
        private set

    private var job: Job? = null
    @Volatile private var client: ControlClient? = null
    private val pendingLock = Any()
    private val pending = LinkedHashMap<String, MixEdit>()
    private var inFlight: List<MixEdit> = emptyList()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var rev = 0L
    private var ackRev = 0L
    private var barrier = 0

    /** Niveles leídos por la red cuando no se recibe audio (modo cable). */
    @Volatile var remoteMeters: MetersResponse? = null
        private set

    fun connect(server: ServerAddress, name: String, audio: Boolean = true) {
        disconnect()
        synchronized(pendingLock) {
            pending.clear()
            inFlight = emptyList()
        }
        rev = 0
        _ui.value = MusicianUi(LinkStatus.Connecting, "Conectando con ${server.host}…", server, audio = audio)
        job = scope.launch(Dispatchers.IO) { run(server, name, audio) }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        val old = client
        client = null
        receiver.stop()
        PlatformSession.onDisconnect()
        // El servidor suelta la espera larga al recibirlo, así el hilo bloqueado también termina.
        if (old != null && old.token.isNotEmpty()) scope.launch(Dispatchers.IO) { old.leave() }
        _ui.value = MusicianUi()
    }

    fun changeProfile(value: LatencyProfile) {
        profile = value
        LocalStore.put("profile", value.name)
        NativeClient.setProfile(value)
    }

    fun edit(edit: MixEdit) {
        val locked = lockedChannels(_ui.value.state.channels)
        synchronized(pendingLock) {
            queue(edit)
            _ui.update { it.copy(mix = it.mix.apply(edit, locked)) }
        }
        wake.trySend(Unit)
    }

    fun bank(action: String, name: String) {
        val c = client ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { c.bank(BankRequest(action, name)) }
                .onFailure { e -> _ui.update { it.copy(message = e.message ?: "No se pudo completar") } }
        }
    }

    private suspend fun run(server: ServerAddress, name: String, audio: Boolean) {
        var everConnected = false
        while (currentCoroutineContext().isActive) {
            val c = ControlClient(server.host, server.port)
            try {
                val hello = c.hello(HelloRequest(clientId, name, server.pin, audio))
                if (!currentCoroutineContext().isActive) {
                    c.leave()
                    return
                }
                client = c
                synchronized(pendingLock) {
                    rev = 0
                    ackRev = 0
                }
                if (audio) {
                    PlatformSession.onConnect(hello.serverName)
                    val code = receiver.start(resolveIp(server.host), hello.udpPort, hello.token.toULong(16).toLong(), profile)
                    if (code != 0) {
                        c.leave()
                        reject("No se pudo abrir la salida de audio (código $code).")
                        return
                    }
                }
                everConnected = true
                coroutineScope {
                    val sender = launch { sendEdits(c) }
                    val meters = if (audio) null else launch { pollMeters(c) }
                    try {
                        follow(c)
                    } finally {
                        sender.cancel()
                        meters?.cancel()
                    }
                }
            } catch (e: ControlException) {
                if (!currentCoroutineContext().isActive) return
                if (e.status != 401) {
                    reject(e.message ?: "El servidor rechazó la conexión")
                    return
                }
                // El servidor se reinició o liberó la mezcla: se entra otra vez de inmediato.
                _ui.update { it.copy(status = LinkStatus.Reconnecting, message = "Volviendo a entrar…") }
                delay(200)
            } catch (_: IOException) {
                if (!currentCoroutineContext().isActive) return
                _ui.update {
                    it.copy(
                        status = if (everConnected) LinkStatus.Reconnecting else LinkStatus.Connecting,
                        message = if (everConnected) LOST
                        else "No se encuentra ${server.host}. Revisa que estés en la misma red. Reintentando…",
                    )
                }
                delay(1000)
            } catch (_: IllegalArgumentException) {
                if (!currentCoroutineContext().isActive) return
                reject("Ese equipo no respondió como un servidor MonitoreoSC.")
                return
            }
        }
    }

    private fun reject(message: String) {
        receiver.stop()
        PlatformSession.onDisconnect()
        client = null
        _ui.update { it.copy(status = LinkStatus.Rejected, message = message) }
    }

    /** Recibe los cambios del servidor. Un corte de red se reintenta con el mismo token, sin tocar el audio. */
    private suspend fun follow(c: ControlClient) {
        while (currentCoroutineContext().isActive) {
            val state = try {
                withContext(Dispatchers.IO) { c.state(rev) }
            } catch (e: ControlException) {
                throw e
            } catch (_: IOException) {
                if (!currentCoroutineContext().isActive) return
                _ui.update { it.copy(status = LinkStatus.Reconnecting, message = LOST) }
                delay(700)
                continue
            }
            if (!currentCoroutineContext().isActive) return
            val locked = lockedChannels(state.channels)
            synchronized(pendingLock) {
                // Se armó antes de un cambio propio ya confirmado: el servidor manda otro enseguida.
                if (state.rev >= ackRev) {
                    rev = maxOf(rev, state.rev)
                    // Los cambios que el servidor aún no confirma se vuelven a poner encima.
                    val mix = (inFlight + pending.values).fold(state.mix.normalized()) { m, e -> m.apply(e, locked) }
                    _ui.update { it.copy(status = LinkStatus.Connected, message = "", state = state, mix = mix) }
                }
            }
        }
    }

    private suspend fun sendEdits(c: ControlClient) {
        wake.trySend(Unit) // por si quedaron cambios de antes de la reconexión
        for (signal in wake) {
            val (batch, seen) = synchronized(pendingLock) {
                inFlight = pending.values.toList()
                pending.clear()
                inFlight to rev
            }
            if (batch.isEmpty()) continue
            try {
                val reply = withContext(Dispatchers.IO) { c.edit(EditRequest(seen, batch)) }
                synchronized(pendingLock) {
                    inFlight = emptyList()
                    ackRev = maxOf(ackRev, reply.applied)
                    rev = maxOf(rev, reply.rev)
                }
            } catch (_: IOException) {
                synchronized(pendingLock) {
                    val newer = pending.values.toList()
                    pending.clear()
                    (batch + newer).forEach { queue(it) }
                    inFlight = emptyList()
                }
                delay(300) // follow() ve la misma falla y decide si hay que volver a entrar
                wake.trySend(Unit)
            }
            delay(33) // 30 cambios por segundo bastan para que un fader se sienta inmediato
        }
    }

    private suspend fun pollMeters(c: ControlClient) {
        while (currentCoroutineContext().isActive) {
            runCatching { withContext(Dispatchers.IO) { c.meters() } }
                .onSuccess { remoteMeters = it }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            delay(150)
        }
    }

    /** Con el candado tomado. El orden entre un reinicio y los demás cambios se respeta. */
    private fun queue(edit: MixEdit) {
        if (edit.op == MixEdit.RESET || edit.op == MixEdit.CLEAR_SOLO) {
            pending["${edit.op}:${barrier++}"] = edit
        } else {
            val key = "${edit.key}:$barrier"
            val old = pending.remove(key)
            pending[key] = old?.mergedWith(edit) ?: edit
        }
    }

    companion object {
        private const val LOST = "Se perdió el control de la mezcla. Reintentando…"

        fun lockedChannels(channels: List<ChannelView>): Set<Int> = channels.filter { it.locked }.map { it.index }.toSet()

        private fun resolveIp(host: String): String = java.net.InetAddress.getByName(host).hostAddress ?: host

        fun storedClientId(): String = LocalStore.get("clientId") ?: UUID.randomUUID().toString().also { LocalStore.put("clientId", it) }

        /** Acepta el contenido del QR, una dirección web o solo la IP (con puerto opcional). */
        fun parseAddress(text: String): ServerAddress? {
            val clean = text.trim()
            if (clean.isEmpty()) return null
            val pin = Regex("[#?&]pin=(\\d{4,8})").find(clean)?.groupValues?.get(1).orEmpty()
            if (clean.startsWith("monitoreosc://")) {
                val host = Regex("[?&]host=([^&#]+)").find(clean)?.groupValues?.get(1) ?: return null
                val port = Regex("[?&]port=(\\d+)").find(clean)?.groupValues?.get(1)?.toIntOrNull() ?: CONTROL_PORT
                return valid(host, port, pin)
            }
            val authority = clean.removePrefix("http://").removePrefix("https://").substringBefore('/').substringBefore('#').substringBefore('?')
            val port = if (':' in authority) authority.substringAfter(':').toIntOrNull() ?: return null else CONTROL_PORT
            return valid(authority.substringBefore(':'), port, pin)
        }

        private fun valid(host: String, port: Int, pin: String): ServerAddress? =
            if (port in 1..65535 && Regex("[A-Za-z0-9.-]{1,253}").matches(host)) ServerAddress(host, port, pin) else null
    }
}

/** Convierte lecturas del motor en textos que un músico entiende. */
fun ClientStats.summary(): String = when {
    !audioOpen -> "Sin salida de audio"
    !receiving -> "Sin señal del servidor"
    !playing -> "Preparando el sonido…"
    else -> "Sonando"
}
