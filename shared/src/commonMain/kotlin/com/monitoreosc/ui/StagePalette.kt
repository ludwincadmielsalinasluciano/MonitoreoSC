package com.monitoreosc.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * Paleta de escenario de la casa, común a todas nuestras apps. No depende de nada de SecuenciasSC:
 * para otra app basta con copiar este archivo (o sus valores hexadecimales).
 *
 * Los colores se nombran por lo que significan, no por su tono, y cada uno significa una sola cosa:
 * verde = suena, cian = elegido/encendido, ámbar = lo que sigue, magenta = click y guía, amarillo =
 * solo, rojo = alerta o paro. Lo apagado no lleva color.
 */
object StagePalette {
    // ---- Superficies: cerca del negro para ganar contraste con luces de escenario
    val Canvas = Color(0xFF0B0D10)
    val Panel = Color(0xFF161920)
    val PanelRaised = Color(0xFF1B1F28)
    val Control = Color(0xFF222732)
    val ControlHover = Color(0xFF2D3442)
    /** Borde de todo lo que se puede tocar: dice dónde empieza y termina cada botón. */
    val ControlBorder = Color(0xFF3A4152)
    val Hairline = Color(0xFF262C38)
    /** Fondo hundido de lecturas y campos. */
    val Well = Color(0xFF07090C)
    val MeterBlack = Color(0xFF000000)

    // ---- Texto
    /** Canción actual, BPM y contador de compases. */
    val TextCritical = Color(0xFFFFFFFF)
    /** Pistas y controles. */
    val Text = Color(0xFFE2E8F0)
    /** Siguiente canción, notas, datos de apoyo. */
    val TextSecondary = Color(0xFF94A3B8)

    // ---- Estados (como los LED de un controlador)
    val Playing = Color(0xFF00E676)
    val Active = Color(0xFF00E5FF)
    val Next = Color(0xFFFFAB00)
    val Click = Color(0xFFD500F9)
    val Solo = Color(0xFFFFEA00)
    val Alert = Color(0xFFFF1744)
    val Off = Color(0xFF2A2F3D)
    val OffText = Color(0xFF64748B)

    // ---- Vúmetro
    val MeterLow = Playing
    val MeterMid = Color(0xFFFFEA00)
    val MeterPeak = Alert

    /** Color de cada familia de pistas. */
    object Track {
        val Click = Color(0xFFE040FB)
        val Drums = Color(0xFF2979FF)
        val Bass = Color(0xFF651FFF)
        val Keys = Color(0xFF00B8D4)
        val Sequence = Color(0xFFFF6D00)
        val Vocals = Color(0xFFF50057)
        /** Lima: la guitarra no estaba en la paleta original y ningún otro color la representa. */
        val Guitar = Color(0xFFAEEA00)
    }

    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance() + 0.05f
        val y = b.luminance() + 0.05f
        return if (x > y) x / y else y / x
    }

    /** Texto sobre un botón encendido: negro, salvo en colores tan oscuros (índigo) que no se leería. */
    fun inkOn(fill: Color): Color = if (contrast(Canvas, fill) >= 4f) Canvas else TextCritical

    /** [color] para textos y líneas finas sobre fondo oscuro: aclara solo los que no contrastan. */
    fun onDark(color: Color): Color {
        var tone = color
        var step = 0
        while (contrast(tone, Panel) < 4.5f && step < 8) {
            step++
            tone = lerp(color, Color.White, step * 0.1f)
        }
        return tone
    }
}
