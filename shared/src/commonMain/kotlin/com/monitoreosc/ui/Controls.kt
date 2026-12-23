package com.monitoreosc.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.model.Fader
import kotlinx.coroutines.delay
import kotlin.math.log10
import kotlin.math.roundToInt

private val round = RoundedCornerShape(10.dp)

@Composable
fun Title(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Msc.text)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Msc.muted) =
    Text(text, modifier, fontSize = 13.sp, lineHeight = 18.sp, color = color)

@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.background(Msc.panel, round).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null) Title(title)
        content()
    }
}

@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    Button(
        onClick, modifier.heightIn(min = 44.dp), enabled = enabled, shape = round,
        colors = if (danger) ButtonDefaults.buttonColors(containerColor = Msc.mute, contentColor = Color(0xFF2B0503)) else ButtonDefaults.buttonColors(),
        contentPadding = PaddingValues(horizontal = 18.dp),
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick, modifier.heightIn(min = 40.dp), enabled = enabled, shape = round,
        border = BorderStroke(1.dp, Msc.line), contentPadding = PaddingValues(horizontal = 14.dp),
    ) { Text(text, fontSize = 14.sp, color = if (enabled) Msc.text else Msc.muted, maxLines = 1) }
}

/** Botón cuadrado con estado: silencio, solo, bloqueo. */
@Composable
fun StateKey(text: String, on: Boolean, color: Color, description: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Box(
        Modifier.size(44.dp)
            .background(if (on) color else Msc.raised, RoundedCornerShape(8.dp))
            .border(1.dp, if (on) color else Msc.line, RoundedCornerShape(8.dp))
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (on) Color(0xFF14100A) else if (enabled) Msc.text else Msc.muted)
    }
}

@Composable
fun Choice(text: String, selected: Boolean, color: Color = Msc.touch, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 40.dp)
            .background(if (selected) color.copy(alpha = 0.24f) else Msc.raised, round)
            .border(1.dp, if (selected) color else Msc.line, round)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(text, fontSize = 14.sp, color = if (selected) Msc.text else Msc.muted, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1) }
}

@Composable
fun SwitchRow(text: String, on: Boolean, modifier: Modifier = Modifier, hint: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, fontSize = 15.sp, color = if (enabled) Msc.text else Msc.muted)
            if (hint != null) Hint(hint)
        }
        Switch(on, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun Field(label: String, value: String, modifier: Modifier = Modifier, placeholder: String = "", onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier, label = { Text(label) }, singleLine = true, shape = round,
        placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder, color = Msc.muted) }),
    )
}

/** Campo que guarda lo escrito al momento sin pelear con el valor que vuelve del modelo. */
@Composable
fun BoundField(label: String, value: String, key: Any?, modifier: Modifier = Modifier, placeholder: String = "", onChange: (String) -> Unit) {
    var text by remember(key) { mutableStateOf(value) }
    Field(label, text, modifier, placeholder) { text = it; onChange(it) }
}

@Composable
fun <T> Picker(label: String, options: List<T>, selected: T?, name: (T) -> String, modifier: Modifier = Modifier, enabled: Boolean = true, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // `null` puede ser una opción más, como la salida predeterminada.
    val current = options.indexOfFirst { it == selected }
    Column(modifier) {
        Hint(label)
        Box(Modifier.padding(top = 4.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).background(Msc.raised, round).border(1.dp, Msc.line, round)
                    .clickable(enabled = enabled, role = Role.DropdownList) { open = true }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (current >= 0) name(options[current]) else "Elegir…", Modifier.weight(1f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (enabled) Msc.text else Msc.muted)
                Text("▾", color = Msc.muted)
            }
            DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 220.dp)) {
                if (options.isEmpty()) DropdownMenuItem(text = { Text("No hay ninguno", color = Msc.muted) }, onClick = { open = false })
                options.forEach { o ->
                    DropdownMenuItem(text = { Text(name(o)) }, onClick = { open = false; onPick(o) })
                }
            }
        }
    }
}

/** Ajuste fino con su valor a la vista. */
@Composable
fun Parameter(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String,
    modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Float) -> Unit,
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 14.sp, color = Msc.muted)
            Text(format(value), fontSize = 14.sp, color = Msc.text)
        }
        Slider(
            value.coerceIn(range), onChange, enabled = enabled, valueRange = range,
            modifier = Modifier.height(36.dp).semantics { contentDescription = label; stateDescription = format(value) },
        )
    }
}

fun db(v: Float): String = "${if (v > 0.05f) "+" else if (v < -0.05f) "−" else ""}${(kotlin.math.abs(v) * 10).roundToInt() / 10f} dB"
fun hz(v: Float): String = if (v >= 1000f) "${(v / 100f).roundToInt() / 10f} kHz" else "${v.roundToInt()} Hz"
fun ms(v: Float): String = if (v >= 1000f) "${(v / 100f).roundToInt() / 10f} s" else if (v < 10f) "${(v * 10).roundToInt() / 10f} ms" else "${v.roundToInt()} ms"
fun percent(v: Float): String = "${(v * 100).roundToInt()} %"
fun panText(v: Float): String = when {
    v < -0.02f -> "${(-v * 100).roundToInt()} izq."
    v > 0.02f -> "${(v * 100).roundToInt()} der."
    else -> "Centro"
}

