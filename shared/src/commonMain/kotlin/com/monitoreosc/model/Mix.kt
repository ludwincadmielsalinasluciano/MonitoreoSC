package com.monitoreosc.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

const val MAX_CHANNELS = 32
const val MAX_MUSICIANS = 16
const val MAX_GROUPS = 8
const val MAX_CABLE_PAIRS = 8

/** Curva de fader de consola: 0.75 = 0 dB, 1.0 = +10 dB y 0 = silencio. */
object Fader {
    const val UNITY = 0.75f

    fun toDb(level: Float): Float {
        val f = level.coerceIn(0f, 1f)
        return when {
            f <= 0f -> Float.NEGATIVE_INFINITY
            f >= 0.5f -> 40f * f - 30f
            f >= 0.25f -> 80f * f - 50f
            f >= 0.0625f -> 160f * f - 70f
            else -> 480f * f - 90f
        }
    }

    fun toGain(level: Float): Float = if (level <= 0f) 0f else dbToGain(toDb(level))

    fun label(level: Float): String {
        val db = toDb(level)
        return when {
            db.isInfinite() -> "−∞"
            abs(db) < 0.05f -> "0 dB"
            else -> {
                val tenths = (abs(db) * 10).roundToInt()
                val text = if (tenths >= 100) "${(tenths / 10f).roundToInt()}" else "${tenths / 10}.${tenths % 10}"
                (if (db > 0) "+" else "−") + text + " dB"
            }
        }
    }
}

fun dbToGain(db: Float): Float = 10f.pow(db / 20f)

/** Puerta, compresor, pasa-altos y EQ de 4 bandas de un canal. */
@Serializable
data class StripSettings(
    val gateOn: Boolean = false,
    val gateThresholdDb: Float = -48f,
    val gateReleaseMs: Float = 80f,
    val compOn: Boolean = false,
    val compThresholdDb: Float = -18f,
    val compRatio: Float = 3f,
    val compAttackMs: Float = 8f,
    val compReleaseMs: Float = 120f,
    val compMakeupDb: Float = 0f,
    val hpfOn: Boolean = false,
    val hpfHz: Float = 80f,
    val lowGainDb: Float = 0f,
    val lowHz: Float = 120f,
    val lowMidGainDb: Float = 0f,
    val lowMidHz: Float = 400f,
    val lowMidQ: Float = 1f,
    val highMidGainDb: Float = 0f,
    val highMidHz: Float = 2500f,
    val highMidQ: Float = 1f,
    val highGainDb: Float = 0f,
    val highHz: Float = 8000f,
) {
    fun sanitized() = StripSettings(
        gateOn, gateThresholdDb.safe(-80f, 0f, -48f), gateReleaseMs.safe(10f, 1000f, 80f),
        compOn, compThresholdDb.safe(-60f, 0f, -18f), compRatio.safe(1f, 20f, 3f),
        compAttackMs.safe(0.5f, 200f, 8f), compReleaseMs.safe(20f, 2000f, 120f), compMakeupDb.safe(0f, 18f, 0f),
        hpfOn, hpfHz.safe(20f, 600f, 80f),
        lowGainDb.safe(-18f, 18f, 0f), lowHz.safe(40f, 500f, 120f),
        lowMidGainDb.safe(-18f, 18f, 0f), lowMidHz.safe(100f, 2000f, 400f), lowMidQ.safe(0.3f, 8f, 1f),
        highMidGainDb.safe(-18f, 18f, 0f), highMidHz.safe(500f, 10000f, 2500f), highMidQ.safe(0.3f, 8f, 1f),
        highGainDb.safe(-18f, 18f, 0f), highHz.safe(2000f, 16000f, 8000f),
    )

    /** El orden debe coincidir con parseStrip() en server_bridge.cpp. */
    fun toFloatArray() = floatArrayOf(
        gateOn.f, gateThresholdDb, gateReleaseMs,
        compOn.f, compThresholdDb, compRatio, compAttackMs, compReleaseMs, compMakeupDb,
        hpfOn.f, hpfHz, lowGainDb, lowHz,
        lowMidGainDb, lowMidHz, lowMidQ, highMidGainDb, highMidHz, highMidQ, highGainDb, highHz,
    )
}

private val Boolean.f get() = if (this) 1f else 0f

/** Los valores llegan por la red: un NaN o un número absurdo nunca debe alcanzar al motor. */
internal fun Float.safe(min: Float, max: Float, fallback: Float): Float =
    if (isNaN() || isInfinite()) fallback else coerceIn(min, max)

