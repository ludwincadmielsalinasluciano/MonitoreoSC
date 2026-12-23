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

    /** Lo que de verdad suena por canal: ganancia y silencio. */
    private fun heard(mix: MixSettings, shared: GroupLayout) =
        compileSends(List(MAX_CHANNELS) { ChannelSettings(group = shared.groups[it]) }, mix, 32).let { s ->
            s.gains.toList() to s.flags.map { it and CompiledSends.MUTE }
        }

    private fun sameSound(before: Pair<List<Float>, List<Int>>, after: Pair<List<Float>, List<Int>>) {
        assertEquals(before.second, after.second, "silencios")
        before.first.zip(after.first).forEachIndexed { i, (a, b) -> assertTrue(abs(a - b) <= 0.002f * maxOf(1f, a), "canal $i: $a → $b") }
    }

    @Test
    fun elFaderYSuInversaCoinciden() {
        for (i in 0..100) near(i / 100f, Fader.fromGain(Fader.toGain(i / 100f)))
        assertEquals(1f, Fader.fromGain(50f), "lo que no cabe se queda en el tope")
        assertEquals(0f, Fader.fromGain(0f))
    }

    @Test
    fun reagruparNoCambiaLoQueSeOye() {
        val shared = GroupLayout(List(MAX_CHANNELS) { if (it < 4) 1 else 0 }, List(MAX_GROUPS) { "" })
        val start = MixSettings().apply(MixEdit(MixEdit.GROUP, 0, level = 0.6f)).apply(MixEdit(MixEdit.GROUP, 1, level = 0.7f))
            .apply(MixEdit.level(5, 0.4f))
        assertNull(start.layout)
        val moved = start.apply(MixEdit.assign(0, 2), shared = shared).apply(MixEdit.assign(1, 0), shared = shared).apply(MixEdit.assign(5, 1), shared = shared)
        assertEquals(listOf(2, 0, 1, 1, 0, 1), moved.layout!!.groups.take(6))
        sameSound(heard(start, shared), heard(moved, shared))
        // Volver a los grupos del técnico tampoco se oye.
        val back = moved.apply(MixEdit(MixEdit.TECH_GROUPS), shared = shared)
        assertNull(back.layout)
        sameSound(heard(start, shared), heard(back, shared))
    }

    @Test
    fun salirDeUnGrupoSilenciadoNoHaceSonarElCanal() {
        val shared = GroupLayout(List(MAX_CHANNELS) { if (it < 4) 1 else 0 })
        val start = MixSettings().apply(MixEdit(MixEdit.GROUP, 0, mute = true))
        assertTrue(start.apply(MixEdit.assign(0, 0), shared = shared).sends[0].mute)
        assertTrue(start.apply(MixEdit(MixEdit.TECH_GROUPS), shared = shared).sends.take(4).all { it.mute })
    }

    @Test
    fun copiarSoloLosGruposDejaIgualElSonidoYLosCanalesFijos() {
        val shared = GroupLayout(List(MAX_CHANNELS) { if (it < 4) 1 else 0 })
        val mine = MixSettings().apply(MixEdit(MixEdit.GROUP, 0, level = 0.5f)).apply(MixEdit.level(2, 0.7f)).apply(MixEdit.level(9, 0.3f))
        val theirs = GroupLayout(List(MAX_CHANNELS) { it % 3 }, List(MAX_GROUPS) { "G$it" })
        val copied = mine.withGroupsOf(theirs, setOf(2), shared)
        assertEquals(listOf(0, 1, 1, 0), copied.layout!!.groups.take(4), "el canal 3 está fijo y sigue en su grupo")
        assertEquals("G1", copied.layout!!.names[1])
        sameSound(heard(mine, shared), heard(copied, shared))
    }

    @Test
    fun unaMezclaCompletaRespetaLosCanalesFijos() {
        val shared = GroupLayout(List(MAX_CHANNELS) { if (it < 4) 1 else 0 })
        val mine = MixSettings().apply(MixEdit.level(2, 0.7f))
        val other = MixSettings().apply(MixEdit.level(2, 0.1f)).apply(MixEdit.level(3, 0.2f)).apply(MixEdit(MixEdit.GROUP, 0, level = 0.5f))
        val result = mine.replacedBy(other, setOf(2), shared)
        assertEquals(0.2f, result.sends[3].level)
        near(heard(mine, shared).first[2], heard(result, shared).first[2])
        assertEquals(other, mine.replacedBy(other, emptySet(), shared))
    }

    @Test
    fun losGruposPropiosSobrevivenAlReinicioYALosDatosRaros() {
        val mix = MixSettings().apply(MixEdit.groupName(3, "  Metales y muchas letras de más ")).apply(MixEdit.assign(1, 3)).apply(MixEdit(MixEdit.RESET))
        assertEquals(3, mix.layout!!.groups[1])
        assertEquals("Metales y muchas let", mix.layout!!.names[2])
        val start = MixSettings()
        assertEquals(start, start.apply(MixEdit.assign(4, 2), setOf(4)), "un canal fijo no cambia de grupo")
        assertEquals(start, start.apply(MixEdit(MixEdit.ASSIGN, 4)).apply(MixEdit.assign(99, 1)).apply(MixEdit.groupName(9, "x")).apply(MixEdit.groupName(0, "x")))
        assertEquals(8, start.apply(MixEdit.assign(4, 999)).layout!!.groups[4])
        val short = MixSettings(layout = GroupLayout(listOf(1, 55, -3), listOf("a"))).normalized()
        assertEquals(listOf(1, 8, 0, 0), short.layout!!.groups.take(4))
        assertEquals(MAX_CHANNELS to MAX_GROUPS, short.layout!!.groups.size to short.layout!!.names.size)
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
