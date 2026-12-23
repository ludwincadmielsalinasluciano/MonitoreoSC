package com.monitoreosc.server

import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.model.CompiledSends
import com.monitoreosc.model.FxSettings
import com.monitoreosc.model.MasterSettings
import com.monitoreosc.model.StripSettings

enum class SourceKind(val label: String) {
    Demo("Banda de demostración"),
    Files("Archivos multipista"),
    Wasapi("Interfaz de Windows (WASAPI)"),
    Asio("Interfaz ASIO"),
}

enum class CableKind(val label: String) {
    None("Apagado"),
    Wasapi("Salida de Windows"),
    SameAsio("Salidas de la misma interfaz ASIO"),
}

data class EngineConfig(
    val source: SourceKind,
    val deviceId: String,
    val bufferFrames: Int,
    val exclusive: Boolean,
    val firstChannel: Int,
    val channels: Int,
    val files: List<String>,
    val port: Int,
    val uncompressed: Boolean,
    val bitrate: Int,
    val complexity: Int,
    val cable: CableKind,
    val cableDeviceId: String,
)

data class ServerStats(
    val running: Boolean = false,
    val channels: Int = 0,
    val sampleRate: Int = 0,
    val blockFrames: Int = 0,
    val inputLatencyMs: Double = 0.0,
    val overflows: Long = 0,
    val sourceConnected: Boolean = false,
    val playing: Boolean = false,
    val positionSeconds: Double = 0.0,
    val lengthSeconds: Double = 0.0,
    val loadPercent: Double = 0.0,
    val worstBlockMs: Double = 0.0,
    val lateBlocks: Long = 0,
    val blocks: Long = 0,
    val activeMusicians: Int = 0,
    val cablePairs: Int = 0,
    val cableLatencyMs: Double = 0.0,
    val cableUnderruns: Long = 0,
    val recording: Boolean = false,
    val recordedSeconds: Double = 0.0,
    val recordDropped: Long = 0,
    val recordDiskError: Boolean = false,
)

data class MusicianLink(
    val connected: Boolean = false,
    val msSinceSeen: Int = -1,
    val framesPlayed: Long = 0,
    val framesLost: Long = 0,
    val framesRecovered: Long = 0,
    val dropouts: Long = 0,
    val bufferMs: Double = 0.0,
    val jitterMs: Double = 0.0,
    val outputLatencyMs: Double = 0.0,
    val rttMs: Double = 0.0,
    /** Veces que su equipo no dio abasto con el sonido, aparte de la red. −1 = no lo informa. */
    val deviceGlitches: Long = -1,
) {
    val lossPercent get() = if (framesPlayed + framesLost == 0L) 0.0 else 100.0 * framesLost / (framesPlayed + framesLost)
    val totalLatencyMs get() = rttMs / 2 + bufferMs + outputLatencyMs + 5.0
}

/** Lo que el controlador le pide al motor. Las pruebas usan una versión en memoria. */
interface ServerEngine {
    fun start(config: EngineConfig): Int
    fun stop()
    fun port(): Int
    fun channelLabels(): List<String>
    fun setToken(slot: Int, token: Long)
    fun setSends(slot: Int, sends: CompiledSends)
    fun setMaster(slot: Int, master: MasterSettings)
    fun setChannel(channel: Int, trim: Float, reverb: Float, delay: Float)
    fun setSharedStrip(channel: Int, strip: StripSettings)
    fun setCustomStrip(slot: Int, channel: Int, strip: StripSettings)
    fun setFx(fx: FxSettings)
    fun setCablePair(pair: Int, slot: Int)
    fun setPlaying(playing: Boolean)
    fun setLooping(looping: Boolean)
    fun seek(seconds: Double)
    fun startRecording(directory: String, names: List<String>): Boolean
    fun stopRecording()
    fun stats(): ServerStats
    fun link(slot: Int): MusicianLink
    fun address(slot: Int): String
    /** 32 entradas y después 16 mezclas, de 0 a 1. */
    fun meters(): FloatArray
}

data class AsioDriver(val id: String, val name: String)

/** Motor nativo del servidor. Solo existe en Windows. */
object NativeServer : ServerEngine {
    init {
        check(NativeEngine.isAvailable()) { "No se pudo cargar el motor de audio (monitoreo_engine.dll)" }
    }

    fun listAsioDrivers(): List<AsioDriver> = nativeListAsioDrivers().mapNotNull { row ->
        row.split('\t').takeIf { it.size == 2 }?.let { AsioDriver(it[0], it[1]) }
    }

    fun showAsioPanel() = nativeShowAsioPanel()

