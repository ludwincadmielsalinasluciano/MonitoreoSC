package com.monitoreosc.ui

import androidx.compose.ui.geometry.Offset
import com.monitoreosc.model.AssistRequest
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MixEdit
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.ServerAddress
import com.monitoreosc.net.ControlClient
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Dibuja todas las pantallas sin abrir ventanas. Las imágenes quedan en shared/build/pantallas. */
class ScreensTest {
    @Test
    fun laInvitacionDelQrSeVeAunqueEstuvieraMidiendo() {
        try {
            MusicianRuntime.testing.value = true
            shot("tel-midiendo", 1080, 2200, 2.75f) { MusicianApp() }
            assertTrue(MusicianRuntime.testing.value)
            MusicianRuntime.invite(ServerAddress("192.168.0.65"))
            shot("tel-invitacion", 1080, 2200, 2.75f) { MusicianApp() }
            assertFalse(MusicianRuntime.testing.value)
        } finally {
            MusicianRuntime.testing.value = false
            MusicianRuntime.invitation.value = null
        }
    }

    @Test
    fun todasLasPantallasSeDibujan() = ScreenBand().use { band ->
        val server = band.server; val hub = band.hub; val engine = band.engine; val session = band.session; val port = band.port
        for (s in ServerSection.entries.filter { it != ServerSection.Tests }) shot("pc-${s.name.lowercase()}", 1240, 800) { ServerApp(server, s) }
        shot("pc-minima", 1000, 640) { ServerApp(server, ServerSection.Stage) }
        shot("pc-pruebas", 1240, 800) { ServerApp(server, ServerSection.Tests) }

        // Cinco minutos de función en un instante.
        for (second in 0..300) { engine.second = second; band.clock.addAndGet(1000); hub.tick() }
        val people = ServerSection.Band
        shot("pc-conexion", 1240, 1500, taps = listOf(Offset(400f, 110f), Offset(1180f, 40f)), hover = Offset(1020f, 180f)) { ServerApp(server, people) }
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
        shot("pc-ayudando", 1240, 800) { ServerApp(server, people) }
        session.assist("")
        until("volver") { session.ui.value.state.person.isEmpty() }
        ControlClient("127.0.0.1", port).apply { hello(HelloRequest("pantalla-0-musico", "Ana", "4821")) }.let { ana ->
            hub.setHelper("pantalla-0-musico", true)
            ana.assist(AssistRequest(ana.state(0).people.first { it.name == "Dani" }.id))
        }
        until("aviso de ayuda") { session.ui.value.state.helpedBy == "Ana" }
        shot("tel-ayudado", 720, 1280, 2f) { MusicianApp() }
    }
}
