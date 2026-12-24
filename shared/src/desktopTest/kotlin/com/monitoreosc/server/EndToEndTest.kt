package com.monitoreosc.server

import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.engine.LocalStore
import com.monitoreosc.engine.NativeClient
import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.model.MixEdit
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.MusicianSession
import com.monitoreosc.musician.ServerAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assume.assumeTrue
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertTrue

/** Todo de verdad: motor nativo, control HTTP, UDP y la salida de audio de esta PC (en silencio). */
class EndToEndTest {
    private fun until(what: String, timeoutMs: Int = 6000, check: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        while (!check()) {
            assertTrue(System.nanoTime() < end, "No ocurrió a tiempo: $what")
            Thread.sleep(20)
        }
    }

    @Test
    fun unMusicoEscuchaSuMezclaPorLaRed() {
        assumeTrue("sin motor nativo", NativeEngine.isAvailable())
        assumeTrue("sin salida de audio", NativeEngine.listOutputDevices().isNotEmpty())
        val dir = createTempDirectory("msc-e2e")
        val savedProfile = LocalStore.get("profile") // es el ajuste real de esta PC: al terminar queda como estaba
        val hub = MonitorHub(NativeServer, ShowStore(dir))
        val server = ControlServer(hub)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            hub.updateSettings { it.copy(source = SourceKind.Demo, udpPort = 19950) }
            assertTrue(hub.start(), hub.state.value.message)
            val port = server.start(0)
            NativeClient.setVolume(0f)
            val session = MusicianSession(scope, clientId = "prueba-extremo")
            session.changeProfile(LatencyProfile.Balanced)
            session.connect(ServerAddress("127.0.0.1", port), "Prueba")
            until("conectar") { session.ui.value.status == LinkStatus.Connected }
            until("sonar") { NativeClient.stats().playing }
            val slot = hub.state.value.seatOf("prueba-extremo")
            fun mixPeak() = NativeServer.meters()[32 + slot]
            until("nivel en su mezcla") { mixPeak() > 0.02f }

            Thread.sleep(4000)
            val stats = NativeClient.stats()
            val link = NativeServer.link(slot)
            val server1 = NativeServer.stats()
            println("Receptor: colchón %.1f ms, objetivo %.1f, salida %.1f ms, viaje %.2f ms, total %s, cortes %d, perdidos %d".format(
                stats.bufferMs, stats.targetMs, stats.outputLatencyMs, stats.rttMs, stats.estimatedLatencyMs?.let { "%.1f ms".format(it) }, stats.dropouts, stats.framesLost))
            println("Servidor: carga %.1f %%, peor bloque %.2f ms, tarde %d de %d; lo que ve del músico: %s".format(
                server1.loadPercent, server1.worstBlockMs, server1.lateBlocks, server1.blocks, link))
            assertTrue(link.connected && link.framesPlayed > 1000)
            assertTrue(stats.framesLost < 20, "perdidos: ${stats.framesLost}")

            // El técnico le sube el colchón desde la PC mientras suena.
            val cuts = stats.dropouts
            hub.setLatency("prueba-extremo", LatencyProfile.Safe)
            until("el receptor obedece") { session.profile.value == LatencyProfile.Safe && NativeClient.stats().targetMs > stats.targetMs + 2 }
            Thread.sleep(3000)
            NativeClient.stats().let {
                println("Receptor: con más colchón %.1f ms, objetivo %.1f, cortes %d".format(it.bufferMs, it.targetMs, it.dropouts))
                assertTrue(it.playing && it.dropouts == cuts, "cambiar el colchón no debe cortar el sonido: ${it.dropouts - cuts}")
            }

            // Silenciar todo desde el músico debe llegar al motor en décimas de segundo.
            session.edit(MixEdit.master(session.ui.value.mix.master.copy(level = 0f)))
            until("silencio en su mezcla", 1500) { mixPeak() < 0.001f }
            session.edit(MixEdit.master(session.ui.value.mix.master.copy(level = 0.75f)))
            until("vuelve el sonido", 1500) { mixPeak() > 0.02f }

            // Sin señal, los medidores de los canales se apagan en vez de quedarse encendidos.
            until("medidores encendidos") { NativeClient.meters().any { it > 0.01f } }
            hub.stop()
            until("medidores apagados", 1500) { NativeClient.meters().let { m -> m.isNotEmpty() && m.all { it == 0f } } }

            // Reiniciar el motor no obliga al músico a hacer nada.
            assertTrue(hub.start(), hub.state.value.message)
            val before = NativeClient.stats().framesPlayed
            until("sonar tras reiniciar") { NativeClient.stats().framesPlayed > before + 400 }
            session.disconnect()
            until("soltar el lugar") { hub.state.value.seats.all { it == null } }
        } finally {
            (LatencyProfile.of(savedProfile) ?: LatencyProfile.Balanced).let { LocalStore.put("profile", it.name); NativeClient.setProfile(it) }
            NativeClient.setVolume(1f)
            NativeClient.stop()
            scope.cancel()
            server.stop()
            hub.close()
            dir.toFile().deleteRecursively()
        }
    }
}
