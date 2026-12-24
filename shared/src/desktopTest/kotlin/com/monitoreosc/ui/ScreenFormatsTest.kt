package com.monitoreosc.ui

import androidx.compose.ui.geometry.Offset
import com.monitoreosc.model.MixEdit
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.ServerAddress
import kotlin.test.Test

private class Format(val name: String, val width: Int, val height: Int, val density: Float = 1f)

/** Las mismas pantallas en las formas de ventana que se usan de verdad. */
class ScreenFormatsTest {
    private val pc = listOf(
        // Portátil 16:10 de 1920 × 1200 al 125 %, con la ventana maximizada.
        Format("portatil", 1920, 1100, 1.25f),
        Format("monitor", 1920, 1000), Format("minima", 1000, 640), Format("chica", 800, 540), Format("gigante", 3840, 2060), Format("vertical", 1080, 1840),
    )

    @Test
    fun lasPantallasDeLaPcLlenanCualquierVentana() = ScreenBand().use { band ->
        with(band.hub) {
            // Un ejemplo de cada estado de un canal: normal, silenciado, solo, y los ocho grupos.
            (3..8).forEach { g -> updateChannel(g + 2) { it.copy(group = g) } }
            listOf("Guitarras", "Bajo", "Teclas", "Aire", "Click", "Pistas").forEachIndexed { i, name -> setGroupName(i + 2, name) }
            editMix("pantalla-0-musico", MixEdit.solo(11, true)); editMix("pantalla-0-musico", MixEdit.solo(12, true))
        }
        for (f in pc) for (s in listOf(ServerSection.Stage, ServerSection.Channels, ServerSection.Band, ServerSection.Effects)) {
            shot("formato-${f.name}-${s.name.lowercase()}", f.width, f.height, f.density) { ServerApp(band.server, s) }
        }
    }

}

/** La app del músico en las formas de teléfono y de tableta. */
class PhoneFormatsTest {
    @Test
    fun laAppDelMusicoLlenaCualquierTelefono() = ScreenBand().use { band ->
        val phones = listOf(Format("telefono", 1080, 2340, 2.75f), Format("telefono-chico", 720, 1280, 2f), Format("acostado", 2340, 1080, 2.75f), Format("tableta", 1600, 2560, 2f))
        for (f in phones) shot("formato-${f.name}-entrar", f.width, f.height, f.density) { MusicianApp() }
        band.session.connect(ServerAddress("127.0.0.1", band.port, "4821"), "Dani", audio = false)
        until("entrar") { band.session.ui.value.status == LinkStatus.Connected }
        band.session.edit(MixEdit.mute(2, true)); band.session.edit(MixEdit.level(6, 0.8f)); band.session.edit(MixEdit.solo(11, true))
        for (f in phones) {
            shot("formato-${f.name}-mezcla", f.width, f.height, f.density) { MusicianApp() }
            val bottom = f.height / f.density - 26f
            // Acostado, las pestañas ocupan la mitad derecha del renglón.
            val wide = f.width / f.density
            val sound = if (f.width > f.height) wide * (0.5f + 1.5f / 8) else wide * 1.5f / 4
            shot("formato-${f.name}-sonido", f.width, f.height, f.density, listOf(Offset(sound, bottom))) { MusicianApp() }
        }
    }
}