data class StripPreset(val name: String, val settings: StripSettings)

val STRIP_PRESETS = listOf(
    StripPreset("Sin efectos", StripSettings()),
    StripPreset(
        "Voz clara",
        StripSettings(
            hpfOn = true, hpfHz = 110f, compOn = true, compThresholdDb = -22f, compRatio = 3f, compMakeupDb = 4f,
            lowMidGainDb = -3f, lowMidHz = 350f, highMidGainDb = 2.5f, highMidHz = 3200f, highGainDb = 2f, highHz = 10000f,
        ),
    ),
    StripPreset(
        "Bombo con golpe",
        StripSettings(
            gateOn = true, gateThresholdDb = -38f, gateReleaseMs = 120f, compOn = true, compThresholdDb = -16f,
            compRatio = 4f, compAttackMs = 12f, compMakeupDb = 3f, lowGainDb = 4f, lowHz = 70f,
            lowMidGainDb = -6f, lowMidHz = 380f, highMidGainDb = 4f, highMidHz = 3800f,
        ),
    ),
    StripPreset(
        "Tarola viva",
        StripSettings(
            gateOn = true, gateThresholdDb = -36f, hpfOn = true, hpfHz = 90f, compOn = true, compThresholdDb = -18f,
            compRatio = 3.5f, compMakeupDb = 3f, lowMidGainDb = 2f, lowMidHz = 220f, highMidGainDb = 3f, highMidHz = 5000f,
        ),
    ),
    StripPreset("Platillos", StripSettings(hpfOn = true, hpfHz = 300f, highGainDb = 2f, highHz = 10000f)),
    StripPreset(
        "Bajo firme",
        StripSettings(
            compOn = true, compThresholdDb = -22f, compRatio = 4f, compAttackMs = 15f, compReleaseMs = 160f, compMakeupDb = 5f,
            lowGainDb = 2f, lowHz = 90f, lowMidGainDb = -2f, lowMidHz = 300f, highMidGainDb = 2.5f, highMidHz = 1200f,
        ),
    ),
    StripPreset(
        "Guitarra acústica",
        StripSettings(
            hpfOn = true, hpfHz = 100f, compOn = true, compThresholdDb = -20f, compRatio = 2.5f, compMakeupDb = 2f,
            lowMidGainDb = -2.5f, lowMidHz = 250f, highGainDb = 2.5f, highHz = 9000f,
        ),
    ),
    StripPreset(
        "Guitarra eléctrica",
        StripSettings(hpfOn = true, hpfHz = 90f, lowMidGainDb = -2f, lowMidHz = 400f, highMidGainDb = 2f, highMidHz = 2800f),
    ),
    StripPreset("Teclado", StripSettings(hpfOn = true, hpfHz = 50f, lowMidGainDb = -1.5f, lowMidHz = 350f, highGainDb = 1.5f)),
    StripPreset("Habla", StripSettings(gateOn = true, gateThresholdDb = -46f, hpfOn = true, hpfHz = 130f, compOn = true, compThresholdDb = -24f, compRatio = 4f, compMakeupDb = 5f)),
)

/** Lo que el técnico define de un canal y todos comparten. */
@Serializable
data class ChannelSettings(
    val name: String = "",
    val icon: String = "",
    /** Este canal y el siguiente son un solo par estéreo. */
    val stereo: Boolean = false,
    /** 0 = sin grupo, 1..8 = grupo. */
    val group: Int = 0,
    /** Los músicos lo ven, pero no lo pueden mover. */
    val locked: Boolean = false,
    val hidden: Boolean = false,
    val trimDb: Float = 0f,
    val reverb: Float = 0f,
    val delay: Float = 0f,
    val strip: StripSettings = StripSettings(),
) {
    fun sanitized() = copy(
        name = cleanText(name, 24), icon = icon.take(8), group = group.coerceIn(0, MAX_GROUPS),
        trimDb = trimDb.safe(-24f, 24f, 0f), reverb = reverb.safe(0f, 1f, 0f), delay = delay.safe(0f, 1f, 0f),
        strip = strip.sanitized(),
    )
}

@Serializable
data class SendSettings(
    val level: Float = 0.6f,
    val pan: Float = 0f,
    val mute: Boolean = false,
    val solo: Boolean = false,
    /** null = usa el sonido del técnico; si no, el músico tiene el suyo. */
    val strip: StripSettings? = null,
)

@Serializable
data class GroupSend(val level: Float = Fader.UNITY, val mute: Boolean = false)

