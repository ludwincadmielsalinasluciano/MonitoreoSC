package com.monitoreosc.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Qué color de [StagePalette] toca en cada cosa de esta app. Cada uno significa una sola cosa: verde =
 * suena, cian = elegido o encendido, ámbar = lo que sigue (algo en marcha o un paso que falta),
 * magenta = clic y guía, amarillo = solo, rojo = alerta, paro o grabando. Lo silenciado no lleva color.
 */
object Msc {
    val panel = StagePalette.Panel
    val raised = StagePalette.Control
    val well = StagePalette.Well
    val line = StagePalette.ControlBorder
    val critical = StagePalette.TextCritical
    val text = StagePalette.Text
    val muted = StagePalette.TextSecondary
    val touch = StagePalette.Active
    val signal = StagePalette.Playing
    val next = StagePalette.Next
    val solo = StagePalette.Solo
    val alert = StagePalette.Alert

    /**
     * Un color por grupo; el 0 es "sin grupo". Los mismos ocho de las capas de LiveStageHost: se
     * distinguen entre sí y ninguno se confunde con un color de estado.
     */
    val groups = listOf(
        StagePalette.OffText, StagePalette.Track.Sequence, StagePalette.Track.Guitar, Color(0xFFB388FF), Color(0xFF36B29A),
        Color(0xFFFF8FB8), Color(0xFFE0C097), StagePalette.Track.Drums, Color(0xFFB3D4FF),
    )

    fun group(index: Int) = groups[index.coerceIn(0, groups.lastIndex)]

    // Los iconos que el técnico le pone al clic y a la guía.
    private val cues = setOf("⏱", "📢")

    /** Franja de un canal: la de su grupo, o magenta si es el clic o la guía. */
    fun strip(group: Int, icon: String) = if (group == 0 && icon in cues) StagePalette.Track.Click else group(group)

    /** Fader de un canal: sin grupo es cian, como cualquier control. */
    fun fader(group: Int, icon: String) = if (group == 0 && icon !in cues) touch else strip(group, icon)
}

private val colors = darkColorScheme(
    primary = StagePalette.Active, onPrimary = StagePalette.Canvas, primaryContainer = Color(0xFF0B3A44), onPrimaryContainer = Color(0xFFC4F8FF),
    secondary = StagePalette.Active, onSecondary = StagePalette.Canvas, secondaryContainer = StagePalette.Control, onSecondaryContainer = StagePalette.Text,
    background = StagePalette.Canvas, onBackground = StagePalette.Text, surface = StagePalette.Panel, onSurface = StagePalette.Text,
    surfaceVariant = StagePalette.PanelRaised, onSurfaceVariant = StagePalette.TextSecondary, outline = StagePalette.ControlBorder, outlineVariant = StagePalette.Hairline,
    surfaceContainerLowest = StagePalette.Well, surfaceContainerLow = StagePalette.Panel, surfaceContainer = StagePalette.PanelRaised,
    surfaceContainerHigh = StagePalette.PanelRaised, surfaceContainerHighest = StagePalette.Control, error = StagePalette.Alert, onError = StagePalette.Canvas,
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(18.dp), extraLarge = RoundedCornerShape(24.dp),
)

private fun typography(): Typography {
    fun TextStyle.house() = copy(fontFamily = StageUiFont, letterSpacing = 0.sp)
    return with(Typography()) { copy(bodyLarge = bodyLarge.house(), bodyMedium = bodyMedium.house(), bodySmall = bodySmall.house(), labelLarge = labelLarge.house(), labelMedium = labelMedium.house()) }
}

@Composable
fun MscTheme(content: @Composable () -> Unit) {
    val type = remember { typography() }
    MaterialTheme(colorScheme = colors, shapes = shapes, typography = type) {
        // Sin un Surface de Material alrededor, el texto sin color saldría negro sobre fondo oscuro.
        CompositionLocalProvider(LocalContentColor provides Msc.text, LocalTextStyle provides type.bodyLarge, content = content)
    }
}
