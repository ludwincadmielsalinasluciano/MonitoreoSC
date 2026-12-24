package com.monitoreosc.server

import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.engine.LocalStore
import com.monitoreosc.model.AssistRequest
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.CopyRequest
import com.monitoreosc.model.EditRequest
import com.monitoreosc.model.Fader
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MAX_EDITS
import com.monitoreosc.model.MixEdit
import com.monitoreosc.model.MusicianState
import com.monitoreosc.model.ProtocolJson
import com.monitoreosc.musician.AudioReceiver
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.MusicianSession
import com.monitoreosc.musician.ServerAddress
import com.monitoreosc.net.ControlClient
import com.monitoreosc.net.ControlException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Un teléfono que ajusta la mezcla de otro, copiar entre compañeros y el colchón cambiado desde la PC. */
class HelperTest {
    private val dir: Path = createTempDirectory("msc-ayuda")
    private val engine = FakeEngine()
    private val clock = AtomicInteger(1_000_000)
    private val hub = MonitorHub(engine, ShowStore(dir), { clock.get().toLong() }, saveDelayMs = 20).also { it.start() }
    private val server = ControlServer(hub, pollMs = 1500)
    private val port = server.start(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun id(n: Int) = "musico-numero-$n"
    private fun join(n: Int, name: String, audio: Boolean = true, latency: String = "") =
        ControlClient("127.0.0.1", port).also { it.hello(HelloRequest(id(n), name, "", audio, latency = latency)) }

    private fun MusicianState.idOf(name: String) = people.first { it.name == name }.id
    private fun mixOf(n: Int) = hub.state.value.show.musicians.first { it.id == id(n) }.mix
    private fun gain(n: Int, channel: Int) = engine.sends[hub.state.value.seatOf(id(n))]!!.gains[channel]
    private fun refused(call: () -> Unit) = assertFailsWith<ControlException> { call() }.status

    private fun until(what: String, timeoutMs: Int = 5000, check: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        while (!check()) {
            assertTrue(System.nanoTime() < end, "No ocurrió a tiempo: $what")
            Thread.sleep(10)
        }
    }

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        server.stop()
        hub.close()
        dir.toFile().deleteRecursively()
    }

    @Test
    fun sinPermisoNadieTocaLaMezclaDeOtro() {
        val ana = join(1, "Ana")
        val beto = join(2, "Beto")
        val target = beto.state(0).idOf("Ana")
        assertFalse(beto.state(0).helper)
        assertEquals(403, refused { beto.assist(AssistRequest(target)) })
        assertEquals(403, refused { beto.edit(EditRequest(0, listOf(MixEdit.level(0, 0.1f)), target)) })
        assertEquals(403, refused { beto.bank(BankRequest(BankRequest.SAVE, "Robada", target)) })
        assertEquals(403, refused { beto.copy(CopyRequest("", CopyRequest.MIX, target)) })
        assertEquals(0.6f, ana.state(0).mix.sends[0].level)
    }

    @Test
    fun laLlaveDeUnMusicoNuncaSaleDelServidor() {
        join(1, "Ana")
        val beto = join(2, "Beto")
        hub.setHelper(id(2), true)
        beto.assist(AssistRequest(beto.state(0).idOf("Ana")))
        val sent = ProtocolJson.encodeToString(MusicianState.serializer(), beto.state(0))
        assertFalse(id(1) in sent, "con el clientId de Ana se podría entrar como ella")
        assertFalse(hub.state.value.settings.serverId in sent)
    }

