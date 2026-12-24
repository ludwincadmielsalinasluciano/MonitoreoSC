package com.monitoreosc.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** La escala y el reparto de canales en las pantallas donde se usa la app. */
class ScreenFitTest {
    @Test
    fun laEscalaSigueALaVentana() {
        assertEquals(1f, stageScale(1536f, 890f), "portátil de 1920 × 1200 al 125 %")
        assertTrue(stageScale(1920f, 1010f) in 1.05f..1.25f, "monitor de 1920 × 1080 al 100 %")
        assertTrue(stageScale(3840f, 2060f) in 2f..2.4f, "4K sin escala de Windows")
        assertTrue(stageScale(800f, 540f) in 0.70f..0.80f, "la ventana más chica")
        // Al encoger, el programa sigue teniendo al menos el espacio para el que se diseñó.
        for ((w, h) in listOf(800f to 540f, 1000f to 640f, 1080f to 1840f)) {
            val s = stageScale(w, h)
            assertTrue(w / s >= 1100f && h / s >= 670f, "$w × $h a $s")
        }
        assertEquals(1f, handScale(393f, 852f)); assertEquals(1f, handScale(852f, 393f))
        assertTrue(handScale(800f, 1280f) > 1.1f, "una tableta crece")
    }

    @Test
    fun losCanalesLlenanLaListaSinEncimarse() {
        for (width in listOf(340f, 393f, 620f, 830f, 1200f, 1900f)) for (height in listOf(180f, 420f, 640f, 900f, 1500f)) for (count in 1..32) {
            val fit = fitChannels(width, height, count)
            assertTrue(fit.rowHeight in 44f..84f, "fila de ${fit.rowHeight}")
            val column = (width - COLUMN_GAP * (fit.columns - 1)) / fit.columns
            assertTrue(fit.columns == 1 || column >= 330f, "columna de $column")
            val rows = (count + fit.columns - 1) / fit.columns
            val used = rows * fit.rowHeight + (rows - 1) * ROW_GAP
            // O todos se ven a la vez, o se desliza con filas normales.
            assertTrue(used <= height || fit.rowHeight == 44f, "$count canales en $width × $height")
        }
    }

    @Test
    fun losOchoGruposSeDistinguenYSeLeen() {
        val groups = (1..8).map(Msc::group)
        assertEquals(8, groups.toSet().size)
        for (g in groups) {
            assertTrue(contrast(StagePalette.inkOn(g), g) >= 4f, "letra sobre $g")
            for (state in listOf(Msc.touch, Msc.signal, Msc.next, Msc.solo, Msc.alert)) assertTrue(distance(g, state) > 0.2f, "$g se confunde con $state")
        }
        for (i in groups.indices) for (j in 0 until i) assertTrue(distance(groups[i], groups[j]) > 0.2f, "grupos ${j + 1} y ${i + 1}")
    }

    private fun contrast(a: Color, b: Color): Float {
        val (x, y) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (x + 0.05f) / (y + 0.05f)
    }

    private fun distance(a: Color, b: Color): Float =
        kotlin.math.sqrt((a.red - b.red).let { it * it } + (a.green - b.green).let { it * it } + (a.blue - b.blue).let { it * it })
}
