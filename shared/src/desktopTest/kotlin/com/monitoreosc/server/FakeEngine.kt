package com.monitoreosc.server

import com.monitoreosc.model.CompiledSends
import com.monitoreosc.model.FxSettings
import com.monitoreosc.model.MasterSettings
import com.monitoreosc.model.StripSettings
import java.util.concurrent.ConcurrentHashMap

class FakeEngine(var channels: Int = 8) : ServerEngine {
    val startCodes = ArrayDeque<Int>()
    val starts = mutableListOf<EngineConfig>()
    @Volatile var running = false
    @Volatile var sourceConnected = true
    val tokens = ConcurrentHashMap<Int, Long>()
    val sends = ConcurrentHashMap<Int, CompiledSends>()
    val masters = ConcurrentHashMap<Int, MasterSettings>()
    val shared = ConcurrentHashMap<Int, StripSettings>()
    val custom = ConcurrentHashMap<Pair<Int, Int>, StripSettings>()
    val cable = ConcurrentHashMap<Int, Int>()
    val linked = ConcurrentHashMap.newKeySet<Int>()
    /** Para imitar lo que informa un teléfono concreto. */
    val links = ConcurrentHashMap<Int, MusicianLink>()

    override fun start(config: EngineConfig): Int {
        starts += config
        val code = startCodes.removeFirstOrNull() ?: 0
        running = code == 0
        if (running) sourceConnected = true
        return code
    }
    override fun stop() { running = false }
    override fun port() = starts.lastOrNull()?.port ?: 0
    override fun channelLabels() = List(channels) { "Entrada ${it + 1}" }
    override fun setToken(slot: Int, token: Long) { tokens[slot] = token }
    override fun setSends(slot: Int, sends: CompiledSends) { this.sends[slot] = sends }
    override fun setMaster(slot: Int, master: MasterSettings) { masters[slot] = master }
    override fun setChannel(channel: Int, trim: Float, reverb: Float, delay: Float) = Unit
    override fun setSharedStrip(channel: Int, strip: StripSettings) { shared[channel] = strip }
    override fun setCustomStrip(slot: Int, channel: Int, strip: StripSettings) { custom[slot to channel] = strip }
    override fun setFx(fx: FxSettings) = Unit
    override fun setCablePair(pair: Int, slot: Int) { cable[pair] = slot }
    override fun setPlaying(playing: Boolean) = Unit
    override fun setLooping(looping: Boolean) = Unit
    override fun seek(seconds: Double) = Unit
    override fun startRecording(directory: String, names: List<String>) = true
    override fun stopRecording() = Unit
    override fun stats() = ServerStats(running = running, channels = channels, sourceConnected = sourceConnected)
    override fun link(slot: Int) = links[slot] ?: MusicianLink(connected = slot in linked)
    override fun address(slot: Int) = ""
    override fun meters() = FloatArray(48) { it / 100f }
}
