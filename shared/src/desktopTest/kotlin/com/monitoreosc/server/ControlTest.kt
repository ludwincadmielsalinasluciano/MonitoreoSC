package com.monitoreosc.server

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.EditRequest
import com.monitoreosc.model.Fader
import com.monitoreosc.model.HelloRequest
import com.monitoreosc.model.MixEdit
import com.monitoreosc.model.StripSettings
import com.monitoreosc.musician.AudioReceiver
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.MusicianSession
import com.monitoreosc.musician.MusicianUi
import com.monitoreosc.musician.ServerAddress
import com.monitoreosc.net.ControlClient
import com.monitoreosc.net.ControlException
import com.monitoreosc.net.DiscoveryClient
import com.monitoreosc.net.DiscoveryResponder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlTest {
    private val dir: Path = createTempDirectory("msc-prueba")
    private val engine = FakeEngine()
    private val clock = AtomicInteger(1_000_000)
    private var hub = newHub()
    private var server = ControlServer(hub, pollMs = 1500)
    private val port = server.start(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun newHub(e: ServerEngine = engine) = MonitorHub(e, ShowStore(dir), { clock.get().toLong() }, saveDelayMs = 20)
    private fun client() = ControlClient("127.0.0.1", port)
    private fun id(n: Int) = "musico-numero-$n"
    private fun join(n: Int, name: String = "Músico $n", pin: String = "", audio: Boolean = true) =
        client().also { it.hello(HelloRequest(id(n), name, pin, audio)) }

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
    fun unMusicoSoloMueveSuPropiaMezcla() {
        hub.start()
        val ana = join(1)
        val beto = join(2)
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.2f), MixEdit.strip(1, StripSettings(compOn = true)))))
        assertEquals(0.2f, ana.state(0).mix.sends[0].level)
        assertEquals(0.6f, beto.state(0).mix.sends[0].level)
        val slotAna = hub.state.value.seatOf(id(1))
        assertEquals(Fader.toGain(0.2f), engine.sends[slotAna]!!.gains[0])
        assertTrue(engine.custom[slotAna to 1]!!.compOn)
        assertEquals(ana.token.toULong(16).toLong(), engine.tokens[slotAna])
        assertEquals(8, ana.state(0).channels.size)
    }

    @Test
    fun sinTokenNoSePuedeHacerNada() {
        val stranger = client()
        for (call in listOf<() -> Any>({ stranger.state(0) }, { stranger.meters() }, { stranger.edit(EditRequest(0, emptyList())) })) {
            assertEquals(401, assertFailsWith<ControlException> { call() }.status)
        }
        stranger.token = "0000000000000000"
        assertEquals(401, assertFailsWith<ControlException> { stranger.state(0) }.status)
    }

    @Test
    fun elPinSeExigeYFrenaLosIntentos() {
        hub.updateSettings { it.copy(pin = "4821") }
        assertEquals("pin", assertFailsWith<ControlException> { join(1) }.code)
        repeat(MonitorHub.MAX_PIN_FAILURES) {
            assertEquals(403, assertFailsWith<ControlException> { join(1, pin = "0000") }.status)
        }
        assertEquals(429, assertFailsWith<ControlException> { join(1, pin = "4821") }.status)
        clock.addAndGet(61_000)
        assertNotNull(join(1, pin = "4821").token)
    }

    @Test
    fun losCambiosDelTecnicoLleganAlInstanteYLosPropiosNoDespiertanLaConsulta() {
        val ana = join(1)
        val rev = ana.state(0).rev
        var state: com.monitoreosc.model.MusicianState? = null
        var elapsed = 0L
        val waiter = thread {
            val t = System.nanoTime()
            state = ana.state(rev)
            elapsed = (System.nanoTime() - t) / 1_000_000
        }
        Thread.sleep(200)
        val own = ana.edit(EditRequest(rev, listOf(MixEdit.level(2, 0.3f))))
        assertTrue(own.rev > rev, "sin cambios ajenos, el músico queda al día")
        Thread.sleep(200)
        assertTrue(waiter.isAlive, "un cambio propio no debe despertar la consulta")
        hub.editMix(id(1), MixEdit.level(5, 0.9f))
        waiter.join(1000)
        assertEquals(0.9f, state!!.mix.sends[5].level)
        assertEquals(0.3f, state.mix.sends[2].level)
        assertTrue(elapsed in 380..900, "tardó $elapsed ms")

        // Si el técnico movió algo que el músico no ha visto, su propio cambio no lo da por visto.
        hub.editMix(id(1), MixEdit.level(6, 0.1f))
        val mixed = ana.edit(EditRequest(state.rev, listOf(MixEdit.level(7, 0.8f))))
        assertEquals(state.rev, mixed.rev)
        assertTrue(mixed.applied > mixed.rev)
        assertEquals(0.1f, ana.state(mixed.rev).mix.sends[6].level)
    }

    @Test
    fun losNombresParesYBloqueosLleganAlMusico() {
        hub.start()
        val ana = join(1)
        hub.updateChannel(0) { it.copy(name = "Teclado", stereo = true) }
        hub.updateChannel(3) { it.copy(name = "Clic", locked = true) }
        hub.updateChannel(4) { it.copy(hidden = true) }
        val s = ana.state(0)
        assertEquals(listOf(0, 2, 3, 5, 6, 7), s.channels.map { it.index })
        assertEquals("Teclado", s.channels[0].name)
        assertEquals("Entrada 3", s.channels[1].name)
        ana.edit(EditRequest(s.rev, listOf(MixEdit.level(3, 0.05f))))
        assertEquals(0.6f, ana.state(0).mix.sends[3].level, "el canal bloqueado no se mueve")
    }

    @Test
    fun sePuedenGuardarYRecuperarMezclasPropias() {
        val ana = join(1)
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.11f))))
        ana.bank(BankRequest(BankRequest.SAVE, "Domingo"))
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.99f))))
        ana.bank(BankRequest(BankRequest.LOAD, "Domingo"))
        val s = ana.state(0)
        assertEquals(0.11f, s.mix.sends[0].level)
        assertEquals(listOf("Domingo"), s.banks)
        repeat(MonitorHub.MAX_BANKS - 1) { ana.bank(BankRequest(BankRequest.SAVE, "Otra $it")) }
        assertEquals(409, assertFailsWith<ControlException> { ana.bank(BankRequest(BankRequest.SAVE, "Una más")) }.status)
        assertEquals(404, assertFailsWith<ControlException> { ana.bank(BankRequest(BankRequest.LOAD, "Nada")) }.status)
    }

    @Test
    fun conDieciseisMusicosSoloEntraOtroSiAlguienSeFue() {
        repeat(16) { join(it) }
        assertEquals(503, assertFailsWith<ControlException> { join(99) }.status)
        assertTrue(hub.state.value.show.musicians.none { it.id == id(99) }, "un rechazo no deja rastro")
        val slot3 = hub.state.value.seatOf(id(3))
        repeat(16) { if (it != slot3) engine.linked += it }
        clock.addAndGet(20_000)
        join(99)
        assertEquals(slot3, hub.state.value.seatOf(id(99)))
        // Quien perdió el lugar conserva su mezcla y puede volver cuando haya sitio.
        assertTrue(hub.state.value.show.musicians.any { it.id == id(3) })
    }

    @Test
    fun laMezclaSobreviveAReiniciarElServidor() {
        hub.start()
        hub.updateChannel(1) { it.copy(name = "Bajo", trimDb = 3f) }
        val ana = join(1, "Ana")
        ana.edit(EditRequest(0, listOf(MixEdit.level(1, 0.42f))))
        hub.close()
        val engine2 = FakeEngine()
        val hub2 = newHub(engine2)
        val server2 = ControlServer(hub2, 500)
        val port2 = server2.start(0)
        try {
            val again = ControlClient("127.0.0.1", port2)
            again.hello(HelloRequest(id(1), "Ana"))
            val s = again.state(0)
            assertEquals(0.42f, s.mix.sends[1].level)
            assertEquals("Bajo", s.channels[1].name)
            assertEquals(8, s.channels.size, "sin arrancar, recuerda los canales de la última vez")
        } finally {
            server2.stop()
            hub2.close()
        }
    }

    @Test
    fun unNombreRepetidoEmpiezaConUnaCopiaSinTocarElOriginal() {
        val ana = join(1, "Ana")
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.22f))))
        val other = join(2, "ana")
        assertEquals(0.22f, other.state(0).mix.sends[0].level)
        other.edit(EditRequest(0, listOf(MixEdit.level(0, 0.9f))))
        assertEquals(0.22f, ana.state(0).mix.sends[0].level)
        assertEquals(setOf("Ana", "ana 2"), hub.state.value.show.musicians.map { it.name }.toSet())
    }

    @Test
    fun elModoCableReservaLaMezclaAntesDeQueLlegueElMusico() {
        val reserved = hub.addMusician("Baterista")
        hub.setCablePair(reserved, 2)
        val slot = hub.state.value.seatOf(reserved)
        assertEquals(slot, engine.cable[1])
        hub.editMix(reserved, MixEdit.level(0, 0.33f))
        val phone = join(7, "baterista", audio = false)
        assertEquals(slot, hub.state.value.seatOf(id(7)))
        assertEquals(slot, engine.cable[1])
        assertEquals(0L, engine.tokens[slot], "quien solo controla no recibe audio por la red")
        val s = phone.state(0)
        assertEquals(2, s.cablePair)
        assertEquals(0.33f, s.mix.sends[0].level)
        phone.leave()
        assertEquals(slot, engine.cable[1], "la salida física sigue sonando aunque cierre la app")
        assertEquals(slot, hub.state.value.seatOf(id(7)))
    }

    @Test
    fun cambiarDeTableroConservaALosConectadosYDejaRespaldo() {
        val ana = join(1, "Ana")
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.1f))))
        hub.updateChannel(0) { it.copy(name = "Voz") }
        hub.saveBoard("Domingo: mañana")
        ana.edit(EditRequest(0, listOf(MixEdit.level(0, 0.9f))))
        hub.updateChannel(0) { it.copy(name = "Otra cosa") }
        val beto = join(2, "Beto")
        assertTrue(hub.loadBoard("Domingo- mañana"))
        assertEquals("Voz", ana.state(0).channels[0].name)
        assertEquals(0.1f, ana.state(0).mix.sends[0].level)
        assertEquals("Beto", hub.state.value.show.musicians.first { it.id == id(2) }.name)
        assertNotNull(beto.state(0))

        val store = ShowStore(dir)
        assertEquals(1, store.versions(ShowStore.BACKUP_NAME).size)
        hub.saveBoard("Domingo: mañana")
        assertEquals(1, store.versions("Domingo- mañana").size)
        hub.deleteBoard("Domingo- mañana")
        assertTrue(hub.state.value.boards.isEmpty())
        assertTrue("Domingo- mañana" in store.deletedShows())
        assertTrue(hub.loadVersion("Domingo- mañana", store.versions("Domingo- mañana").first()))
    }

    @Test
    fun unArchivoDanadoSeApartaEnVezDePerderse() {
        val other = createTempDirectory("msc-danado")
        try {
            other.resolve("actual.json").writeText("{ esto no es json")
            assertEquals(32, ShowStore(other).loadCurrent().channels.size)
            assertTrue(other.resolve("actual.json.danado").exists())
        } finally {
            other.toFile().deleteRecursively()
        }
    }

    @Test
    fun dosCopiasNoPuedenUsarLaMismaCarpeta() {
        assertTrue(ShowStore(dir).claim())
        assertFalse(ShowStore(dir).claim())
    }

    @Test
    fun siElPuertoDeAudioEstaOcupadoUsaElSiguiente() {
        engine.startCodes += listOf(-11, -11, 0)
        assertTrue(hub.start())
        assertEquals(listOf(9940, 9941, 9942), engine.starts.map { it.port })
        val hello = client().hello(HelloRequest(id(1), "Ana"))
        assertEquals(9942, hello.udpPort)
    }

    @Test
    fun siLaInterfazAsioSeCaeLaVuelveAAbrir() {
        hub.updateSettings { it.copy(source = SourceKind.Asio) }
        assertTrue(hub.start())
        engine.sourceConnected = false
        engine.startCodes += -10
        clock.addAndGet(5000)
        hub.tick()
        assertEquals(RunState.Recovering, hub.state.value.run)
        clock.addAndGet(5000)
        hub.tick()
        assertEquals(RunState.Running, hub.state.value.run)
    }

    @Test
    fun laPuertaHttpRechazaLoQueNoEsUnaAppDelMusico() {
        fun raw(path: String, method: String = "GET", type: String? = null, body: ByteArray? = null): HttpURLConnection =
            (URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = method
                type?.let { setRequestProperty("Content-Type", it) }
                if (body != null) { doOutput = true; outputStream.use { it.write(body) } }
            }
        assertEquals(415, raw("/api/hello", "POST", "text/plain", "{}".toByteArray()).responseCode)
        assertEquals(400, raw("/api/hello", "POST", "application/json", "{mal".toByteArray()).responseCode)
        assertEquals(413, raw("/api/hello", "POST", "application/json", ByteArray(70_000) { 32 }).responseCode)
        assertEquals(404, raw("/../actual.json").responseCode)
        // El logo que muestran la pestaña del navegador y el acceso directo del teléfono.
        for (icon in listOf("/favicon.ico" to "image/x-icon", "/icono.png" to "image/png")) raw(icon.first).run {
            assertEquals(200, responseCode)
            assertEquals(icon.second, contentType)
            assertTrue(inputStream.use { it.readBytes() }.size > 1000)
        }
        assertNull(raw("/api/state").apply { responseCode }.getHeaderField("Access-Control-Allow-Origin"))
        Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write("GET / HTTP/1.1\r\nHost: pagina-ajena.example\r\n\r\n".toByteArray())
            assertTrue(s.getInputStream().bufferedReader().readLine().contains(" 403 "))
        }
        assertTrue(ControlServer.hostAllowed("192.168.0.65:9942"))
        assertFalse(ControlServer.hostAllowed("192.168.0.65.example.com:9942"))
    }

    private class FakeReceiver : AudioReceiver {
        val starts = mutableListOf<Long>()
        override fun start(ip: String, port: Int, token: Long, profile: LatencyProfile): Int { starts += token; return 0 }
        override fun stop() = Unit
    }

    @Test
    fun laSesionDelMusicoSincronizaYVuelveAEntrarSola() {
        val receiver = FakeReceiver()
        val session = MusicianSession(scope, receiver, id(1))
        fun ui(): MusicianUi = session.ui.value
        session.connect(ServerAddress("127.0.0.1", port), "Ana")
        until("conectar") { ui().status == LinkStatus.Connected }
        // Ráfaga de movimientos de fader: gana el último y no se pierde ninguno de otro canal.
        repeat(200) { session.edit(MixEdit.level(it % 8, it / 200f)) }
        until("ráfaga en el servidor") { (0..7).all { ch -> hub.state.value.show.musicians.single().mix.sends[ch].level == (192 + ch) / 200f } }
        hub.editMix(id(1), MixEdit.mute(2, true))
        until("cambio del técnico") { ui().mix.sends[2].mute }
        assertEquals(194 / 200f, ui().mix.sends[2].level)
        // Un reinicio seguido de otro cambio debe respetar el orden.
        session.edit(MixEdit(MixEdit.RESET)); session.edit(MixEdit.level(1, 0.5f))
        until("reinicio ordenado") { hub.state.value.show.musicians.single().mix.sends.let { !it[2].mute && it[1].level == 0.5f && it[3].level == 0.6f } }

        // La sesión se vence en el servidor: la app vuelve a entrar sola con otro token.
        client().apply { token = receiver.starts[0].toULong().toString(16).padStart(16, '0') }.leave()
        until("volver a entrar") { receiver.starts.size == 2 && ui().status == LinkStatus.Connected }
        assertNotEquals(receiver.starts[0], receiver.starts[1])

        // Se cae el control pero no el audio: no se reinicia el receptor.
        server.stop()
        until("avisar del corte") { ui().status == LinkStatus.Reconnecting }
        session.edit(MixEdit.level(4, 0.77f))
        server = ControlServer(hub, 1500).also { it.start(port) }
        until("recuperar el control", 8000) { ui().status == LinkStatus.Connected }
        until("cambio hecho sin red") { hub.state.value.show.musicians.single().mix.sends[4].level == 0.77f }
        assertEquals(2, receiver.starts.size)
        session.disconnect()
        until("liberar el lugar") { hub.state.value.seats.all { it == null } }
    }

    @Test
    fun aQuienSacaElTecnicoSeQuedaFueraHastaQueQuieraVolver() {
        val receiver = FakeReceiver()
        val session = MusicianSession(scope, receiver, id(1))
        fun ui(): MusicianUi = session.ui.value
        session.connect(ServerAddress("127.0.0.1", port), "Ana")
        until("conectar") { ui().status == LinkStatus.Connected }
        session.edit(MixEdit.level(2, 0.33f))
        until("cambio en el servidor") { hub.state.value.show.musicians.single().mix.sends[2].level == 0.33f }

        hub.kick(id(1))
        until("salir") { ui().status == LinkStatus.Rejected }
        assertTrue("El técnico te desconectó" in ui().message, ui().message)
        Thread.sleep(1200) // antes volvía a los 0.25 s
        assertEquals(LinkStatus.Rejected, ui().status)
        assertEquals(1, receiver.starts.size)
        assertTrue(hub.state.value.seats.all { it == null })

        // Si él quiere, vuelve, y su mezcla sigue ahí.
        session.connect(ServerAddress("127.0.0.1", port), "Ana")
        until("volver a mano") { ui().status == LinkStatus.Connected }
        assertEquals(0.33f, ui().mix.sends[2].level)

        // Borrarlo también lo saca: si no, reaparecería enseguida con una mezcla nueva.
        hub.removeMusician(id(1))
        until("salir al borrarlo") { ui().status == LinkStatus.Rejected }
        Thread.sleep(600)
        assertTrue(hub.state.value.show.musicians.isEmpty())
    }

    @Test
    fun aQuienSacaElTecnicoSeLeAvisaAunqueNoEstuvieraEsperando() {
        val ana = join(1)
        hub.kick(id(1))
        for (call in listOf<() -> Any>({ ana.state(0) }, { ana.meters() }, { ana.edit(EditRequest(0, emptyList())) })) {
            assertFailsWith<ControlException> { call() }.let { assertEquals(403 to "fuera", it.status to it.code) }
        }
        assertEquals(1, join(1).state(0).let { hub.state.value.show.musicians.size })
    }

    @Test
    fun elAvisoDeCorteSeQuitaEnCuantoVuelveLaRed() {
        val slow = ControlServer(hub, pollMs = 10_000) // la espera larga de verdad
        val slowPort = slow.start(0)
        val session = MusicianSession(scope, FakeReceiver(), id(1))
        session.connect(ServerAddress("127.0.0.1", slowPort), "Ana")
        until("conectar") { session.ui.value.status == LinkStatus.Connected }
        slow.stop()
        until("avisar del corte") { session.ui.value.status == LinkStatus.Reconnecting }
        val again = ControlServer(hub, pollMs = 10_000).also { it.start(slowPort) }
        try {
            until("quitar el aviso", 3000) { session.ui.value.let { it.status == LinkStatus.Connected && it.message.isEmpty() } }
        } finally {
            session.disconnect()
            again.stop()
        }
    }

    @Test
    fun elPinIncorrectoSeExplicaYNoSeReintentaSolo() {
        hub.updateSettings { it.copy(pin = "1234") }
        val session = MusicianSession(scope, FakeReceiver(), id(1))
        session.connect(ServerAddress("127.0.0.1", port, "9999"), "Ana")
        until("rechazo") { session.ui.value.status == LinkStatus.Rejected }
        assertEquals("El PIN no es correcto.", session.ui.value.message)
    }

    @Test
    fun elQrSeLeeYContieneLaDireccion() {
        val url = JoinCode.url("192.168.0.65", 9942, "4821")
        val m = JoinCode.matrix(url)
        val scale = 6
        val w = m.width * scale
        val pixels = IntArray(w * w) { if (m.get(it % w / scale, it / w / scale)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val text = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, w, pixels)))).text
        assertEquals("http://192.168.0.65:9942/#pin=4821", text)
        assertEquals(ServerAddress("192.168.0.65", 9942, "4821"), MusicianSession.parseAddress(text))
        assertEquals(ServerAddress("10.0.0.2", 9942), MusicianSession.parseAddress(" 10.0.0.2 "))
        assertEquals(ServerAddress("10.0.0.2", 9950, "77777"), MusicianSession.parseAddress("monitoreosc://join?host=10.0.0.2&port=9950&pin=77777"))
        assertNull(MusicianSession.parseAddress("10.0.0.2:abc"))
        assertNull(MusicianSession.parseAddress("una cosa rara"))
    }

    @Test
    fun elServidorSeEncuentraPorLaRed() {
        val responder = DiscoveryResponder(19941) { hub.discoveryReply() }
        assertTrue(responder.start())
        try {
            val found = DiscoveryClient.scan(600, 19941, listOf("127.0.0.1"))
            assertEquals(1, found.size)
            assertEquals(hub.state.value.settings.serverId, found[0].reply.id)
            assertEquals(port, found[0].reply.port)
        } finally {
            responder.stop()
        }
    }

    @Test
    fun elAnalisisDelWifiEntiendeWindowsEnEspanolYEnIngles() {
        val es = """
            SSID 1 : Vecino
                Tipo de red             : Infraestructura
                BSSID 1                 : aa:bb:cc:dd:ee:ff
                     Señal             : 88%
                     Tipo de radio         : 802.11ac
                     Banda               : 5 GHz
                     Canal            : 40
                     Velocidades básicas (Mbps) : 6 12 24
            SSID 2 : Iglesia
                BSSID 1                 : aa:bb:cc:dd:ee:00
                     Señal             : 99%
                     Canal            : 44
                BSSID 2                 : aa:bb:cc:dd:ee:01
                     Señal             : 70%
                     Canal            : 6
        """.trimIndent()
        val nets = WifiAnalyzer.parseNetworks(es)
        assertEquals(listOf(NearbyNetwork("Vecino", 88, 40, true), NearbyNetwork("Iglesia", 99, 44, true), NearbyNetwork("Iglesia", 70, 6, false)), nets)
        assertEquals(1, WifiAnalyzer.parseNetworks("SSID 1 : N\n BSSID 1 : a\n Signal : 50%\n Radio type : 802.11ax\n Channel : 149").size)
        val report = WifiAnalyzer.report(nets, "Iglesia", 44)
        assertEquals(149, report.best!!.channel)
        assertTrue("149" in report.advice)
        assertTrue("2.4" in WifiAnalyzer.report(nets, "Iglesia", 6).advice)
        assertEquals("Iglesia" to 44, WifiAnalyzer.parseInterface("    SSID                   : Iglesia\n    BSSID : x\n    Canal                : 44"))
    }

    @Test
    fun losNombresDeArchivoSonSeguros() {
        assertEquals("..-..-secreto", ShowStore.safeFileName("../../secreto"))
        assertEquals("_CON", ShowStore.safeFileName("CON"))
        val root = Files.createDirectories(dir.resolve("aparte"))
        val name = ShowStore(root).saveShow("..\\..\\fuera", Show())
        assertTrue(root.resolve("Tableros").resolve("$name.json").exists())
    }
}
