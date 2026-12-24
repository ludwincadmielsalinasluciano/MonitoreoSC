package com.monitoreosc.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * Escala del programa de la PC para una ventana de [width] x [height] dp. Por debajo del tamaño de
 * diseño todo se encoge a la vez; en un monitor grande crece, para que se lea a la misma distancia.
 * Manda el lado más justo: ningún formato (16:10, 16:9, 4:3, vertical) deja controles fuera.
 */
fun stageScale(width: Float, height: Float): Float {
    val shrink = min(width / 1120f, height / 680f)
    val grow = min(width / 1600f, height / 900f)
    return steps(if (shrink < 1f) shrink.coerceAtLeast(0.70f) else grow.coerceIn(1f, 2.4f))
}

/** Escala de la app del músico: el teléfono se queda como está y una tableta crece un poco. */
fun handScale(width: Float, height: Float): Float =
    if (min(width, height) < 600f) 1f else steps(min(width / 640f, height / 640f).coerceIn(1f, 1.5f))

// Pasos de 1 %: al arrastrar el borde de la ventana el tamaño de letra no tiembla.
private fun steps(scale: Float) = floor(scale * 100f + 0.001f) / 100f

/** Dibuja [content] con la escala que dé [scale]. Los menús y los cuadros que se abran la heredan. */
@Composable
fun FittedScreen(modifier: Modifier, scale: (Float, Float) -> Float, content: @Composable BoxWithConstraintsScope.() -> Unit) {
    BoxWithConstraints(modifier) {
        val screen = LocalDensity.current
        val s = scale(maxWidth.value, maxHeight.value)
        CompositionLocalProvider(LocalDensity provides remember(screen, s) { Density(screen.density * s, screen.fontScale) }) {
            BoxWithConstraints { content() }
        }
    }
}

/** Columnas y alto de fila con los que una lista de canales llena su espacio. */
data class GridFit(val columns: Int, val rowHeight: Float)

/**
 * Reparte [count] canales en [width] x [height] dp. Usa las menos columnas con las que todos se ven a
 * la vez, porque así cada fader es más largo y más alto. Si no caben, filas normales y se desliza.
 */
fun fitChannels(width: Float, height: Float, count: Int): GridFit {
    val most = floor((width + COLUMN_GAP) / (330f + COLUMN_GAP)).toInt().coerceAtLeast(1)
    val least = ceil(width / 1000f).toInt().coerceIn(1, most)
    for (columns in least..most) {
        val rows = ceil(count / columns.toFloat()).coerceAtLeast(1f)
        val row = (height - ROW_GAP * (rows - 1)) / rows
        if (row >= 50f) return GridFit(columns, floor(row).coerceAtMost(84f))
    }
    return GridFit(most, 44f)
}

const val COLUMN_GAP = 20f
const val ROW_GAP = 8f