    override fun start(config: EngineConfig) = nativeStart(
        config.source.ordinal, config.deviceId, config.bufferFrames, config.exclusive, config.firstChannel, config.channels,
        config.files.toTypedArray(), config.port, if (config.uncompressed) 1 else 0, config.bitrate, config.complexity,
        config.cable.ordinal, config.cableDeviceId,
    )

    override fun stop() = nativeStop()
    override fun port() = nativePort()
    override fun channelLabels() = nativeChannelLabels().toList()
    override fun setToken(slot: Int, token: Long) = nativeSetToken(slot, token)
    override fun setSends(slot: Int, sends: CompiledSends) = nativeSetSends(slot, sends.gains, sends.pans, sends.flags)
    override fun setMaster(slot: Int, master: MasterSettings) = nativeSetMaster(slot, master.toFloatArray())
    override fun setChannel(channel: Int, trim: Float, reverb: Float, delay: Float) = nativeSetChannel(channel, trim, reverb, delay)
    override fun setSharedStrip(channel: Int, strip: StripSettings) = nativeSetStrip(-1, channel, strip.toFloatArray())
    override fun setCustomStrip(slot: Int, channel: Int, strip: StripSettings) = nativeSetStrip(slot, channel, strip.toFloatArray())
    override fun setFx(fx: FxSettings) = nativeSetFx(fx.toFloatArray())
    override fun setCablePair(pair: Int, slot: Int) = nativeSetCablePair(pair, slot)
    override fun setPlaying(playing: Boolean) = nativeSetPlaying(playing)
    override fun setLooping(looping: Boolean) = nativeSetLooping(looping)
    override fun seek(seconds: Double) = nativeSeek(seconds)
    override fun startRecording(directory: String, names: List<String>) = nativeStartRecording(directory, names.toTypedArray())
    override fun stopRecording() = nativeStopRecording()
    override fun address(slot: Int): String = nativeReadAddress(slot)
    override fun meters(): FloatArray = nativeReadMeters()

    override fun stats(): ServerStats {
        val v = nativeReadStats()
        return ServerStats(
            v[0] > 0.5, v[1].toInt(), v[2].toInt(), v[3].toInt(), v[4], v[5].toLong(), v[6] > 0.5, v[7] > 0.5, v[8], v[9],
            v[10], v[11], v[12].toLong(), v[13].toLong(), v[14].toInt(), v[15].toInt(), v[16], v[17].toLong(),
            v[18] > 0.5, v[19], v[20].toLong(), v[21] > 0.5,
        )
    }

    override fun link(slot: Int): MusicianLink {
        val v = nativeReadLink(slot)
        return MusicianLink(
            v[0] > 0.5, v[1].toInt(), v[2].toLong(), v[3].toLong(), v[4].toLong(), v[5].toLong(), v[6], v[7], v[8], v[9], v[10].toLong(),
        )
    }

    @JvmStatic private external fun nativeListAsioDrivers(): Array<String>
    @JvmStatic private external fun nativeStart(
        source: Int, deviceId: String, bufferFrames: Int, exclusive: Boolean, firstChannel: Int, channels: Int,
        files: Array<String>, port: Int, codec: Int, bitrate: Int, complexity: Int, cable: Int, cableDevice: String,
    ): Int
    @JvmStatic private external fun nativeStop()
    @JvmStatic private external fun nativePort(): Int
    @JvmStatic private external fun nativeShowAsioPanel()
    @JvmStatic private external fun nativeChannelLabels(): Array<String>
    @JvmStatic private external fun nativeSetToken(slot: Int, token: Long)
    @JvmStatic private external fun nativeSetSends(slot: Int, gains: FloatArray, pans: FloatArray, flags: IntArray)
    @JvmStatic private external fun nativeSetMaster(slot: Int, values: FloatArray)
    @JvmStatic private external fun nativeSetChannel(channel: Int, trim: Float, reverb: Float, delay: Float)
    @JvmStatic private external fun nativeSetStrip(slot: Int, channel: Int, values: FloatArray)
    @JvmStatic private external fun nativeSetFx(values: FloatArray)
    @JvmStatic private external fun nativeSetCablePair(pair: Int, slot: Int)
    @JvmStatic private external fun nativeSetPlaying(on: Boolean)
    @JvmStatic private external fun nativeSetLooping(on: Boolean)
    @JvmStatic private external fun nativeSeek(seconds: Double)
    @JvmStatic private external fun nativeStartRecording(directory: String, names: Array<String>): Boolean
    @JvmStatic private external fun nativeStopRecording()
    @JvmStatic private external fun nativeReadStats(): DoubleArray
    @JvmStatic private external fun nativeReadLink(slot: Int): DoubleArray
    @JvmStatic private external fun nativeReadAddress(slot: Int): String
    @JvmStatic private external fun nativeReadMeters(): FloatArray
}
