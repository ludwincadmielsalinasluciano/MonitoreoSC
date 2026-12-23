package com.monitoreosc.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

/**
 * Cada color tiene un solo significado, como en una consola: azul = se puede tocar, verde = hay
 * señal, amarillo = solo o atención, rojo = silenciado, saturado o error.
 */
object Msc {
    val bg = Color(0xFF0F1214)
    val panel = Color(0xFF181C20)
    val raised = Color(0xFF22272D)
    val line = Color(0xFF303740)
    val text = Color(0xFFEDF0F2)
    val muted = Color(0xFFA3ACB8)
    val touch = Color(0xFF7CC4FF)
    val onTouch = Color(0xFF06202F)
    val signal = Color(0xFF54D28C)
    val solo = Color(0xFFF4CF4E)
    val mute = Color(0xFFFF6B66)

    /** Un color por grupo; el 0 es "sin grupo". */
    val groups = listOf(
        Color(0xFF8796A8), Color(0xFFE58F65), Color(0xFF8FD16F), Color(0xFFC490E4), Color(0xFF5CC8D7),
        Color(0xFFE777A5), Color(0xFFD6B85A), Color(0xFF7F9CF5), Color(0xFF9DBDAA),
    )

    fun group(index: Int) = groups[index.coerceIn(0, groups.lastIndex)]
}

private val colors = darkColorScheme(
    primary = Msc.touch, onPrimary = Msc.onTouch, primaryContainer = Color(0xFF24435A), onPrimaryContainer = Msc.text,
    secondary = Msc.touch, onSecondary = Msc.onTouch, secondaryContainer = Color(0xFF24435A), onSecondaryContainer = Msc.text,
    background = Msc.bg, onBackground = Msc.text, surface = Msc.panel, onSurface = Msc.text,
    surfaceVariant = Msc.raised, onSurfaceVariant = Msc.muted, outline = Msc.line, outlineVariant = Msc.line,
    surfaceContainer = Msc.raised, surfaceContainerHigh = Msc.raised, surfaceContainerHighest = Msc.raised,
    surfaceContainerLow = Msc.panel, error = Msc.mute, onError = Color(0xFF2B0503),
)

@Composable
fun MscTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors) {
    // Sin un Surface de Material alrededor, el texto sin color saldría negro sobre fondo oscuro.
    CompositionLocalProvider(LocalContentColor provides Msc.text, content = content)
}
