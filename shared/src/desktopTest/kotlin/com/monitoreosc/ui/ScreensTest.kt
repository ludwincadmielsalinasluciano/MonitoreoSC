package com.monitoreosc.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.model.AssistRequest
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MixEdit
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.ServerAddress
import com.monitoreosc.net.ControlClient
import com.monitoreosc.server.EngineConfig
import com.monitoreosc.server.FakeEngine
import com.monitoreosc.server.MusicianLink
import com.monitoreosc.server.ServerEngine
import com.monitoreosc.server.ServerStats
import com.monitoreosc.server.ServerSettings
import com.monitoreosc.server.ShowStore
import com.monitoreosc.server.SourceKind
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

/** Dibuja todas las pantallas sin abrir ventanas. Las imágenes quedan en shared/build/pantallas. */
class ScreensTest {
    private val out = File("build/pantallas").apply { mkdirs() }

    /** `taps` son toques en dp, para llegar a pestañas y cuadros que no se abren solos. */
    private fun shot(name: String, width: Int, height: Int, density: Float = 1f, taps: List<Offset> = emptyList(), hover: Offset? = null, content: @Composable () -> Unit) {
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

    private class LivelyEngine(base: ServerEngine = FakeEngine(16)) : ServerEngine by base {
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

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!check()) { assertTrue(System.currentTimeMillis() < end, "No ocurrió a tiempo: $what"); Thread.sleep(20) }
    }

    @Test
    fun todasLasPantallasSeDibujan() {
        val dir = createTempDirectory("msc-pantallas")
        // Puertos libres: la prueba no debe aparecer en la red ni responder por un servidor de verdad.
        val store = ShowStore(dir).apply { saveSettings(ServerSettings(httpPort = 0)) }
        val engine = LivelyEngine()
        val clock = java.util.concurrent.atomic.AtomicLong(1_000_000)
        val server = ServerRuntime(engine, store, discoveryPort = 0, nowMs = clock::get)
        val session = MusicianRuntime.session
        try {
            val hub = server.hub
            hub.updateSettings { it.copy(serverName = "Iglesia Central", source = SourceKind.Files, files = listOf("C:/Canción/Bombo.wav", "C:/Canción/Bajo.wav"), pin = "4821") }
            hub.start()
            listOf("🥁", "🥁", "🥁", "🥁", "🥁", "", "🎸", "🎸", "🎸", "🎹", "", "🎤", "👥", "👥", "⏱", "📢").forEachIndexed { i, icon -> hub.updateChannel(i) { it.copy(icon = icon) } }
            (0..4).forEach { i -> hub.updateChannel(i) { it.copy(group = 1) } }
            (11..13).forEach { i -> hub.updateChannel(i) { it.copy(group = 2) } }
            hub.updateChannel(4) { it.copy(stereo = true) }; hub.updateChannel(9) { it.copy(stereo = true) }
            hub.updateChannel(14) { it.copy(locked = true) }
            hub.setGroupName(0, "Batería"); hub.setGroupName(1, "Voces")
            hub.saveBoard("Domingo"); hub.saveBoard("Domingo"); hub.saveBoard("Concierto de Navidad")
            val port = hub.state.value.httpPort
            listOf("Ana", "Beto", "Caro").forEachIndexed { i, n -> ControlClient("127.0.0.1", port).hello(HelloRequest("pantalla-$i-musico", n, "4821", latency = if (i == 1) LatencyProfile.Fast.name else "")) }
            hub.setCablePair(hub.addMusician("Baterista"), 1)
            hub.editMix("pantalla-0-musico", MixEdit.level(0, 0.8f)); hub.editMix("pantalla-0-musico", MixEdit.mute(7, true)); hub.editMix("pantalla-0-musico", MixEdit.level(11, 0.75f))

            for (s in ServerSection.entries.filter { it != ServerSection.Tests }) shot("pc-${s.name.lowercase()}", 1240, 800) { ServerApp(server, s) }
            shot("pc-minima", 1000, 640) { ServerApp(server, ServerSection.Stage) }
            shot("pc-pruebas", 1240, 800) { ServerApp(server, ServerSection.Tests) }

            // Cinco minutos de función en un instante.
            for (second in 0..300) { engine.second = second; clock.addAndGet(1000); hub.tick() }
            val band = ServerSection.Band
            shot("pc-conexion", 1240, 1500, taps = listOf(Offset(400f, 110f), Offset(1180f, 40f)), hover = Offset(1020f, 180f)) { ServerApp(server, band) }
            shot("pc-aviso", 1000, 640) { ServerApp(server, ServerSection.Stage) }
            shot("pc-agrupar", 1240, 800, taps = listOf(Offset(400f, 40f))) { ServerApp(server, ServerSection.Channels) }

            shot("tel-entrar", 1080, 2200, 2.75f) { MusicianApp() }
            session.connect(ServerAddress("127.0.0.1", port, "4821"), "Dani", audio = false)
            until("entrar") { session.ui.value.status == LinkStatus.Connected }
            session.edit(MixEdit.mute(2, true)); session.edit(MixEdit.level(6, 0.8f))
            shot("tel-mezcla", 1080, 2200, 2.75f) { MusicianApp() }
            shot("tel-chico", 720, 1280, 2f) { MusicianApp() }

            shot("tel-grupos", 1080, 2200, 2.75f, listOf(Offset(330f, 70f))) { MusicianApp() }
            val me = hub.state.value.show.musicians.first { it.name == "Dani" }.id
            hub.setHelper(me, true)
            until("permiso") { session.ui.value.state.helper }
            shot("tel-banda", 1080, 2200, 2.75f, listOf(Offset(275f, 775f))) { MusicianApp() }
            shot("tel-guardadas", 1080, 2200, 2.75f, listOf(Offset(196f, 775f))) { MusicianApp() }
            session.assist(session.ui.value.state.people.first { it.name == "Ana" }.id)
            until("mezcla de Ana") { session.ui.value.state.personName == "Ana" }
            shot("tel-ayudando", 1080, 2200, 2.75f) { MusicianApp() }
            shot("tel-chico-ayudando", 720, 1280, 2f) { MusicianApp() }
            shot("pc-ayudando", 1240, 800) { ServerApp(server, band) }
            session.assist("")
            until("volver") { session.ui.value.state.person.isEmpty() }
            ControlClient("127.0.0.1", port).apply { hello(HelloRequest("pantalla-0-musico", "Ana", "4821")) }.let { ana ->
                hub.setHelper("pantalla-0-musico", true)
                ana.assist(AssistRequest(ana.state(0).people.first { it.name == "Dani" }.id))
            }
            until("aviso de ayuda") { session.ui.value.state.helpedBy == "Ana" }
            shot("tel-ayudado", 720, 1280, 2f) { MusicianApp() }
        } finally {
            session.disconnect()
            Thread.sleep(200)
            server.close()
            dir.toFile().deleteRecursively()
        }
    }
}
