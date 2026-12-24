package com.monitoreosc.server

import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.model.AssistRequest
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.ChannelSettings
import com.monitoreosc.model.ChannelView
import com.monitoreosc.model.CONTROL_PORT
import com.monitoreosc.model.CopyRequest
import com.monitoreosc.model.DiscoveryReply
import com.monitoreosc.model.EditRequest
import com.monitoreosc.model.EditResponse
import com.monitoreosc.model.FxSettings
import com.monitoreosc.model.GroupLayout
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.HelloResponse
import com.monitoreosc.model.MAX_CABLE_PAIRS
import com.monitoreosc.model.MAX_CHANNELS
import com.monitoreosc.model.MAX_EDITS
import com.monitoreosc.model.MAX_GROUP_NAME
import com.monitoreosc.model.MAX_MUSICIANS
import com.monitoreosc.model.MetersResponse
import com.monitoreosc.model.MixEdit
import com.monitoreosc.model.MixSettings
import com.monitoreosc.model.MusicianState
import com.monitoreosc.model.PROTOCOL_VERSION
import com.monitoreosc.model.PersonView
import com.monitoreosc.model.apply
import com.monitoreosc.model.cleanText
import com.monitoreosc.model.compileSends
import com.monitoreosc.model.dbToGain
import com.monitoreosc.model.isStereoRight
import com.monitoreosc.model.replacedBy
import com.monitoreosc.model.withGroupsOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Error que se le muestra tal cual a quien hizo la petición. */
class HubException(val status: Int, val code: String, message: String) : Exception(message)

enum class RunState { Stopped, Starting, Running, Recovering }

/** Un teléfono, navegador o PC que entró como músico. */
data class SessionInfo(
    /** false = solo controla. */
    val audio: Boolean,
    /** Colchón que usa; null si no recibe audio o su versión no lo informa. */
    val latency: LatencyProfile? = null,
    /** Músico al que está ayudando. */
    val helping: String? = null,
)

data class HubState(
    val settings: ServerSettings = ServerSettings(),
    val show: Show = Show(),
    val run: RunState = RunState.Stopped,
    val message: String = "",
    val channelCount: Int = 16,
    val labels: List<String> = emptyList(),
    /** Qué músico ocupa cada una de las 16 mezclas. */
    val seats: List<String?> = List(MAX_MUSICIANS) { null },
    /** Músicos con un teléfono o navegador que ha hablado con el servidor. */
    val sessions: Map<String, SessionInfo> = emptyMap(),
    val boards: List<String> = emptyList(),
    val boardName: String = "",
    val httpPort: Int = 0,
) {
    val running get() = run == RunState.Running

    fun channelName(index: Int): String {
        val channel = show.channels[index]
        val label = labels.getOrNull(index).orEmpty().let { if (channel.stereo) it.removeSuffix(" L") else it }
        return channel.name.ifBlank { label.ifBlank { "Canal ${index + 1}" } }
    }

    /** Canales que se dibujan: sin el lado derecho de los pares. */
    fun visibleChannels(): List<Int> = (0 until channelCount).filter { !show.channels.isStereoRight(it) }

    fun seatOf(musicianId: String): Int = seats.indexOf(musicianId)
}

/**
 * Único dueño del estado del servidor. La interfaz del técnico y las peticiones de los músicos
 * entran por aquí; él guarda, avisa a quien corresponda y se lo pasa al motor de audio.
 */
