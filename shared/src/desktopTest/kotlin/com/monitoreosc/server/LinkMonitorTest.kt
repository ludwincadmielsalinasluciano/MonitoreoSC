package com.monitoreosc.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkMonitorTest {
    private var now = 50_000L
    private val monitor = LinkMonitor { now }
    private var link = MusicianLink(true, framesPlayed = 1000, deviceGlitches = 0, jitterMs = 2.0)

    /** Pasan segundos; en cada uno el teléfono acumula lo que se indique. */
    private fun pass(seconds: Int, cuts: Long = 0, glitches: Long = 0, lost: Long = 0, connected: Boolean = true) = repeat(seconds) {
        now += 1000
        link = link.copy(
            connected = connected, framesPlayed = link.framesPlayed + 400, dropouts = link.dropouts + cuts, framesLost = link.framesLost + lost,
            deviceGlitches = if (link.deviceGlitches < 0) -1 else link.deviceGlitches + glitches,
        )
        monitor.sample("ana", link)
    }

    private val health get() = monitor.health("ana")!!

    @Test
    fun unCorteSueltoAvisaYVariosSeguidosSonRojo() {
        pass(20)
        assertEquals(LinkLevel.Good, health.worst)
        pass(1, cuts = 1)
        assertEquals(LinkLevel.Fair, health.network)
        assertEquals(LinkLevel.Good, health.device)
        pass(2, cuts = 1)
        assertEquals(LinkLevel.Bad, health.network)
        pass(10)
        assertEquals(LinkLevel.Fair, health.network, "sigue a la vista un rato, para que dé tiempo de verlo")
        pass(30)
        assertEquals(LinkLevel.Good, health.network)
    }

    @Test
    fun losTropiezosDelEquipoNoSeCulpanALaRed() {
        pass(5)
        pass(3, glitches = 1)
        assertEquals(LinkLevel.Good, health.network)
        assertEquals(LinkLevel.Bad, health.device)
        assertEquals(LinkLevel.Bad, health.worst)
    }

    @Test
    fun siElEquipoNoInformaNoSeInventaQueEstaBien() {
        link = link.copy(deviceGlitches = -1)
        pass(20)
        assertNull(health.device)
        assertNull(monitor.totals().getValue("ana").glitches)
    }

    @Test
    fun loQueYaTraiaAcumuladoYUnReinicioDeLaAppNoCuentanComoCortes() {
        link = link.copy(dropouts = 500, framesLost = 9000, deviceGlitches = 70)
        pass(3)
        assertEquals(0, monitor.totals().getValue("ana").cuts)
        link = MusicianLink(true, framesPlayed = 0, dropouts = 2, deviceGlitches = 0)
        pass(3)
        assertEquals(0, monitor.totals().getValue("ana").cuts)
        assertEquals(LinkLevel.Good, health.worst)
        pass(1, cuts = 1)
        assertEquals(1, monitor.totals().getValue("ana").cuts)
    }

    @Test
    fun perderLaSenalEsRojoPeroNoHaberEntradoNo() {
        monitor.sample("ana", MusicianLink())
        assertNull(monitor.health("ana"), "todavía no ha sonado")
        pass(5)
        pass(2, connected = false)
        assertEquals(LinkLevel.Bad, health.network)
        assertNotNull(health.samples.lastOrNull { !it.connected })
        assertEquals(2000, monitor.totals().getValue("ana").lostSignalMs)
        assertTrue(health.live)
        now += 10_000
        assertFalse(health.live, "ya se fue")
    }

    @Test
    fun elHistorialNoCreceSinFin() {
        pass(1000)
        assertTrue(health.samples.size in 300..301, "${health.samples.size}")
        assertEquals(999_000, monitor.totals().getValue("ana").listenedMs)
        monitor.forget("ana")
        assertNull(monitor.health("ana"))
    }

    @Test
    fun elInformeDiceSiSeCumplioLaMeta() {
        val hour = LinkTotals(listenedMs = 61 * 60_000L, cuts = 3, framesPlayed = 99_900, framesLost = 100)
        assertEquals("cumplida", LinkReport.goal(hour))
        assertEquals("no cumplida", LinkReport.goal(hour.copy(cuts = 4)))
        assertEquals("no cumplida, perdió la señal", LinkReport.goal(hour.copy(lostSignalMs = 1000)))
        assertEquals("va bien, faltan 30 min", LinkReport.goal(hour.copy(listenedMs = 30 * 60_000L)))
        val text = LinkReport.text("Iglesia", listOf("Ana" to hour), ServerStats())
        assertTrue("Ana" in text && "3 cortes" in text && "0.100 %" in text && "no los informa" in text, text)
        assertTrue("Todavía no ha escuchado nadie" in LinkReport.text("Iglesia", emptyList(), ServerStats()))
    }
}
