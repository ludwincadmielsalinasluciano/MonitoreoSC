package com.monitoreosc.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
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

    private fun shot(name: String, width: Int, height: Int, density: Float = 1f, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width, height, Density(density)) { MscTheme { content() } }
        try {
            repeat(25) { scene.render(it * 50_000_000L); Thread.sleep(30) }
            val png = scene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(out, "$name.png").writeBytes(png)
            assertTrue(png.size > 5000, "$name salió vacía")
        } finally {
            scene.close()
        }
    }

    private class LivelyEngine(base: ServerEngine = FakeEngine(16)) : ServerEngine by base {
        private var on = false
        override fun start(config: EngineConfig): Int { on = true; return 0 }
        override fun stop() { on = false }
        override fun port() = 9940
        override fun channelLabels() = listOf("Bombo", "Tarola", "Contratiempo", "Tom", "Aéreos L", "Aéreos R", "Bajo", "Guitarra", "Acústica", "Teclado L", "Teclado R", "Voz líder", "Coro 1", "Coro 2", "Clic", "Guía")
        override fun stats() = ServerStats(
            running = on, channels = 16, sampleRate = 48000, blockFrames = 64, inputLatencyMs = 4.1, sourceConnected = true, playing = true,
            positionSeconds = 83.0, lengthSeconds = 251.0, loadPercent = 7.4, blocks = 40_000, activeMusicians = 3, recording = true, recordedSeconds = 754.0,
        )
        override fun link(slot: Int) = MusicianLink(slot < 3, 20, 90_000, 14, 210, slot.toLong(), 14.2, 2.1, if (slot == 1) 44.0 else 17.5, 3.4)
        override fun meters() = FloatArray(48) { i -> if (i < 16) 0.12f + 0.5f * kotlin.math.abs(sin(i * 1.7f)) else if (i in 32..34) 0.35f else 0f }
    }

    @Test
    fun todasLasPantallasSeDibujan() {
        val dir = createTempDirectory("msc-pantallas")
        // Puertos libres: la prueba no debe aparecer en la red ni responder por un servidor de verdad.
        val store = ShowStore(dir).apply { saveSettings(ServerSettings(httpPort = 0)) }
        val server = ServerRuntime(LivelyEngine(), store, discoveryPort = 0)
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
            listOf("Ana", "Beto", "Caro").forEachIndexed { i, n -> ControlClient("127.0.0.1", port).hello(HelloRequest("pantalla-$i-musico", n, "4821")) }
            hub.setCablePair(hub.addMusician("Baterista"), 1)
            hub.editMix("pantalla-0-musico", MixEdit.level(0, 0.8f)); hub.editMix("pantalla-0-musico", MixEdit.mute(7, true)); hub.editMix("pantalla-0-musico", MixEdit.level(11, 0.75f))

            for (s in ServerSection.entries.filter { it != ServerSection.Tests }) shot("pc-${s.name.lowercase()}", 1240, 800) { ServerApp(server, s) }
            shot("pc-minima", 1000, 640) { ServerApp(server, ServerSection.Stage) }
            shot("pc-pruebas", 1240, 800) { ServerApp(server, ServerSection.Tests) }

            shot("tel-entrar", 1080, 2200, 2.75f) { MusicianApp() }
            session.connect(ServerAddress("127.0.0.1", port, "4821"), "Dani", audio = false)
            val end = System.currentTimeMillis() + 5000
            while (session.ui.value.status != LinkStatus.Connected && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue(session.ui.value.status == LinkStatus.Connected, session.ui.value.message)
            session.edit(MixEdit.mute(2, true)); session.edit(MixEdit.level(6, 0.8f))
            shot("tel-mezcla", 1080, 2200, 2.75f) { MusicianApp() }
            shot("tel-chico", 720, 1280, 2f) { MusicianApp() }
        } finally {
            session.disconnect()
            Thread.sleep(200)
            server.close()
            dir.toFile().deleteRecursively()
        }
    }
}
