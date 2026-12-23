package com.monitoreosc.server

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** El semáforo del técnico. */
enum class LinkLevel(val label: String) { Good("Estable"), Fair("Con tropiezos"), Bad("Inestable") }

/** Lo que pasó con un músico en un segundo. */
data class LinkSample(
    val atMs: Long,
    val connected: Boolean = true,
    val cuts: Int = 0,
    val lossPercent: Double = 0.0,
    val recovered: Int = 0,
    val jitterMs: Double = 0.0,
    val latencyMs: Double = 0.0,
    /** null = su equipo no lo informa. */
    val glitches: Int? = null,
)

/** Suma desde que se abrió el programa. Es lo que va al informe. */
data class LinkTotals(
    val listenedMs: Long = 0,
    val cuts: Long = 0,
    val framesPlayed: Long = 0,
    val framesLost: Long = 0,
    val maxJitterMs: Double = 0.0,
    val latencySum: Double = 0.0,
    val latencyCount: Long = 0,
    val glitches: Long? = null,
    val badMs: Long = 0,
    val lostSignalMs: Long = 0,
) {
    val lossPercent get() = if (framesPlayed + framesLost == 0L) 0.0 else 100.0 * framesLost / (framesPlayed + framesLost)
    val meanLatencyMs get() = if (latencyCount == 0L) null else latencySum / latencyCount
}

data class LinkHealth(
    /** false si ya no está escuchando: los niveles son los de antes de irse. */
    val live: Boolean,
    val network: LinkLevel,
    /** null = su equipo no informa sus tropiezos (Windows, o una app vieja). */
    val device: LinkLevel?,
    val samples: List<LinkSample>,
) {
    val worst get() = if (device != null && device > network) device else network
}

fun List<LinkSample>.networkLevel(): LinkLevel = when {
    any { !it.connected } || sumOf { it.cuts } >= LinkMonitor.BAD_COUNT -> LinkLevel.Bad
    any { it.cuts > 0 } || (isNotEmpty() && sumOf { it.jitterMs } / size > LinkMonitor.HIGH_JITTER_MS) -> LinkLevel.Fair
    else -> LinkLevel.Good
}

fun List<LinkSample>.deviceLevel(): LinkLevel? {
    val counts = mapNotNull { it.glitches }
    return when {
        counts.isEmpty() -> null
        counts.sum() >= LinkMonitor.BAD_COUNT -> LinkLevel.Bad
        counts.any { it > 0 } -> LinkLevel.Fair
        else -> LinkLevel.Good
    }
}

/**
 * Historial de la conexión de cada músico, un dato por segundo.
 *
 * Separa la red del equipo porque se arreglan distinto: a la red le sirve más colchón u otro
 * canal; a un teléfono que no da abasto, cerrar apps o cambiarlo.
 */
class LinkMonitor(private val nowMs: () -> Long) {
    private class Track {
        val samples = ArrayDeque<LinkSample>()
        var last: MusicianLink? = null
        var lastAt = 0L
        var totals = LinkTotals()
    }

    private val tracks = HashMap<String, Track>()

    @Synchronized
    fun sample(id: String, link: MusicianLink) {
        // Mientras no haya sonado ni una vez, no se le puede reprochar nada a su red.
        if (id !in tracks && !link.connected) return
        val track = tracks.getOrPut(id) { Track() }
        val now = nowMs()
        val elapsed = if (track.lastAt == 0L) 0 else (now - track.lastAt).coerceIn(0, MAX_STEP_MS)
        track.lastAt = now
        val previous = track.last
        // Los contadores vienen del teléfono desde que abrió la app. Si bajaron, la app se reinició.
        val known = previous != null && link.framesPlayed >= previous.framesPlayed && link.dropouts >= previous.dropouts
        fun delta(value: (MusicianLink) -> Long) = if (link.connected && known) (value(link) - value(previous!!)).coerceAtLeast(0) else 0L

        val played = delta { it.framesPlayed }
        val lost = delta { it.framesLost }
        val glitches = when {
            !link.connected || link.deviceGlitches < 0 -> null
            previous == null || previous.deviceGlitches < 0 -> 0
            else -> (link.deviceGlitches - previous.deviceGlitches).coerceAtLeast(0).toInt()
        }
        val sample = LinkSample(
            now, link.connected, delta { it.dropouts }.toInt(), if (played + lost == 0L) 0.0 else 100.0 * lost / (played + lost),
            delta { it.framesRecovered }.toInt(), if (link.connected) link.jitterMs else 0.0, if (link.connected) link.totalLatencyMs else 0.0, glitches,
        )
        if (link.connected) track.last = link
        track.samples += sample
        while (now - track.samples.first().atMs > HISTORY_MS) track.samples.removeFirst()

        val t = track.totals
        val bad = level(track.samples, now) == LinkLevel.Bad
        track.totals = t.copy(
            listenedMs = t.listenedMs + elapsed,
            cuts = t.cuts + sample.cuts,
            framesPlayed = t.framesPlayed + played,
            framesLost = t.framesLost + lost,
            maxJitterMs = maxOf(t.maxJitterMs, sample.jitterMs),
            latencySum = t.latencySum + sample.latencyMs,
            latencyCount = t.latencyCount + if (sample.connected) 1 else 0,
            glitches = if (glitches == null) t.glitches else (t.glitches ?: 0) + glitches,
            badMs = t.badMs + if (bad) elapsed else 0,
            lostSignalMs = t.lostSignalMs + if (!sample.connected) elapsed else 0,
        )
    }