@Serializable
data class MasterSettings(
    val level: Float = Fader.UNITY,
    val lowDb: Float = 0f,
    val midDb: Float = 0f,
    val highDb: Float = 0f,
    val comp: Boolean = false,
    val enhance: Boolean = false,
    /** Techo del limitador de oído. No se puede apagar. */
    val limiterDb: Float = -3f,
    val reverb: Float = 0.5f,
    val delay: Float = 0.5f,
) {
    fun sanitized() = MasterSettings(
        level.safe(0f, 1f, Fader.UNITY), lowDb.safe(-12f, 12f, 0f), midDb.safe(-12f, 12f, 0f), highDb.safe(-12f, 12f, 0f),
        comp, enhance, limiterDb.safe(-24f, -1f, -3f), reverb.safe(0f, 1f, 0.5f), delay.safe(0f, 1f, 0.5f),
    )

    fun toFloatArray() = floatArrayOf(
        Fader.toGain(level), lowDb, midDb, highDb, comp.f, enhance.f, limiterDb, reverb * 2f, delay * 2f,
    )
}

@Serializable
data class MixSettings(
    val sends: List<SendSettings> = List(MAX_CHANNELS) { SendSettings() },
    val groups: List<GroupSend> = List(MAX_GROUPS) { GroupSend() },
    val master: MasterSettings = MasterSettings(),
) {
    /** Un archivo viejo o editado a mano puede traer listas de otro tamaño. */
    fun normalized() = MixSettings(
        List(MAX_CHANNELS) { i ->
            val s = sends.getOrNull(i) ?: SendSettings()
            s.copy(level = s.level.safe(0f, 1f, 0.6f), pan = s.pan.safe(-1f, 1f, 0f), strip = s.strip?.sanitized())
        },
        List(MAX_GROUPS) { i ->
            val g = groups.getOrNull(i) ?: GroupSend()
            g.copy(level = g.level.safe(0f, 1f, Fader.UNITY))
        },
        master.sanitized(),
    )
}

@Serializable
data class FxSettings(
    val reverbSeconds: Float = 1.8f,
    val reverbDamping: Float = 0.4f,
    val reverbPreDelayMs: Float = 12f,
    val delayMs: Float = 350f,
    val delayFeedback: Float = 0.3f,
    val delayTone: Float = 0.4f,
) {
    fun sanitized() = FxSettings(
        reverbSeconds.safe(0.2f, 8f, 1.8f), reverbDamping.safe(0f, 0.95f, 0.4f), reverbPreDelayMs.safe(0f, 200f, 12f),
        delayMs.safe(20f, 1200f, 350f), delayFeedback.safe(0f, 0.85f, 0.3f), delayTone.safe(0f, 0.95f, 0.4f),
    )

    fun toFloatArray() = floatArrayOf(reverbSeconds, reverbDamping, reverbPreDelayMs, delayMs, delayFeedback, delayTone)
}

/** Texto visible sin controles ni saltos de línea y con largo acotado. */
fun cleanText(text: String, max: Int): String = text.filter { !it.isISOControl() }.trim().take(max)

/** Un cambio pequeño sobre una mezcla. Solo se envían los campos que cambian. */
@Serializable
data class MixEdit(
    val op: String,
    val index: Int = 0,
    val level: Float? = null,
    val pan: Float? = null,
    val mute: Boolean? = null,
    val solo: Boolean? = null,
    val strip: StripSettings? = null,
    val master: MasterSettings? = null,
) {
    companion object {
        const val SEND = "send"
        const val STRIP = "strip" // `strip` nulo = volver al sonido del técnico
        const val GROUP = "group"
        const val MASTER = "master"
        const val CLEAR_SOLO = "clearSolo"
        const val RESET = "reset"

        fun level(ch: Int, v: Float) = MixEdit(SEND, ch, level = v)
        fun pan(ch: Int, v: Float) = MixEdit(SEND, ch, pan = v)
        fun mute(ch: Int, v: Boolean) = MixEdit(SEND, ch, mute = v)
        fun solo(ch: Int, v: Boolean) = MixEdit(SEND, ch, solo = v)
        fun strip(ch: Int, v: StripSettings?) = MixEdit(STRIP, ch, strip = v)
        fun master(v: MasterSettings) = MixEdit(MASTER, master = v)
    }

    /** Dos cambios con la misma clave se pueden juntar en uno antes de enviarlos. */
    val key get() = "$op:$index"

    fun mergedWith(newer: MixEdit): MixEdit = if (op != SEND && op != GROUP) newer else copy(
        level = newer.level ?: level, pan = newer.pan ?: pan, mute = newer.mute ?: mute, solo = newer.solo ?: solo,
    )
}