/** −60 dB a 0 dB repartidos en 0..1. */
fun meterPosition(peak: Float): Float = if (peak <= 0.001f) 0f else ((20f * log10(peak) + 60f) / 60f).coerceIn(0f, 1f)

private fun meterColor(position: Float) = if (position > 0.985f) Msc.mute else if (position > 0.9f) Msc.solo else Msc.signal

/** Lee niveles unas 20 veces por segundo y los deja caer con suavidad. */
@Composable
fun rememberMeters(size: Int, key: Any? = Unit, read: () -> FloatArray?): State<FloatArray> {
    val state = remember(key) { mutableStateOf(FloatArray(size)) }
    val source by rememberUpdatedState(read)
    LaunchedEffect(key) {
        while (true) {
            val now = runCatching { source() }.getOrNull()
            val old = state.value
            state.value = FloatArray(size) { i -> maxOf(now?.getOrNull(i) ?: 0f, old[i] * 0.78f) }
            delay(50)
        }
    }
    return state
}

@Composable
fun MeterBar(level: () -> Float, modifier: Modifier = Modifier) {
    Box(
        modifier.drawBehind {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(Msc.raised, cornerRadius = r)
            val p = meterPosition(level())
            if (p > 0f) drawRoundRect(meterColor(p), size = Size(size.width * p, size.height), cornerRadius = r)
        },
    )
}

/**
 * Fader horizontal con el nivel de la señal dentro. Se mueve de forma relativa: tocarlo sin
 * querer en pleno servicio no hace saltar el volumen. Doble toque = 0 dB.
 */
@Composable
fun LevelFader(
    level: Float, onLevel: (Float) -> Unit, description: String, modifier: Modifier = Modifier,
    color: Color = Msc.touch, dimmed: Boolean = false, enabled: Boolean = true, meter: () -> Float = { 0f },
) {
    val current by rememberUpdatedState(level)
    val change by rememberUpdatedState(onLevel)
    var dragged by remember { mutableFloatStateOf(level) }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val tint = if (dimmed || !enabled) Msc.muted else color
    Box(
        modifier.height(44.dp)
            .semantics {
                contentDescription = description
                stateDescription = Fader.label(level)
                progressBarRangeInfo = ProgressBarRangeInfo(level, 0f..1f)
                if (enabled) setProgress { change(it.coerceIn(0f, 1f)); true }
            }
            .onKeyEvent {
                val step = when (it.key) { Key.DirectionRight -> 0.02f; Key.DirectionLeft -> -0.02f; else -> 0f }
                if (!enabled || step == 0f || it.type != KeyEventType.KeyDown) false
                else { change((current + step).coerceIn(0f, 1f)); true }
            }
            .focusable(enabled, source)
            .pointerInput(enabled) {
                if (enabled) detectTapGestures(onDoubleTap = { change(Fader.UNITY) })
            }
            .pointerInput(enabled) {
                if (enabled) detectHorizontalDragGestures(onDragStart = { dragged = current }) { event, dx ->
                    event.consume()
                    // En un teléfono angosto el recorrido sigue siendo de 220 dp, para poder afinar.
                    dragged = (dragged + dx / maxOf(size.width.toFloat(), 220.dp.toPx())).coerceIn(0f, 1f)
                    change(dragged)
                }
            }
            .drawBehind {
                val r = CornerRadius(8.dp.toPx())
                drawRoundRect(Msc.raised, cornerRadius = r)
                val x = size.width * level.coerceIn(0f, 1f)
                if (x > 1f) drawRoundRect(tint.copy(alpha = if (dimmed) 0.16f else 0.30f), size = Size(x, size.height), cornerRadius = r)
                val unity = size.width * Fader.UNITY
                drawLine(Msc.muted.copy(alpha = 0.55f), Offset(unity, 0f), Offset(unity, 6.dp.toPx()), 1.5.dp.toPx())
                val p = meterPosition(meter())
                if (p > 0f) {
                    val h = 4.dp.toPx()
                    drawRoundRect(meterColor(p), Offset(6.dp.toPx(), size.height - h - 4.dp.toPx()), Size((size.width - 12.dp.toPx()) * p, h), CornerRadius(h / 2))
                }
                val w = 5.dp.toPx()
                drawRoundRect(tint, Offset((x - w / 2).coerceIn(0f, size.width - w), 3.dp.toPx()), Size(w, size.height - 6.dp.toPx()), CornerRadius(w / 2))
                if (focused) drawRoundRect(Msc.touch, cornerRadius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            },
    ) {
        Text(
            Fader.label(level), Modifier.align(Alignment.CenterStart).padding(start = 12.dp, bottom = 6.dp),
            fontSize = 13.sp, color = if (dimmed) Msc.muted else Msc.text, fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier) = Box(modifier.size(10.dp).background(color, CircleShape))

@Composable
fun Reading(label: String, value: String, modifier: Modifier = Modifier, color: Color = Msc.text) {
    Column(modifier) {
        Hint(label)
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}
