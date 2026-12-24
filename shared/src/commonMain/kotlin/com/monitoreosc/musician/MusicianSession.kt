package com.monitoreosc.musician

import com.monitoreosc.engine.ClientStats
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.engine.LocalStore
import com.monitoreosc.engine.NativeClient
import com.monitoreosc.engine.PlatformSession
import com.monitoreosc.model.AssistRequest
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.CONTROL_PORT
import com.monitoreosc.model.CopyRequest
import com.monitoreosc.model.EditRequest
import com.monitoreosc.model.GroupLayout
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MAX_CHANNELS
import com.monitoreosc.model.MAX_EDITS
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
    /** Cada cambio recuerda de quién es la mezcla: uno que sale tarde no cae en la de otro músico. */
    private class Queued(val person: String, val edit: MixEdit)

    private val _ui = MutableStateFlow(MusicianUi())
    val ui: StateFlow<MusicianUi> = _ui.asStateFlow()

    private val _profile = MutableStateFlow(LatencyProfile.of(LocalStore.get("profile")) ?: LatencyProfile.Balanced)

    /** El técnico también lo puede cambiar desde la PC. */
    val profile: StateFlow<LatencyProfile> = _profile.asStateFlow()

    private var job: Job? = null
    @Volatile private var client: ControlClient? = null
    private val pendingLock = Any()
    private val pending = LinkedHashMap<String, Queued>()
    private var inFlight: List<Queued> = emptyList()
    /** El músico eligió otro colchón y el servidor todavía no lo sabe. */
    private var latencyPending = false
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
            latencyPending = false // va en el saludo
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
        synchronized(pendingLock) {
            useProfile(value)
            latencyPending = true
        }
        wake.trySend(Unit)
    }

    private fun useProfile(value: LatencyProfile) {
        _profile.value = value
        LocalStore.put("profile", value.name)
        NativeClient.setProfile(value)
    }

    fun edit(edit: MixEdit) {
        synchronized(pendingLock) {
            val state = _ui.value.state
            queue(Queued(state.person, edit))
            _ui.update { it.copy(mix = it.mix.apply(edit, lockedChannels(state), sharedGroups(state))) }
        }
        wake.trySend(Unit)
    }

    fun bank(action: String, name: String) {
        val person = _ui.value.state.person // el de la pantalla al tocar, no el que haya cuando salga la petición
        request { it.bank(BankRequest(action, name, person)) }
    }

    /** Pasa a ver, oír y mover la mezcla de otro músico; vacío = volver a la propia. */
    fun assist(person: String) = request { it.assist(AssistRequest(person)) }

    /** Trae a la mezcla que está en pantalla la de `from`, o solo su orden de grupos. */
    fun copyFrom(from: String, what: String, onDone: () -> Unit = {}) {
        val person = _ui.value.state.person
        request(onDone) { it.copy(CopyRequest(from, what, person)) }
    }

    private fun request(onDone: () -> Unit = {}, call: (ControlClient) -> Unit) {
        val c = client ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { call(c) }.onSuccess { onDone() }
                .onFailure { e -> _ui.update { it.copy(message = e.message ?: "No se pudo completar") } }
        }
    }

    private suspend fun run(server: ServerAddress, name: String, audio: Boolean) {
        var everConnected = false
        while (currentCoroutineContext().isActive) {
            val c = ControlClient(server.host, server.port)
            try {
                val hello = c.hello(HelloRequest(clientId, name, server.pin, audio, latency = if (audio) profile.value.name else ""))
                if (!currentCoroutineContext().isActive) {
                    c.leave()
                    return
                }
                client = c
                synchronized(pendingLock) {
                    rev = 0
                    ackRev = 0
                }
                // Si se entró otra vez por un corte, quien estaba ayudando sigue con la misma mezcla.
                val helped = _ui.value.state.person
                if (helped.isNotEmpty()) runCatching { c.assist(AssistRequest(helped)) }
                if (audio) {
                    PlatformSession.onConnect(hello.serverName)
                    val code = receiver.start(resolveIp(server.host), hello.udpPort, hello.token.toULong(16).toLong(), profile.value)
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
        var lost = false
        while (currentCoroutineContext().isActive) {
            val state = try {
                // Tras un corte se pide todo: con `rev` el servidor esperaría un cambio y el aviso no se quitaría.
                withContext(Dispatchers.IO) { c.state(if (lost) 0 else rev) }
            } catch (e: ControlException) {
                throw e
            } catch (_: IOException) {
                if (!currentCoroutineContext().isActive) return
                lost = true
                _ui.update { it.copy(status = LinkStatus.Reconnecting, message = LOST) }
                delay(700)
                continue
            }
            lost = false
            if (!currentCoroutineContext().isActive) return
            val locked = lockedChannels(state)
            val shared = sharedGroups(state)
            synchronized(pendingLock) {
                // Se armó antes de un cambio propio ya confirmado: el servidor manda otro enseguida.
                if (state.rev >= ackRev) {
                    rev = maxOf(rev, state.rev)
                    // Los cambios que el servidor aún no confirma se vuelven a poner encima.
                    val mix = (inFlight + pending.values).filter { it.person == state.person }
                        .fold(state.mix.normalized()) { m, q -> m.apply(q.edit, locked, shared) }
                    _ui.update { it.copy(status = LinkStatus.Connected, message = "", state = state, mix = mix) }
                    LatencyProfile.of(state.latency)?.takeIf { !latencyPending && it != profile.value }?.let(::useProfile)
                }
            }
        }
    }

    private suspend fun sendEdits(c: ControlClient) {
        wake.trySend(Unit) // por si quedaron cambios de antes de la reconexión
        for (signal in wake) {
            val (batch, seen, latency) = synchronized(pendingLock) {
                // Una petición lleva cambios de una sola mezcla.
                val person = pending.values.firstOrNull()?.person
                val taken = pending.entries.takeWhile { it.value.person == person }.take(MAX_EDITS).map { it.key to it.value }
                taken.forEach { pending.remove(it.first) }
                inFlight = taken.map { it.second }
                Triple(inFlight, rev, if (latencyPending) profile.value else null)
            }
            if (batch.isEmpty() && latency == null) continue
            try {
                val request = EditRequest(seen, batch.map { it.edit }, batch.firstOrNull()?.person.orEmpty(), latency?.name.orEmpty())
                val reply = withContext(Dispatchers.IO) { c.edit(request) }
                synchronized(pendingLock) {
                    inFlight = emptyList()
                    ackRev = maxOf(ackRev, reply.applied)
                    rev = maxOf(rev, reply.rev)
                    if (latency == profile.value) latencyPending = false
                    if (pending.isNotEmpty() || latencyPending) wake.trySend(Unit)
                }
            } catch (e: IOException) {
                // Rechazado de verdad (le quitaron el permiso, el músico ya no existe): insistir no sirve.
                val refused = e is ControlException && (e.status == 400 || e.status == 403 || e.status == 404)
                synchronized(pendingLock) {
                    val newer = pending.values.toList()
                    pending.clear()
                    ((if (refused) emptyList() else batch) + newer).forEach { queue(it) }
                    inFlight = emptyList()
                    if (refused) {
                        rev = 0 // pide el estado completo para deshacer en pantalla lo que no se aceptó
                        _ui.update { it.copy(message = e.message.orEmpty()) }
                    }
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
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    remoteMeters = null
                }
            delay(150)
        }
    }

    /** Con el candado tomado. El orden entre un reinicio y los demás cambios se respeta. */
    private fun queue(new: Queued) {
        // Al pasar a otra mezcla también empieza un tramo nuevo: cada petición lleva una sola.
        if (new.edit.isBarrier || pending.values.lastOrNull()?.person.let { it != null && it != new.person }) barrier++
        val key = "${new.edit.key}:$barrier"
        val old = pending.remove(key)
        pending[key] = if (old == null) new else Queued(new.person, old.edit.mergedWith(new.edit))
        if (new.edit.isBarrier) barrier++
    }

    companion object {
        private const val LOST = "Se perdió el control de la mezcla. Reintentando…"

        /** Quien ajusta la mezcla de otro lo hace como técnico: nada está fijo para él. */
        fun lockedChannels(state: MusicianState): Set<Int> =
            if (state.person.isNotEmpty()) emptySet() else state.channels.filter { it.locked }.map { it.index }.toSet()

        /** Los grupos del técnico, tal como llegan en la lista de canales. */
        fun sharedGroups(state: MusicianState): GroupLayout {
            val groupOf = state.channels.associate { it.index to it.group }
            return GroupLayout(List(MAX_CHANNELS) { groupOf[it] ?: 0 }, state.groupNames).normalized()
        }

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