/** Aplica un cambio. `lockedChannels` se ignora cuando quien edita es el técnico. */
fun MixSettings.apply(edit: MixEdit, lockedChannels: Set<Int> = emptySet()): MixSettings = when (edit.op) {
    MixEdit.SEND -> if (edit.index !in sends.indices || edit.index in lockedChannels) this else copy(
        sends = sends.replaced(edit.index) {
            it.copy(
                level = edit.level?.safe(0f, 1f, it.level) ?: it.level,
                pan = edit.pan?.safe(-1f, 1f, it.pan) ?: it.pan,
                mute = edit.mute ?: it.mute,
                solo = edit.solo ?: it.solo,
            )
        },
    )
    MixEdit.STRIP -> if (edit.index !in sends.indices || edit.index in lockedChannels) this else copy(
        sends = sends.replaced(edit.index) { it.copy(strip = edit.strip?.sanitized()) },
    )
    MixEdit.GROUP -> if (edit.index !in groups.indices) this else copy(
        groups = groups.replaced(edit.index) {
            it.copy(level = edit.level?.safe(0f, 1f, it.level) ?: it.level, mute = edit.mute ?: it.mute)
        },
    )
    MixEdit.MASTER -> edit.master?.let { copy(master = it.sanitized()) } ?: this
    MixEdit.CLEAR_SOLO -> copy(sends = sends.map { if (it.solo) it.copy(solo = false) else it })
    MixEdit.RESET -> {
        val fresh = MixSettings()
        fresh.copy(sends = fresh.sends.mapIndexed { i, s -> if (i in lockedChannels) sends[i] else s })
    }
    else -> this
}

private inline fun <T> List<T>.replaced(index: Int, change: (T) -> T): List<T> =
    mapIndexed { i, v -> if (i == index) change(v) else v }

/** Mezcla de un músico traducida a lo que entiende el motor: ganancia, paneo y banderas por canal. */
class CompiledSends(val gains: FloatArray, val pans: FloatArray, val flags: IntArray, val strips: Map<Int, StripSettings>) {
    companion object {
        const val MUTE = 1
        const val SOLO = 2
        const val CUSTOM = 4
    }
}

/** true si `index` es el lado derecho de un par: no tiene controles propios. */
fun List<ChannelSettings>.isStereoRight(index: Int): Boolean {
    // Con pares encadenados (1+2, 3+4) solo cuenta como derecho el que sigue a un izquierdo real.
    var i = 0
    while (i < index) i += if (this[i].stereo && i + 1 < size) 2 else 1
    return i != index
}

fun compileSends(channels: List<ChannelSettings>, mix: MixSettings, activeChannels: Int): CompiledSends {
    val gains = FloatArray(MAX_CHANNELS)
    val pans = FloatArray(MAX_CHANNELS)
    val flags = IntArray(MAX_CHANNELS)
    val strips = mutableMapOf<Int, StripSettings>()
    var i = 0
    while (i < MAX_CHANNELS) {
        val channel = channels.getOrNull(i) ?: ChannelSettings()
        val send = mix.sends[i]
        val pair = channel.stereo && i + 1 < MAX_CHANNELS
        val group = channel.group.takeIf { it in 1..MAX_GROUPS }?.let { mix.groups[it - 1] }
        val gain = Fader.toGain(send.level) * (group?.let { Fader.toGain(it.level) } ?: 1f)
        var bits = 0
        val audible = !channel.hidden && i < activeChannels
        if (send.mute || group?.mute == true || !audible) bits = bits or CompiledSends.MUTE
        // Un solo olvidado en un canal que ya no se ve dejaría todo en silencio sin explicación.
        if (send.solo && audible) bits = bits or CompiledSends.SOLO
        if (send.strip != null) bits = bits or CompiledSends.CUSTOM
        if (pair) {
            // En un par el paneo es un balance: baja el lado contrario sin sumar los dos.
            gains[i] = gain * (1f - send.pan.coerceAtLeast(0f))
            gains[i + 1] = gain * (1f + send.pan.coerceAtMost(0f))
            pans[i] = -1f
            pans[i + 1] = 1f
            flags[i] = bits
            flags[i + 1] = bits
            send.strip?.let { strips[i] = it; strips[i + 1] = it }
            i += 2
        } else {
            gains[i] = gain
            pans[i] = send.pan
            flags[i] = bits
            send.strip?.let { strips[i] = it }
            i++
        }
    }
    return CompiledSends(gains, pans, flags, strips)
}