    @Synchronized
    fun health(id: String): LinkHealth? {
        val track = tracks[id] ?: return null
        val at = track.lastAt
        val now = track.samples.within(at, RECENT_MS)
        val before = track.samples.within(at, SETTLE_MS)
        val device = now.deviceLevel()
        return LinkHealth(
            nowMs() - at < LIVE_MS, level(track.samples, at),
            // Un tropiezo se queda a la vista medio minuto, para que dé tiempo de verlo.
            if (device == LinkLevel.Good && before.any { (it.glitches ?: 0) > 0 }) LinkLevel.Fair else device,
            track.samples.toList(),
        )
    }

    @Synchronized
    fun totals(): Map<String, LinkTotals> = tracks.mapValues { it.value.totals }

    @Synchronized
    fun forget(id: String) { tracks.remove(id) }

    private fun level(samples: Collection<LinkSample>, at: Long): LinkLevel {
        val recent = samples.within(at, RECENT_MS).networkLevel()
        return if (recent == LinkLevel.Good && samples.within(at, SETTLE_MS).any { it.cuts > 0 || !it.connected }) LinkLevel.Fair else recent
    }

    private fun Collection<LinkSample>.within(at: Long, ms: Long) = filter { at - it.atMs < ms }

    companion object {
        const val HISTORY_MS = 5 * 60_000L
        /** Cortes, o tropiezos del equipo, en 10 segundos para pasar a rojo. */
        const val BAD_COUNT = 3
        const val HIGH_JITTER_MS = 10.0
        private const val RECENT_MS = 10_000L
        private const val SETTLE_MS = 30_000L
        private const val LIVE_MS = 3_500L
        private const val MAX_STEP_MS = 3_000L
    }
}

/** Texto para guardar después de un ensayo o mandárselo a quien esté ayudando. No sale solo de esta PC. */
object LinkReport {
    /** La meta del plan: 60 minutos con 3 cortes o menos. */
    const val GOAL_MS = 60 * 60_000L
    const val GOAL_CUTS = 3

    fun text(serverName: String, people: List<Pair<String, LinkTotals>>, server: ServerStats, now: LocalDateTime = LocalDateTime.now()): String = buildString {
        appendLine("Informe de conexión de MonitoreoSC")
        appendLine("${now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))} · $serverName")
        if (server.running) appendLine("PC: ${f(server.loadPercent, 1)} % de carga, ${server.lateBlocks} bloques tarde de ${server.blocks}, ${server.overflows} pérdidas en la entrada")
        if (people.isEmpty()) appendLine().appendLine("Todavía no ha escuchado nadie por la red.")
        for ((name, t) in people) {
            appendLine()
            appendLine(name)
            appendLine("  Escuchó ${minutes(t.listenedMs)} con ${t.cuts} ${if (t.cuts == 1L) "corte" else "cortes"} y ${f(t.lossPercent, 3)} % del sonido perdido.")
            if (t.lostSignalMs > 0) appendLine("  Estuvo sin señal ${t.lostSignalMs / 1000} s.")
            appendLine("  Red inestable ${t.badMs / 1000} s. Variación máxima: ${f(t.maxJitterMs, 1)} ms.")
            appendLine("  Retraso estimado medio: ${t.meanLatencyMs?.let { f(it, 1) + " ms" } ?: "sin datos"}.")
            appendLine("  Tropiezos de su equipo: ${t.glitches ?: "no los informa"}.")
            appendLine("  Meta de 60 minutos con $GOAL_CUTS cortes o menos: ${goal(t)}.")
        }
    }

    fun goal(t: LinkTotals): String = when {
        t.cuts > GOAL_CUTS -> "no cumplida"
        t.lostSignalMs > 0 -> "no cumplida, perdió la señal"
        t.listenedMs < GOAL_MS -> "va bien, faltan ${minutes(GOAL_MS - t.listenedMs)}"
        else -> "cumplida"
    }

    private fun minutes(ms: Long) = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min"
    private fun f(v: Double, decimals: Int) = String.format(Locale.US, "%.${decimals}f", v)
}
