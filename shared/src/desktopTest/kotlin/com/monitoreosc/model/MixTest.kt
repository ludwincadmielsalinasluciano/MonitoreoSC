package com.monitoreosc.model

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MixTest {
    private fun near(expected: Float, actual: Float, tolerance: Float = 0.001f) =
        assertTrue(abs(expected - actual) <= tolerance, "esperado $expected, fue $actual")

    @Test
    fun laCurvaDelFaderEsContinuaYSilenciaEnCero() {
        near(0f, Fader.toDb(0.75f))
        near(10f, Fader.toDb(1f))
        for (edge in listOf(0.5f, 0.25f, 0.0625f)) near(Fader.toDb(edge - 0.0001f), Fader.toDb(edge), 0.1f)
        assertEquals(0f, Fader.toGain(0f))
        assertEquals("0 dB", Fader.label(0.75f))
        assertEquals("−∞", Fader.label(0f))
    }

    @Test
    fun losValoresAbsurdosNoLleganALaMezcla() {
        val mix = MixSettings()
            .apply(MixEdit.level(0, Float.NaN)).apply(MixEdit.level(1, 99f)).apply(MixEdit.pan(2, Float.NEGATIVE_INFINITY))
            .apply(MixEdit.level(500, 1f)).apply(MixEdit.level(-1, 1f)).apply(MixEdit("inventado", 3, level = 1f))
            .apply(MixEdit.master(MasterSettings(level = Float.NaN, limiterDb = 20f)))
        assertEquals(0.6f, mix.sends[0].level)
        assertEquals(1f, mix.sends[1].level)
        assertEquals(0f, mix.sends[2].pan)
        assertEquals(0.6f, mix.sends[3].level)
        assertEquals(-1f, mix.master.limiterDb, "el limitador de oído no se puede subir a 0 dB")
    }

    @Test
    fun losCanalesBloqueadosSoloLosMueveElTecnico() {
        val locked = setOf(4)
        val start = MixSettings().apply(MixEdit.level(4, 0.9f))
        assertEquals(start, start.apply(MixEdit.level(4, 0.1f), locked))
        assertEquals(start, start.apply(MixEdit.strip(4, StripSettings(compOn = true)), locked))
        assertEquals(0.9f, start.apply(MixEdit(MixEdit.RESET), locked).sends[4].level)
        assertEquals(0.1f, start.apply(MixEdit.level(4, 0.1f)).sends[4].level)
    }

    @Test
    fun losParesEncadenadosSeReconocenBien() {
        val c = List(6) { ChannelSettings(stereo = it in 0..2) } // 1+2, 3+4; el "stereo" del 2 no cuenta
        assertEquals(listOf(false, true, false, true, false, false), c.indices.map { c.isStereoRight(it) })
        assertTrue(!List(32) { ChannelSettings(stereo = it == 31) }.isStereoRight(31))
    }

    @Test
    fun unParEstereoUsaBalanceYUnGrupoMultiplica() {
        val channels = List(MAX_CHANNELS) {
            when (it) { 0 -> ChannelSettings(stereo = true, group = 1); 2 -> ChannelSettings(group = 1); else -> ChannelSettings() }
        }
        val mix = MixSettings().apply(MixEdit.level(0, 0.75f)).apply(MixEdit.pan(0, 0.5f))
            .apply(MixEdit.level(2, 0.75f)).apply(MixEdit(MixEdit.GROUP, 0, level = 0.5f))
        val s = compileSends(channels, mix, 32)
        val group = Fader.toGain(0.5f)
        near(group * 0.5f, s.gains[0]); near(group, s.gains[1])
        assertEquals(-1f, s.pans[0]); assertEquals(1f, s.pans[1])
        near(group, s.gains[2])
        val muted = compileSends(channels, mix.apply(MixEdit(MixEdit.GROUP, 0, mute = true)), 32)
        assertEquals(listOf(1, 1, 1, 0), muted.flags.take(4))
    }

    @Test
    fun unSoloEnUnCanalOcultoNoDejaTodoEnSilencio() {
        val channels = List(MAX_CHANNELS) { ChannelSettings(hidden = it == 3) }
        val mix = MixSettings().apply(MixEdit.solo(3, true)).apply(MixEdit.solo(20, true))
        assertTrue(compileSends(channels, mix, 8).flags.none { it and CompiledSends.SOLO != 0 })
    }

    @Test
    fun losCambiosSeJuntanSinPerderCampos() {
        val e = MixEdit.level(3, 0.2f).mergedWith(MixEdit.mute(3, true)).mergedWith(MixEdit.level(3, 0.4f))
        assertEquals(0.4f, e.level); assertEquals(true, e.mute); assertNull(e.pan)
    }

    @Test
    fun losPresetsYaEstanDentroDeLosLimites() {
        STRIP_PRESETS.forEach { assertEquals(it.settings, it.settings.sanitized(), it.name) }
        assertEquals(21, StripSettings().toFloatArray().size)
        assertEquals(9, MasterSettings().toFloatArray().size)
        assertEquals(6, FxSettings().toFloatArray().size)
        assertNotNull(ProtocolJson.encodeToString(MixEdit.serializer(), MixEdit.strip(1, null)))
    }
}