class MonitorHub(
    private val engine: ServerEngine,
    private val store: ShowStore,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val saveDelayMs: Long = 800,
) : AutoCloseable {
    private class Session(val token: String, val musicianId: String, val audio: Boolean, val slot: Int, var lastContact: Long) {
        var poll = 0
        /** A quién ayuda; null si mueve su propia mezcla. */
        var helping: String? = null
        /** Última revisión con algo que esta sesión no hizo y debe recibir. */
        var news = 0L
        var latency: LatencyProfile? = null
        /** Dueño de la mezcla que ve, oye y mueve. */
        val viewing get() = helping ?: musicianId
    }

    private class PinFailures(var count: Int, val since: Long)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val random = SecureRandom()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { Thread(it, "msc-guardado").apply { isDaemon = true } }

    private val sessions = HashMap<String, Session>()
    /** Sesiones que cerró el técnico: su teléfono debe quedarse fuera en vez de volver a entrar solo. */
    private val dismissed = ArrayDeque<String>()
    private val pinFailures = HashMap<String, PinFailures>()
    private var rev = 1L
    private var layoutRev = 1L
    private val publicIds = HashMap<String, String>()
    private val links = LinkMonitor(nowMs)
    private var readySince = 0L
    private var saveTask: ScheduledFuture<*>? = null
    private var lastRestart = 0L
    private var closed = false

    private val _state: MutableStateFlow<HubState>
    val state: StateFlow<HubState>

    init {
        var settings = store.loadSettings()
        if (settings.serverId.isEmpty()) {
            settings = settings.copy(serverId = UUID.randomUUID().toString())
            store.saveSettings(settings)
        }
        val show = store.loadCurrent()
        _state = MutableStateFlow(
            HubState(
                settings, show, labels = settings.lastLabels, boards = store.listShows(),
                channelCount = settings.lastLabels.size.takeIf { it in 1..MAX_CHANNELS } ?: 16,
            ),
        )
        state = _state.asStateFlow()
        lock.withLock {
            show.musicians.filter { it.cablePair > 0 }.forEach { runCatching { seat(it.id) } }
            pushEverything()
        }
        scheduler.scheduleWithFixedDelay({ runCatching { tick() } }, 1, 1, TimeUnit.SECONDS)
    }

    // ------------------------------------------------------------------ arranque

    /** Abre la fuente y empieza a mezclar. Bloquea mientras el driver responde. */
    fun start(): Boolean {
        lock.withLock {
            if (_state.value.run == RunState.Starting) return false
            _state.value = _state.value.copy(run = RunState.Starting, message = "")
        }
        val code = openEngine()
        lock.withLock {
            if (code != 0) {
                _state.value = _state.value.copy(run = RunState.Stopped, message = startError(code, _state.value.settings))
                bumpLayout()
                return false
            }
            onEngineReady()
        }
        return true
    }

    fun stop() {
        engine.stop()
        lock.withLock {
            _state.value = _state.value.copy(run = RunState.Stopped, message = "")
            bumpLayout()
        }
    }

    private fun openEngine(): Int {
        val s = _state.value.settings
        if (s.source == SourceKind.Files && s.files.isEmpty()) return ERROR_NO_FILES
        val base = EngineConfig(
            s.source, s.deviceId, s.bufferFrames, s.exclusive, s.firstChannel, s.channels, s.files, s.udpPort,
            s.uncompressed, s.bitrate, s.complexity,
            if (s.cable == CableKind.SameAsio && s.source != SourceKind.Asio) CableKind.None else s.cable, s.cableDeviceId,
        )
        var code = ERROR_PORT
        // El puerto llega a los músicos al entrar, así que sirve cualquiera que esté libre.
        for (offset in 0..4) {
            code = engine.start(base.copy(port = s.udpPort + offset))
            if (code != ERROR_PORT) break
        }
        if (code == 0) engine.setLooping(s.looping)
        return code
    }

    private fun onEngineReady() {
        readySince = nowMs()
        val labels = engine.channelLabels()
        val count = engine.stats().channels.coerceIn(1, MAX_CHANNELS)
        val settings = _state.value.settings.copy(lastLabels = List(count) { labels.getOrNull(it).orEmpty() })
        _state.value = _state.value.copy(
            run = RunState.Running, message = "", settings = settings, labels = settings.lastLabels, channelCount = count,
        )
        if (settings.source == SourceKind.Files || settings.source == SourceKind.Demo) pairStereoFiles(settings.lastLabels)
        pushEverything()
        bumpLayout()
        scheduleSave()
    }

    /** Un archivo estéreo llega como dos canales "Piano L" y "Piano R": se unen si nadie los tocó. */
    private fun pairStereoFiles(labels: List<String>) {
        val channels = _state.value.show.channels.toMutableList()
        for (i in 0 until labels.size - 1) {
            val base = labels[i].removeSuffix(" L")
            if (base != labels[i] && labels[i + 1] == "$base R" && channels[i] == ChannelSettings() && channels[i + 1] == ChannelSettings()) {
                channels[i] = channels[i].copy(stereo = true)
            }
        }
        setShow(_state.value.show.copy(channels = channels))
    }

    /** Vigila la fuente: si el driver ASIO se cae (cable USB, cambio de frecuencia), se vuelve a abrir solo. */
    internal fun tick() {
        sampleLinks()
        val current = _state.value
        val watched = current.run == RunState.Recovering ||
            (current.run == RunState.Running && current.settings.source == SourceKind.Asio && !engine.stats().sourceConnected)
        if (!watched) return
        lock.withLock {
            if (nowMs() - lastRestart < 3000) return
            lastRestart = nowMs()
            _state.value = _state.value.copy(run = RunState.Recovering, message = "Se perdió la interfaz. Intentando recuperarla…")
            bumpLayout()
        }
        val code = openEngine()
        lock.withLock {
            // El técnico pudo pulsar Detener mientras el driver abría.
            if (_state.value.run != RunState.Recovering) {
                engine.stop()
            } else if (code == 0) {
                onEngineReady()
            }
        }
    }

    // ------------------------------------------------------------------ técnico

    fun updateSettings(change: (ServerSettings) -> ServerSettings) = lock.withLock {
        val old = _state.value.settings
        var next = change(old)
        next = next.copy(
            serverName = cleanText(next.serverName, 40),
            pin = next.pin.filter { it.isDigit() && it.code < 128 }.take(8),
            bitrate = next.bitrate.coerceIn(64_000, 320_000),
            complexity = next.complexity.coerceIn(0, 10),
        )
        if (next == old) return@withLock
        _state.value = _state.value.copy(settings = next)
        if (next.looping != old.looping) engine.setLooping(next.looping)
        if (next.serverName != old.serverName) bumpLayout()
        scheduleSave()
    }

    fun updateChannel(index: Int, change: (ChannelSettings) -> ChannelSettings) = lock.withLock {
        if (index !in 0 until MAX_CHANNELS) return@withLock
        val show = _state.value.show
        val old = show.channels[index]
        val next = change(old).sanitized()
        if (next == old) return@withLock
        val channels = show.channels.toMutableList().also { it[index] = next }
        setShow(show.copy(channels = channels))
        if (next.stereo != old.stereo) {
            // Cambia el papel de todos los que siguen en cadena.
            pushEverything()
        } else {
            pushChannel(index)
            if (next.stereo && index + 1 < MAX_CHANNELS) pushChannel(index + 1)
            if (next.group != old.group || next.hidden != old.hidden) pushAllMixes()
        }
        if (next.name != old.name || next.icon != old.icon || next.stereo != old.stereo || next.group != old.group ||
            next.locked != old.locked || next.hidden != old.hidden
        ) {
            bumpLayout()
        }
    }

    fun setGroupName(group: Int, name: String) = lock.withLock {
        val show = _state.value.show
        if (group !in show.groupNames.indices) return@withLock
        setShow(show.copy(groupNames = show.groupNames.toMutableList().also { it[group] = cleanText(name, MAX_GROUP_NAME) }))
        bumpLayout()
    }

    fun setFx(fx: FxSettings) = lock.withLock {
        val clean = fx.sanitized()
        setShow(_state.value.show.copy(fx = clean))
        engine.setFx(clean)
    }

    /** Crea un músico antes de que llegue: el primero que entre con ese nombre se queda con su mezcla. */
    fun addMusician(name: String): String = lock.withLock {
        val profile = MusicianProfile("$RESERVED${UUID.randomUUID()}", uniqueName(name, null), lastSeen = System.currentTimeMillis())
        setShow(_state.value.show.let { it.copy(musicians = trimmed(it.musicians) + profile) })
        bumpLayout()
        profile.id
    }

    fun renameMusician(id: String, name: String) = lock.withLock {
        changeProfile(id) { it.copy(name = uniqueName(name, id)) }
        bumpLayout()
    }

    fun removeMusician(id: String) = lock.withLock {
        sessions.values.filter { it.helping == id }.forEach { setHelping(it, null) }
        dismiss(id)
        setShow(_state.value.show.let { s -> s.copy(musicians = s.musicians.filter { it.id != id }) })
        if (isHelper(id)) updateSettings { it.copy(helpers = it.helpers - id) }
        links.forget(id)
        syncCable()
        bumpLayout()
    }

    /** Saca a un músico de la sesión pero conserva su mezcla. Puede volver si toca «Entrar» en su teléfono. */
    fun kick(id: String) = lock.withLock {
        dismiss(id)
        syncCable()
        bumpLayout()
    }

    /** Permite que su teléfono ajuste la mezcla de los demás. Es de la persona, no del tablero. */
    fun setHelper(id: String, on: Boolean) = lock.withLock {
        // Un perfil preparado lo toma el primero que entre con ese nombre: no puede llevar permisos.
        if (profile(id) == null || id.startsWith(RESERVED) || on == isHelper(id)) return@withLock
        updateSettings { it.copy(helpers = if (on) it.helpers + id else it.helpers - id) }
        if (!on) sessions.values.filter { it.musicianId == id }.forEach { setHelping(it, null) }
        bumpForeign(id)
    }

    /** Cambia el colchón del teléfono de un músico sin pedírselo. */
    fun setLatency(id: String, latency: LatencyProfile) = lock.withLock {
        val session = sessions.values.firstOrNull { it.musicianId == id && it.audio } ?: return@withLock
        session.latency = latency
        publishSessions()
        bumpForeign(id)
    }

    fun setCablePair(id: String, pair: Int) = lock.withLock {
        val wanted = pair.coerceIn(0, MAX_CABLE_PAIRS)
        val show = _state.value.show
        if (show.musicians.none { it.id == id }) return@withLock
        if (wanted > 0) seat(id)
        setShow(
            show.copy(
                musicians = show.musicians.map {
                    when {
                        it.id == id -> it.copy(cablePair = wanted)
                        wanted > 0 && it.cablePair == wanted -> it.copy(cablePair = 0)
                        else -> it
                    }
                },
            ),
        )
        syncCable()
        bumpLayout()
    }

    /** Modo espejo: el técnico mueve la mezcla de un músico, incluso los canales bloqueados. */
    fun editMix(id: String, edit: MixEdit) = lock.withLock {
        val profile = profile(id) ?: return@withLock
        storeMix(profile, profile.mix.apply(edit, shared = sharedGroups()))
        bumpForeign(id)
    }

    fun copyMix(fromId: String, toId: String) = lock.withLock {
        val from = profile(fromId) ?: return@withLock
        val to = profile(toId) ?: return@withLock
        storeMix(to, from.mix)
        bumpForeign(toId)
    }

    /** Copia solo cómo tiene ordenados los grupos; los volúmenes de `toId` no cambian. */
    fun copyGroups(fromId: String, toId: String) = lock.withLock {
        val from = profile(fromId) ?: return@withLock
        val to = profile(toId) ?: return@withLock
        storeMix(to, to.mix.withGroupsOf(from.mix.layout, emptySet(), sharedGroups()))
        bumpForeign(toId)
    }

    /** Cómo le ha ido a la conexión de un músico en los últimos minutos. */
    fun health(id: String): LinkHealth? = links.health(id)

    /** Guarda en un archivo cómo le fue a cada músico desde que se abrió el programa. */
    fun saveLinkReport(): Result<String> = runCatching {
        val s = _state.value
        val totals = links.totals()
        val people = s.show.musicians.mapNotNull { m -> totals[m.id]?.let { m.name to it } }.sortedBy { it.first.lowercase() }
        store.saveReport(LinkReport.text(s.settings.serverName, people, engine.stats())).toString()
    }

    // ------------------------------------------------------------------ tableros

    fun saveBoard(name: String) = lock.withLock {
        val saved = store.saveShow(name, _state.value.show)
        _state.value = _state.value.copy(boardName = saved, boards = store.listShows())
    }

    fun loadBoard(name: String): Boolean = useShow(store.loadShow(name), name)

    fun loadVersion(name: String, version: ShowVersion): Boolean = useShow(store.loadVersion(version), name)

    fun deleteBoard(name: String) = lock.withLock {
        store.deleteShow(name)
        _state.value = _state.value.copy(
            boards = store.listShows(), boardName = if (_state.value.boardName == name) "" else _state.value.boardName,
        )
    }

    fun newBoard() {
        useShow(Show().normalized(), "")
    }

    /** Pone otro tablero sin sacar a nadie: quien está conectado recibe la mezcla que tenía allí. */
    private fun useShow(next: Show?, name: String): Boolean = lock.withLock {
        if (next == null) return false
        val current = _state.value
        store.backup(current.show)
        val seated = current.seats.filterNotNull().mapNotNull { profile(it) }
        val taken = seated.map { it.id }.toMutableSet()
        val kept = seated.map { person ->
            val match = next.musicians.firstOrNull { it.id == person.id }
                ?: next.musicians.firstOrNull { it.name.equals(person.name, ignoreCase = true) && it.id !in taken }
            if (match != null) taken += match.id
            match?.copy(id = person.id, name = person.name, lastSeen = person.lastSeen) ?: person.copy(cablePair = 0)
        }
        setShow(next.copy(musicians = next.musicians.filter { it.id !in taken } + kept))
        _state.value = _state.value.copy(boardName = name)
        sessions.values.filter { s -> s.helping?.let { profile(it) } == null }.forEach { it.helping = null }
        publishSessions()
        _state.value.show.musicians.filter { it.cablePair > 0 }.forEach { runCatching { seat(it.id) } }
        pushEverything()
        bumpLayout()
        true
    }

    // ------------------------------------------------------------------ músicos (red)

    fun hello(request: HelloRequest, remote: String): HelloResponse = lock.withLock {
        val settings = _state.value.settings
        checkPin(request.pin, settings.pin, remote)
        if (request.version != PROTOCOL_VERSION) {
            throw HubException(426, "version", "La app y el servidor son de versiones distintas. Actualiza las dos.")
        }
        if (!CLIENT_ID.matches(request.clientId)) throw HubException(400, "cliente", "Identificador no válido.")
        val name = cleanText(request.name, 30).ifBlank { "Músico" }

        val show = _state.value.show
        val existing = show.musicians.firstOrNull { it.id == request.clientId }
        val reserved = if (existing != null) null else show.musicians.firstOrNull {
            it.id.startsWith(RESERVED) && it.name.equals(name, ignoreCase = true)
        }
        // Mismo nombre desde otro teléfono: empieza con una copia de su mezcla, sin tocar la original.
        val twin = if (existing != null || reserved != null) null else show.musicians.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val profile = when {
            existing != null -> existing.copy(name = if (existing.name.equals(name, true)) existing.name else uniqueName(name, existing.id))
            reserved != null -> reserved.copy(id = request.clientId)
            twin != null -> MusicianProfile(request.clientId, uniqueName(name, null), twin.mix, twin.banks)
            else -> MusicianProfile(request.clientId, name)
        }.copy(lastSeen = System.currentTimeMillis())

        val oldSeat = reserved?.let { _state.value.seatOf(it.id) } ?: -1
        val others = show.musicians.filter { it.id != profile.id && it.id != reserved?.id }
        setShow(show.copy(musicians = trimmed(others) + profile))
        if (oldSeat >= 0) setSeat(oldSeat, profile.id)
        val slot = try {
            seat(profile.id)
        } catch (e: HubException) {
            setShow(show)
            throw e
        }

        if (reserved != null) sessions.values.filter { it.helping == reserved.id }.forEach { it.helping = profile.id }
        dropSessions { it.musicianId == profile.id }
        val token = newToken()
        sessions[token] = Session(token, profile.id, request.audio, slot, nowMs()).also {
            it.latency = if (request.audio) LatencyProfile.of(request.latency) else null
        }
        engine.setToken(slot, if (request.audio) token.toULong(16).toLong() else 0L)
        syncCable()
        publishSessions()
        bumpLayout()
        HelloResponse(token, settings.serverName, engine.port().takeIf { it > 0 } ?: settings.udpPort, slot, profile.name)
    }

    /** Espera hasta `waitMs` a que haya algo que el músico no haya visto. */
    fun poll(token: String, seenRev: Long, waitMs: Long): MusicianState = lock.withLock {
        val session = session(token)
        val turn = ++session.poll
        changed.signalAll() // suelta la consulta anterior de este mismo músico
        var left = TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (latestFor(session) <= seenRev && left > 0 && turn == session.poll && !closed) {
            left = changed.awaitNanos(left)
            if (sessions[token] !== session) throw gone(token)
        }
        session.lastContact = nowMs()
        musicianState(session)
    }

    fun edit(token: String, request: EditRequest): EditResponse = lock.withLock {
        val session = session(token)
        if (request.edits.size > MAX_EDITS) throw HubException(400, "cambios", "Demasiados cambios a la vez.")
        val profile = owner(session, request.person)
        rev++
        if (request.edits.isNotEmpty()) {
            val locked = lockedFor(session, profile)
            val shared = sharedGroups()
            storeMix(profile, request.edits.fold(profile.mix) { mix, e -> mix.apply(e, locked, shared) })
            // Los demás que miran esta mezcla sí deben enterarse; quien la movió ya la tiene en pantalla.
            sessions.values.filter { it !== session && it.viewing == profile.id }.forEach { it.news = rev }
            if (sessions.values.any { it.news == rev }) changed.signalAll()
        }
        LatencyProfile.of(request.latency)?.takeIf { session.audio && it != session.latency }?.let {
            session.latency = it
            publishSessions()
        }
        respond(session, request.rev)
    }

    /** Desde aquí este teléfono ve, oye y mueve la mezcla de otro músico, hasta que vuelva a la suya. */
    fun assist(token: String, request: AssistRequest): EditResponse = lock.withLock {
        val session = session(token)
        val target = if (request.person.isEmpty()) null else owner(session, request.person).id
        setHelping(session, target?.takeIf { it != session.musicianId })
        EditResponse(rev)
    }

    /** Cualquiera puede partir de la mezcla de un compañero; la del compañero no se toca. */
    fun copy(token: String, request: CopyRequest): EditResponse = lock.withLock {
        val session = session(token)
        val to = owner(session, request.person)
        val from = profile(if (request.from.isEmpty()) session.musicianId else privateId(request.from).orEmpty()) ?: throw unknownPerson()
        val locked = lockedFor(session, to)
        when (request.what) {
            CopyRequest.MIX -> storeMix(to, to.mix.replacedBy(from.mix, locked, sharedGroups()))
            CopyRequest.GROUPS -> storeMix(to, to.mix.withGroupsOf(from.mix.layout, locked, sharedGroups()))
            else -> throw HubException(400, "accion", "Acción desconocida.")
        }
        bumpForeign(to.id)
        respond(session, 0)
    }

    fun bank(token: String, request: BankRequest): EditResponse = lock.withLock {
        val session = session(token)
        val profile = owner(session, request.person)
        val name = cleanText(request.name, 24)
        if (name.isBlank()) throw HubException(400, "nombre", "Escribe un nombre.")
        when (request.action) {
            BankRequest.SAVE -> {
                if (name !in profile.banks && profile.banks.size >= MAX_BANKS) {
                    throw HubException(409, "bancos", "Ya tienes $MAX_BANKS mezclas guardadas. Borra una primero.")
                }
                changeProfile(profile.id) { it.copy(banks = it.banks + (name to it.mix)) }
            }
            BankRequest.LOAD -> {
                val saved = profile.banks[name] ?: throw HubException(404, "banco", "Esa mezcla ya no existe.")
                storeMix(profile, profile.mix.replacedBy(saved, lockedFor(session, profile), sharedGroups()))
            }
            BankRequest.DELETE -> changeProfile(profile.id) { it.copy(banks = it.banks - name) }
            else -> throw HubException(400, "accion", "Acción desconocida.")
        }
        bumpForeign(profile.id)
        respond(session, 0)
    }

    fun meters(token: String): MetersResponse {
        val slot = lock.withLock {
            val session = session(token)
            _state.value.seatOf(session.viewing).takeIf { it >= 0 } ?: session.slot
        }
        val m = engine.meters()
        return MetersResponse(m.take(MAX_CHANNELS).map(::round3), round3(m[MAX_CHANNELS + slot]), engine.stats().sourceConnected)
    }

    fun leave(token: String): EditResponse = lock.withLock {
        val session = sessions[token]
        if (session != null) {
            dropSessions { it === session }
            engine.setToken(session.slot, 0)
            if ((profile(session.musicianId)?.cablePair ?: 0) == 0) setSeat(session.slot, null)
            publishSessions()
            bumpLayout()
        }
        EditResponse(rev)
    }

    fun discoveryReply(): DiscoveryReply {
        val s = _state.value
        return DiscoveryReply(id = s.settings.serverId, name = s.settings.serverName, port = s.httpPort.takeIf { it > 0 } ?: CONTROL_PORT, pin = s.settings.pin.isNotEmpty())
    }

    fun setHttpPort(port: Int) = lock.withLock { _state.value = _state.value.copy(httpPort = port) }

    /** true si el músico está recibiendo audio o su pantalla de control sigue abierta. */
    fun isOnline(id: String): Boolean = lock.withLock {
        val slot = _state.value.seatOf(id)
        slot >= 0 && isOnline(slot)
    }

    // ------------------------------------------------------------------ transporte y grabación

    fun startRecording(): Result<String> = runCatching {
        val s = _state.value
        val dir = store.newRecordingDirectory()
        check(engine.startRecording(dir.toString(), List(s.channelCount) { ShowStore.safeFileName(s.channelName(it)) })) {
            "No se pudo crear la grabación en $dir"
        }
        dir.toString()
    }

    override fun close() {
        lock.withLock {
            closed = true
            changed.signalAll()
            saveTask?.cancel(false)
        }
        scheduler.shutdown()
        engine.stop()
        saveNow()
    }

    fun saveNow() {
        val s = _state.value
        runCatching {
            store.saveCurrent(s.show)
            store.saveSettings(s.settings)
        }.onFailure { e -> _state.value = _state.value.copy(message = "No se pudo guardar: ${e.message}") }
    }

    // ------------------------------------------------------------------ interno (con el candado tomado)

    private fun profile(id: String) = _state.value.show.musicians.firstOrNull { it.id == id }

    private fun setShow(show: Show) {
        _state.value = _state.value.copy(show = show)
        scheduleSave()
    }

    private fun changeProfile(id: String, change: (MusicianProfile) -> MusicianProfile) = lock.withLock {
        setShow(_state.value.show.let { s -> s.copy(musicians = s.musicians.map { if (it.id == id) change(it) else it }) })
    }

    private fun storeMix(old: MusicianProfile, mix: MixSettings) {
        changeProfile(old.id) { it.copy(mix = mix) }
        // La oye su dueño y también quien lo esté ayudando.
        for (slot in _state.value.seats.indices) if (heardIn(slot)?.id == old.id) pushMix(slot, mix, old.mix)
    }

    /** Músico cuya mezcla suena en un lugar: la propia, o la de aquel a quien ayuda. */
    private fun heardIn(slot: Int): MusicianProfile? {
        val id = _state.value.seats[slot] ?: return null
        return profile(sessions.values.firstOrNull { it.slot == slot }?.helping ?: id)
    }

    private fun setHelping(session: Session, target: String?) {
        val before = session.helping
        if (before == target) return
        session.helping = target
        heardIn(session.slot)?.let { pushMix(session.slot, it.mix, null) }
        session.news = ++rev
        // Los dos ven en su pantalla si alguien los está ayudando.
        listOfNotNull(before, target).forEach(::bumpForeign)
        publishSessions()
        changed.signalAll()
    }

    /** Quita sesiones. Si alguna ayudaba a otro, su lugar vuelve a sonar con la mezcla de su dueño. */
    private fun dropSessions(which: (Session) -> Boolean) {
        val gone = sessions.values.filter(which)
        sessions.values.removeAll(gone.toSet())
        gone.forEach { s ->
            val helped = s.helping ?: return@forEach
            heardIn(s.slot)?.let { pushMix(s.slot, it.mix, null) }
            bumpForeign(helped)
        }
    }

    private fun isHelper(id: String) = id in _state.value.settings.helpers

    /** Dueño de la mezcla que una petición quiere tocar. Solo quien tiene permiso puede nombrar a otro. */
    private fun owner(session: Session, person: String): MusicianProfile {
        if (person.isEmpty()) return profile(session.musicianId) ?: throw expired()
        if (!isHelper(session.musicianId)) throw HubException(403, "permiso", "El técnico no te ha dado permiso para ajustar otras mezclas.")
        return privateId(person)?.let(::profile) ?: throw unknownPerson()
    }

    private fun unknownPerson() = HubException(404, "musico", "Ese músico ya no está en la lista.")

    /** Lo que `session` no puede mover en la mezcla de `owner`: en la ajena trabaja como técnico. */
    private fun lockedFor(session: Session, owner: MusicianProfile): Set<Int> {
        if (owner.id != session.musicianId) return emptySet()
        val channels = _state.value.show.channels
        return channels.indices.filter { channels[it].locked }.toSet()
    }

    private fun sharedGroups() = _state.value.show.let { s -> GroupLayout(s.channels.map { it.group }, s.groupNames) }

    /** El id de un músico es la llave de su mezcla. A los demás teléfonos solo se les da este resumen. */
    private fun publicId(id: String): String = publicIds.getOrPut(id) {
        MessageDigest.getInstance("SHA-256").digest("${_state.value.settings.serverId}:$id".toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }

    private fun privateId(public: String): String? = _state.value.show.musicians.firstOrNull { publicId(it.id) == public }?.id

    private fun sampleLinks() = lock.withLock {
        // Al arrancar, los teléfonos tardan un instante en volver a hablar: no es culpa de su red.
        if (_state.value.run != RunState.Running || nowMs() - readySince < 2000) return@withLock
        sessions.values.filter { it.audio }.forEach { s ->
            val link = engine.link(s.slot)
            if (link.connected || nowMs() - s.lastContact < CONTACT_TIMEOUT_MS) links.sample(s.musicianId, link)
        }
    }

    private fun session(token: String): Session = sessions[token]?.also { it.lastContact = nowMs() } ?: throw gone(token)

    private fun gone(token: String) =
        if (token in dismissed) HubException(403, "fuera", "El técnico te desconectó. Toca Entrar para volver.") else expired()

    private fun expired() = HubException(401, "sesion", "La sesión terminó. Vuelve a entrar.")

    private fun latestFor(session: Session) = maxOf(layoutRev, session.news)

    private fun respond(session: Session, seenRev: Long) =
        EditResponse(if (latestFor(session) <= seenRev) rev else seenRev, rev)

    private fun bumpLayout() {
        layoutRev = ++rev
        changed.signalAll()
    }

    /** Cambió algo de `id` que no hizo él: lo reciben su teléfono y quien esté mirando su mezcla. */
    private fun bumpForeign(id: String) {
        rev++
        sessions.values.filter { it.musicianId == id || it.viewing == id }.forEach { it.news = rev }
        changed.signalAll()
    }

    private fun musicianState(session: Session): MusicianState {
        val s = _state.value
        val self = profile(session.musicianId) ?: throw expired()
        val profile = profile(session.viewing) ?: throw expired()
        val helping = profile.id != self.id
        val channels = s.visibleChannels().filter { !s.show.channels[it].hidden }.map {
            val c = s.show.channels[it]
            ChannelView(it, s.channelName(it), c.icon, c.stereo && it + 1 < s.channelCount, c.group, c.locked)
        }
        return MusicianState(
            rev, s.settings.serverName, s.running, s.run != RunState.Recovering, channels, s.show.groupNames,
            profile.mix, profile.banks.keys.sortedBy { it.lowercase() }, self.cablePair,
            person = if (helping) publicId(profile.id) else "",
            personName = if (helping) profile.name else "",
            helper = isHelper(self.id),
            helpedBy = sessions.values.firstOrNull { it.helping == self.id }?.let { profile(it.musicianId)?.name }.orEmpty(),
            people = s.show.musicians.filter { it.id != self.id }.map { PersonView(publicId(it.id), it.name, isOnline(it.id)) }
                .sortedWith(compareBy({ !it.online }, { it.name.lowercase() })),
            latency = session.latency?.name.orEmpty(),
        )
    }

    private fun checkPin(given: String, expected: String, remote: String) {
        if (expected.isEmpty()) return
        val now = nowMs()
        pinFailures.values.removeAll { now - it.since > PIN_WINDOW_MS }
        val failures = pinFailures[remote]
        if (failures != null && failures.count >= MAX_PIN_FAILURES) {
            throw HubException(429, "espera", "Demasiados intentos. Espera un minuto.")
        }
        if (!MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())) {
            // Una petición sin PIN solo pregunta si hace falta; no cuenta como intento de adivinarlo.
            if (given.isNotEmpty()) pinFailures.getOrPut(remote) { PinFailures(0, now) }.count++
            throw HubException(403, "pin", if (given.isEmpty()) "Este servidor pide un PIN." else "El PIN no es correcto.")
        }
        pinFailures.remove(remote)
    }

    private fun newToken(): String {
        while (true) {
            val value = random.nextLong()
            if (value != 0L) return value.toULong().toString(16).padStart(16, '0')
        }
    }

    private fun uniqueName(name: String, ownId: String?): String {
        val base = cleanText(name, 30).ifBlank { "Músico" }
        val used = _state.value.show.musicians.filter { it.id != ownId }.map { it.name.lowercase() }.toSet()
        if (base.lowercase() !in used) return base
        return generateSequence(2) { it + 1 }.map { "${base.take(26)} $it" }.first { it.lowercase() !in used }
    }

    /** Evita que los perfiles crezcan sin fin; nunca borra a quien está dentro ni a quien tiene cable. */
    private fun trimmed(list: List<MusicianProfile>): List<MusicianProfile> {
        if (list.size < MAX_PROFILES) return list
        val helped = sessions.values.mapNotNull { it.helping }
        val oldest = list.filter { it.id !in _state.value.seats && it.cablePair == 0 && it.id !in helped }.minByOrNull { it.lastSeen } ?: return list
        return list - oldest
    }

    private fun isOnline(slot: Int): Boolean {
        val session = sessions.values.firstOrNull { it.slot == slot } ?: return false
        if (session.audio && engine.link(slot).connected) return true
        return nowMs() - session.lastContact < CONTACT_TIMEOUT_MS
    }

    private fun seat(id: String): Int {
        val seats = _state.value.seats
        val current = seats.indexOf(id)
        if (current >= 0) return current
        var slot = seats.indexOf(null)
        if (slot < 0) {
            slot = seats.indices.firstOrNull { (profile(seats[it]!!)?.cablePair ?: 0) == 0 && !isOnline(it) }
                ?: throw HubException(503, "lleno", "Ya hay $MAX_MUSICIANS músicos conectados.")
            unseat(slot)
        }
        setSeat(slot, id)
        profile(id)?.let { pushMix(slot, it.mix, null) }
        return slot
    }

    private fun dismiss(id: String) {
        dismissed += sessions.values.filter { it.musicianId == id }.map { it.token }
        while (dismissed.size > MAX_DISMISSED) dismissed.removeFirst()
        val slot = _state.value.seatOf(id)
        if (slot >= 0) unseat(slot)
    }

    private fun unseat(slot: Int) {
        dropSessions { it.slot == slot }
        engine.setToken(slot, 0)
        setSeat(slot, null)
        publishSessions()
        changed.signalAll()
    }

    private fun setSeat(slot: Int, id: String?) {
        _state.value = _state.value.copy(seats = _state.value.seats.toMutableList().also { it[slot] = id })
    }

    private fun publishSessions() {
        _state.value = _state.value.copy(sessions = sessions.values.associate { it.musicianId to SessionInfo(it.audio, it.latency, it.helping) })
    }

    private fun syncCable() {
        val s = _state.value
        for (pair in 1..MAX_CABLE_PAIRS) {
            val owner = s.show.musicians.firstOrNull { it.cablePair == pair }
            engine.setCablePair(pair - 1, owner?.let { s.seatOf(it.id) } ?: -1)
        }
    }

    private fun pushEverything() {
        engine.setFx(_state.value.show.fx)
        for (i in 0 until MAX_CHANNELS) pushChannel(i)
        pushAllMixes()
        syncCable()
    }

    private fun pushChannel(index: Int) {
        val channels = _state.value.show.channels
        val c = if (channels.isStereoRight(index)) channels[index - 1] else channels[index]
        engine.setChannel(index, dbToGain(c.trimDb), c.reverb, c.delay)
        engine.setSharedStrip(index, c.strip)
    }

    private fun pushAllMixes() {
        for (slot in _state.value.seats.indices) heardIn(slot)?.let { pushMix(slot, it.mix, null) }
    }

    private fun pushMix(slot: Int, mix: MixSettings, old: MixSettings?) {
        val s = _state.value
        val compiled = compileSends(s.show.channels, mix, if (s.run == RunState.Running) s.channelCount else MAX_CHANNELS)
        // Los efectos propios van antes que la bandera que los activa.
        val stripsChanged = old == null || mix.sends.indices.any { mix.sends[it].strip != old.sends[it].strip }
        if (stripsChanged) compiled.strips.forEach { (ch, strip) -> engine.setCustomStrip(slot, ch, strip) }
        engine.setSends(slot, compiled)
        if (old == null || old.master != mix.master) engine.setMaster(slot, mix.master)
    }

    private fun scheduleSave() {
        if (closed) return
        saveTask?.cancel(false)
        saveTask = scheduler.schedule({ saveNow() }, saveDelayMs, TimeUnit.MILLISECONDS)
    }

    private fun startError(code: Int, s: ServerSettings): String = when (code) {
        ERROR_NO_FILES -> "Elige primero los archivos de la canción."
        ERROR_PORT -> "Los puertos ${s.udpPort} a ${s.udpPort + 4} están ocupados. ¿Hay otra copia abierta?"
        -12 -> "No se pudo abrir la salida por cable. Revisa el equipo elegido en Salidas."
        else -> when (s.source) {
            SourceKind.Asio -> "La interfaz ASIO no abrió. Revisa que esté conectada y que otro programa no la use."
            SourceKind.Wasapi -> "Windows no pudo abrir esa entrada. Revisa que esté conectada y el permiso de micrófono."
            SourceKind.Files -> "No se pudo leer ninguno de los archivos."
            SourceKind.Demo -> "No se pudo iniciar el motor (código $code)."
        }
    }

    companion object {
        const val RESERVED = "reservado-"
        const val MAX_BANKS = 12
        const val MAX_PROFILES = 64
        const val MAX_PIN_FAILURES = 5
        private const val MAX_DISMISSED = 64
        const val PIN_WINDOW_MS = 60_000L
        const val CONTACT_TIMEOUT_MS = 15_000L
        const val ERROR_PORT = -11
        const val ERROR_NO_FILES = -100
        private val CLIENT_ID = Regex("(?!$RESERVED)[A-Za-z0-9-]{8,64}")

        private fun round3(v: Float) = (v * 1000).toInt() / 1000f
    }
}
