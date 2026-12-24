package com.monitoreosc.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MixEdit
import com.monitoreosc.net.ControlClient
import com.monitoreosc.server.EngineConfig
import com.monitoreosc.server.FakeEngine
import com.monitoreosc.server.MusicianLink
import com.monitoreosc.server.ServerEngine
import com.monitoreosc.server.ServerSettings
import com.monitoreosc.server.ServerStats
import com.monitoreosc.server.ShowStore
import com.monitoreosc.server.SourceKind
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createTempDirectory
import kotlin.math.sin
import kotlin.test.assertTrue

private val out = File("build/pantallas").apply { mkdirs() }

/** `taps` son toques en dp, para llegar a pestañas y cuadros que no se abren solos. */
internal fun shot(name: String, width: Int, height: Int, density: Float = 1f, taps: List<Offset> = emptyList(), hover: Offset? = null, content: @Composable () -> Unit) {
    val scene = ImageComposeScene(width, height, Density(density)) { MscTheme { content() } }
    try {
        var time = 0L
        fun settle() = repeat(25) { scene.render(time); time += 50_000_000L; Thread.sleep(30) }
        settle()
        for (tap in taps) {
            scene.sendPointerEvent(PointerEventType.Move, tap * density)
            scene.sendPointerEvent(PointerEventType.Press, tap * density)
            scene.sendPointerEvent(PointerEventType.Release, tap * density)
            settle()
        }
        if (hover != null) { scene.sendPointerEvent(PointerEventType.Move, hover * density); settle() }
        val png = scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes
        File(out, "$name.png").writeBytes(png)
        assertTrue(png.size > 5000, "$name salió vacía")
    } finally {
        scene.close()
    }
}

internal class LivelyEngine(base: ServerEngine = FakeEngine(16)) : ServerEngine by base {
    private var on = false
    /** Segundo de la función: el segundo músico tiene mala red y el tercero un teléfono lento. */
    @Volatile var second = 90
    override fun start(config: EngineConfig): Int { on = true; return 0 }
    override fun stop() { on = false }
    override fun port() = 9940
    override fun channelLabels() = listOf("Bombo", "Tarola", "Contratiempo", "Tom", "Aéreos L", "Aéreos R", "Bajo", "Guitarra", "Acústica", "Teclado L", "Teclado R", "Voz líder", "Coro 1", "Coro 2", "Clic", "Guía")
    override fun stats() = ServerStats(
        running = on, channels = 16, sampleRate = 48000, blockFrames = 64, inputLatencyMs = 4.1, sourceConnected = true, playing = true,
        positionSeconds = 83.0, lengthSeconds = 251.0, loadPercent = 7.4, blocks = 40_000, activeMusicians = 3, recording = true, recordedSeconds = 754.0,
    )
    override fun link(slot: Int): MusicianLink {
        val bad = (0..second).count { slot == 1 && (it > 280 || it % 71 < 3) }.toLong()
        val slow = (0..second).count { slot == 2 && it % 37 == 0 }.toLong()
        return MusicianLink(
            slot < 3, 20, second * 400L, 14 + bad * 9, 210 + bad * 20, bad, 14.2, if (slot == 1) 6.4 else 2.1, if (slot == 1) 44.0 else 17.5, 3.4,
            deviceGlitches = if (slot == 0) -1 else slow,
        )
    }
    override fun meters() = FloatArray(48) { i -> if (i < 16) 0.12f + 0.5f * kotlin.math.abs(sin(i * 1.7f)) else if (i in 32..34) 0.35f else 0f }
}

internal fun until(what: String, check: () -> Boolean) {
    val end = System.currentTimeMillis() + 5000
    while (!check()) { assertTrue(System.currentTimeMillis() < end, "No ocurrió a tiempo: $what"); Thread.sleep(20) }
}

/** Una banda ya montada, con tres músicos dentro, para dibujar las pantallas sin equipo real. */
internal class ScreenBand : AutoCloseable {
    private val dir = createTempDirectory("msc-pantallas")
    // Puertos libres: la prueba no debe aparecer en la red ni responder por un servidor de verdad.
    private val store = ShowStore(dir).apply { saveSettings(ServerSettings(httpPort = 0)) }
    val engine = LivelyEngine()
    val clock = AtomicLong(1_000_000)
    val server = ServerRuntime(engine, store, discoveryPort = 0, nowMs = clock::get)
    val session = MusicianRuntime.session
    val hub get() = server.hub
    val port: Int

    init {
        hub.updateSettings { it.copy(serverName = "Iglesia Central", source = SourceKind.Files, files = listOf("C:/Canción/Bombo.wav", "C:/Canción/Bajo.wav"), pin = "4821") }
        hub.start()
        listOf("🥁", "🥁", "🥁", "🥁", "🥁", "", "🎸", "🎸", "🎸", "🎹", "", "🎤", "👥", "👥", "⏱", "📢").forEachIndexed { i, icon -> hub.updateChannel(i) { it.copy(icon = icon) } }
        (0..4).forEach { i -> hub.updateChannel(i) { it.copy(group = 1) } }
        (11..13).forEach { i -> hub.updateChannel(i) { it.copy(group = 2) } }
        hub.updateChannel(4) { it.copy(stereo = true) }; hub.updateChannel(9) { it.copy(stereo = true) }
        hub.updateChannel(14) { it.copy(locked = true) }
        hub.setGroupName(0, "Batería"); hub.setGroupName(1, "Voces")
        hub.saveBoard("Domingo"); hub.saveBoard("Domingo"); hub.saveBoard("Concierto de Navidad")
        port = hub.state.value.httpPort
        listOf("Ana", "Beto", "Caro").forEachIndexed { i, n -> ControlClient("127.0.0.1", port).hello(HelloRequest("pantalla-$i-musico", n, "4821", latency = if (i == 1) LatencyProfile.Fast.name else "")) }
        hub.setCablePair(hub.addMusician("Baterista"), 1)
        hub.editMix("pantalla-0-musico", MixEdit.level(0, 0.8f)); hub.editMix("pantalla-0-musico", MixEdit.mute(7, true)); hub.editMix("pantalla-0-musico", MixEdit.level(11, 0.75f))
    }

    override fun close() {
        session.disconnect()
        Thread.sleep(200)
        server.close()
        dir.toFile().deleteRecursively()
    }
}