    @Test
    fun quienAyudaVeOyeYMueveLaMezclaDelOtro() {
        hub.updateChannel(3) { it.copy(locked = true) }
        val ana = join(1, "Ana")
        val beto = join(2, "Beto")
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.2f))))
        beto.edit(EditRequest(0, listOf(MixEdit.level(0, 0.9f))))
        hub.setHelper(id(2), true)
        val target = beto.state(0).idOf("Ana")
        val before = ana.state(0)
        beto.assist(AssistRequest(target))

        val seen = beto.state(0)
        assertEquals("Ana", seen.personName)
        assertEquals(0.2f, seen.mix.sends[0].level)
        assertEquals(Fader.toGain(0.2f), gain(2, 0), "Beto oye la mezcla de Ana")
        assertEquals("Beto", ana.state(before.rev).helpedBy)
        assertEquals(id(1), hub.state.value.sessions[id(2)]?.helping)

        // Trabaja como técnico: también mueve lo que Ana tiene fijo, y suena en los dos.
        val shown = ana.state(0)
        beto.edit(EditRequest(seen.rev, listOf(MixEdit.level(0, 0.5f), MixEdit.level(3, 0.3f)), target))
        val moved = ana.state(shown.rev)
        assertEquals(0.5f, moved.mix.sends[0].level)
        assertEquals(0.3f, moved.mix.sends[3].level)
        assertEquals(Fader.toGain(0.5f), gain(1, 0))
        assertEquals(Fader.toGain(0.5f), gain(2, 0))
        // Ana también puede moverla a la vez y Beto lo ve.
        val last = beto.state(0)
        ana.edit(EditRequest(moved.rev, listOf(MixEdit.level(1, 0.15f))))
        assertEquals(0.15f, beto.state(last.rev).mix.sends[1].level)

        beto.assist(AssistRequest(""))
        assertEquals(0.9f, beto.state(0).mix.sends[0].level, "su propia mezcla quedó como estaba")
        assertEquals(Fader.toGain(0.9f), gain(2, 0))
        assertEquals("", ana.state(0).helpedBy)
    }

    @Test
    fun unCambioQueSaleTardeNoCaeEnLaMezclaEquivocada() {
        join(1, "Ana")
        val beto = join(2, "Beto")
        hub.setHelper(id(2), true)
        val target = beto.state(0).idOf("Ana")
        beto.assist(AssistRequest(target))
        beto.assist(AssistRequest(""))
        beto.edit(EditRequest(0, listOf(MixEdit.level(0, 0.33f)), target))
        beto.edit(EditRequest(0, listOf(MixEdit.level(0, 0.77f))))
        assertEquals(0.33f, mixOf(1).sends[0].level)
        assertEquals(0.77f, mixOf(2).sends[0].level)
        assertEquals(Fader.toGain(0.77f), gain(2, 0))
    }

    @Test
    fun laAyudaTerminaSiQuitanElPermisoOSeVaAlguno() {
        val ana = join(1, "Ana")
        var beto = join(2, "Beto")
        hub.editMix(id(1), MixEdit.level(0, 0.2f))
        hub.setHelper(id(2), true)
        val target = beto.state(0).idOf("Ana")

        beto.assist(AssistRequest(target))
        hub.setHelper(id(2), false)
        assertEquals("", beto.state(0).person)
        assertFalse(beto.state(0).helper)
        assertEquals(Fader.toGain(0.6f), gain(2, 0), "vuelve a oír lo suyo")

        hub.setHelper(id(2), true)
        beto.assist(AssistRequest(target))
        beto.leave()
        assertEquals("", ana.state(0).helpedBy)
        beto = join(2, "Beto")
        assertEquals("", beto.state(0).person, "al entrar otra vez empieza en la suya")

        beto.assist(AssistRequest(target))
        hub.kick(id(2))
        assertEquals("", ana.state(0).helpedBy)

        beto = join(2, "Beto")
        beto.assist(AssistRequest(target))
        hub.removeMusician(id(1))
        assertEquals("", beto.state(0).person)
        assertEquals(Fader.toGain(0.6f), gain(2, 0))
        assertEquals(404, refused { beto.assist(AssistRequest(target)) })
    }

    @Test
    fun sePuedeAyudarAQuienNoEstaConectado() {
        join(1, "Ana").leave()
        val beto = join(2, "Beto")
        hub.setHelper(id(2), true)
        val target = beto.state(0).idOf("Ana")
        assertFalse(beto.state(0).people.first { it.id == target }.online)
        beto.assist(AssistRequest(target))
        beto.edit(EditRequest(0, listOf(MixEdit.level(0, 0.4f)), target))
        assertEquals(0.4f, mixOf(1).sends[0].level)
        assertEquals(Fader.toGain(0.4f), gain(2, 0))
        assertEquals(32, beto.meters().inputs.size, "los medidores siguen llegando")
    }

    @Test
    fun elPermisoEsDeLaPersonaYNoViajaConLosTableros() {
        val reserved = hub.addMusician("Caro")
        hub.setHelper(reserved, true)
        assertFalse(reserved in hub.state.value.settings.helpers, "cualquiera podría entrar con el nombre Caro")
        join(2, "Beto")
        hub.setHelper(id(2), true)
        hub.saveBoard("Domingo")
        hub.setHelper(id(2), false)
        assertTrue(hub.loadBoard("Domingo"))
        assertTrue(hub.state.value.settings.helpers.isEmpty())
        hub.setHelper(id(2), true)
        hub.removeMusician(id(2))
        assertTrue(hub.state.value.settings.helpers.isEmpty())
    }

    @Test
    fun unMusicoCopiaDeSuCompaneroSinTocarSuMezcla() {
        hub.updateChannel(3) { it.copy(locked = true) }
        val ana = join(1, "Ana")
        val beto = join(2, "Beto")
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.2f), MixEdit.assign(0, 5), MixEdit.groupName(5, "Mis voces"))))
        hub.editMix(id(1), MixEdit.level(3, 0.1f))
        val source = beto.state(0).idOf("Ana")

        beto.copy(CopyRequest(source, CopyRequest.GROUPS))
        assertEquals(5, mixOf(2).layout?.groups?.get(0))
        assertEquals("Mis voces", mixOf(2).layout?.names?.get(4))
        assertEquals(0.6f, mixOf(2).sends[0].level, "los volúmenes no cambian")

        val seen = beto.state(0)
        val reply = beto.copy(CopyRequest(source, CopyRequest.MIX))
        assertTrue(reply.rev < reply.applied, "lo copiado llega en la siguiente consulta")
        assertEquals(0.2f, beto.state(seen.rev).mix.sends[0].level)
        assertEquals(0.6f, mixOf(2).sends[3].level, "un canal fijo no se cambia copiando")
        assertEquals(0.2f, mixOf(1).sends[0].level)
        assertEquals(400, refused { beto.copy(CopyRequest(source, "inventado")) })
        assertEquals(404, refused { beto.copy(CopyRequest("0123456789abcdef", CopyRequest.MIX)) })
    }

    @Test
    fun losGruposPropiosSuenanEnElMotorYNoAfectanALosDemas() {
        hub.updateChannel(0) { it.copy(group = 1) }
        val ana = join(1, "Ana")
        join(2, "Beto")
        ana.edit(EditRequest(0, listOf(MixEdit.assign(0, 0), MixEdit.assign(1, 2), MixEdit(MixEdit.GROUP, 1, level = 0.5f))))
        val alone = Fader.toGain(0.6f)
        assertEquals(alone * Fader.toGain(0.5f), gain(1, 1), 0.0001f)
        assertEquals(alone, gain(2, 1), 0.0001f)
        // Lo que el técnico reagrupa ya no le cambia el orden a Ana.
        hub.updateChannel(1) { it.copy(group = 3) }
        assertEquals(2, mixOf(1).layout?.groups?.get(1))
        assertNull(mixOf(2).layout)
        assertEquals(3, ana.state(0).channels[1].group)
    }

    @Test
    fun elColchonSeCambiaDesdeLaPcYDesdeElTelefono() {
        val ana = join(1, "Ana", latency = LatencyProfile.Balanced.name)
        val old = join(2, "Beto")
        val page = join(3, "Caro", audio = false, latency = LatencyProfile.Balanced.name)
        val seen = ana.state(0)
        hub.setLatency(id(1), LatencyProfile.Safe)
        assertEquals(LatencyProfile.Safe.name, ana.state(seen.rev).latency)
        ana.edit(EditRequest(0, emptyList(), latency = LatencyProfile.Fast.name))
        assertEquals(LatencyProfile.Fast, hub.state.value.sessions[id(1)]?.latency)
        assertEquals("", old.state(0).latency, "una app anterior no lo informa")
        assertEquals("", page.state(0).latency, "la página no recibe audio")
        ana.edit(EditRequest(0, emptyList(), latency = "inventado"))
        assertEquals(LatencyProfile.Fast, hub.state.value.sessions[id(1)]?.latency)
    }

    private object SilentReceiver : AudioReceiver {
        override fun start(ip: String, port: Int, token: Long, profile: LatencyProfile) = 0
        override fun stop() = Unit
    }

    @Test
    fun laAppAyudaCambiaDeColchonYSeRecuperaDeUnRechazo() {
        val saved = LocalStore.get("profile") // es el ajuste real de esta PC: al terminar queda como estaba
        try {
            val ana = join(1, "Ana")
            hub.updateChannel(3) { it.copy(locked = true) }
            val session = MusicianSession(scope, SilentReceiver, id(2))
            fun ui() = session.ui.value
            session.connect(ServerAddress("127.0.0.1", port), "Beto")
            until("conectar") { ui().status == LinkStatus.Connected }
            hub.setHelper(id(2), true)
            until("permiso") { ui().state.helper }

            // Más cambios de los que caben en una petición, mitad propios y mitad ajenos, en orden.
            repeat(8) { session.edit(MixEdit.level(it, 0.3f)) }
            session.assist(ui().state.idOf("Ana"))
            until("mezcla de Ana en pantalla") { ui().state.personName == "Ana" }
            repeat(MAX_EDITS + 40) { session.edit(MixEdit.assign(it % 8, it % 3)) }
            session.edit(MixEdit.level(3, 0.45f))
            assertEquals(0.45f, ui().mix.sends[3].level, "lo fijo no lo está para quien ayuda")
            until("todo llegó") { mixOf(1).sends[3].level == 0.45f }
            assertEquals(ui().mix.layout, mixOf(1).layout)
            assertTrue((0..7).all { mixOf(2).sends[it].level == if (it == 3) 0.6f else 0.3f }, "lo suyo no se mezcló con lo de Ana")
            assertNull(mixOf(2).layout)

            // Se vence su sesión: vuelve a entrar solo y sigue con la misma mezcla.
            val token = engine.tokens[hub.state.value.seatOf(id(2))]!!
            ControlClient("127.0.0.1", port).apply { this.token = token.toULong().toString(16).padStart(16, '0') }.leave()
            until("seguir ayudando") { hub.state.value.sessions[id(2)]?.helping == id(1) && ui().state.personName == "Ana" }

            hub.setHelper(id(2), false)
            until("volver a la suya") { ui().state.person.isEmpty() && ui().mix.sends[0].level == 0.3f }
            session.edit(MixEdit.level(1, 0.81f))
            until("sigue moviendo la suya") { mixOf(2).sends[1].level == 0.81f }
            assertEquals("", ana.state(0).helpedBy)

            session.changeProfile(LatencyProfile.Safe)
            until("la PC lo sabe") { hub.state.value.sessions[id(2)]?.latency == LatencyProfile.Safe }
            hub.setLatency(id(2), LatencyProfile.Balanced)
            until("el teléfono obedece") { session.profile.value == LatencyProfile.Balanced }
            session.disconnect()
        } finally {
            LocalStore.put("profile", saved ?: LatencyProfile.Balanced.name)
        }
    }

    @Test
    fun elSemaforoDistingueLaRedDelEquipoYElInformeQuedaEnUnArchivo() {
        join(1, "Ana")
        join(2, "Beto")
        val a = hub.state.value.seatOf(id(1))
        val b = hub.state.value.seatOf(id(2))
        for (second in 0..20) {
            engine.links[a] = MusicianLink(true, framesPlayed = second * 400L, dropouts = second.toLong(), deviceGlitches = 0)
            engine.links[b] = MusicianLink(true, framesPlayed = second * 400L, deviceGlitches = second.toLong())
            clock.addAndGet(1000)
            hub.tick()
        }
        val ana = hub.health(id(1))!!
        val beto = hub.health(id(2))!!
        assertEquals(LinkLevel.Bad to LinkLevel.Good, ana.network to ana.device)
        assertEquals(LinkLevel.Good to LinkLevel.Bad, beto.network to beto.device)
        val file = Path.of(hub.saveLinkReport().getOrThrow())
        try {
            val text = file.readText()
            assertTrue("Ana" in text && "Beto" in text && "no cumplida" in text, text)
        } finally {
            file.toFile().delete()
        }
    }
}
