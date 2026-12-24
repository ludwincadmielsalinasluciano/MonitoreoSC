package com.monitoreosc.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.model.Fader
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.roundToInt

private val round = RoundedCornerShape(12.dp)

@Composable
fun Title(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Msc.muted) =
    Text(text, modifier, fontSize = 13.sp, lineHeight = 18.sp, color = color)

/** Número o medida: tipografía técnica, para que las cifras no bailen al cambiar. */
@Composable
fun Figure(text: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = Msc.critical, weight: FontWeight = FontWeight.SemiBold) =
    Text(text, modifier, fontSize = size, fontFamily = StageNumberFont, fontWeight = weight, color = color, maxLines = 1)

@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.stagePanel().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null) Title(title)
        content()
    }
}

/** Renglón que se desliza a los lados; donde queda algo por ver se desvanece en vez de cortarse. */
@Composable
fun FadingRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier.graphicsLayer { compositingStrategy = if (scroll.canScrollForward || scroll.canScrollBackward) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
            .drawWithContent {
                drawContent()
                val fade = 28.dp.toPx()
                if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, fade), blendMode = BlendMode.DstIn)
                if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - fade, size.width), blendMode = BlendMode.DstIn)
            }
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

/** Dos columnas que se deslizan por separado o, si no caben, una sola con [second] debajo. */
@Composable
fun Panes(modifier: Modifier = Modifier, breakAt: Dp = 820.dp, bottom: Dp = 0.dp, first: @Composable ColumnScope.() -> Unit, second: @Composable ColumnScope.() -> Unit) {
    val gap = Arrangement.spacedBy(14.dp)
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (maxWidth < breakAt) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = bottom), gap) { first(); second() }
        } else Row(Modifier.fillMaxSize(), gap) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = bottom), gap, content = first)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = bottom), gap, content = second)
        }
    }
}

// ------------------------------------------------------------------ Teclas

/** Foco del teclado. Tras un clic o un toque no se marca: ahí el borde blanco solo estorbaría. */
@Composable
private fun MutableInteractionSource.collectKeyboardFocus(): State<Boolean> {
    val focused = collectIsFocusedAsState()
    val input = LocalInputModeManager.current
    return remember(this, input) { derivedStateOf { focused.value && input.inputMode == InputMode.Keyboard } }
}

/**
 * Cuerpo de una tecla de cristal. Apagada es gris oscuro con el borde marcado, y con [edge] solo el
 * borde lleva color; encendida se llena de [accent]. Bajo el cursor se ilumina y al pulsarla cede.
 */
private fun Modifier.glassKey(source: MutableInteractionSource, accent: Color, on: Boolean, enabled: Boolean, radius: Dp, edge: Color? = null) = composed {
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectKeyboardFocus()
    val lift by animateFloatAsState(if (hovered && enabled) 1f else 0f, tween(if (hovered) 90 else 240))
    val sink by animateFloatAsState(if (pressed) 0.95f else 1f, if (pressed) tween(40) else spring(dampingRatio = 0.45f, stiffness = 520f))
    val lit = on && enabled
    val body = when {
        lit -> lerp(accent, Color.White, 0.16f * lift)
        on -> lerp(Msc.raised, accent, 0.20f)
        else -> lerp(Msc.raised, StagePalette.ControlHover, lift)
    }
    val rim = if (focused) Msc.critical else if (on) accent else edge ?: Msc.line
    // Cede al pulsarla sin crear una capa propia: hay decenas de teclas en pantalla.
    drawWithContent { if (sink == 1f) drawContent() else scale(sink) { this@drawWithContent.drawContent() } }
        .outerGlow(if (on) accent else edge ?: Msc.touch, radius) { if (lit) 0.45f + 0.35f * lift else 0.30f * lift }
        .glassBody(body, radius, lit = lit, rim = rim)
}

/** Color del texto de una tecla según su estado. */
private fun keyInk(accent: Color, on: Boolean, enabled: Boolean, idle: Color = Msc.text) = when {
    !enabled -> StagePalette.OffText
    on -> StagePalette.inkOn(accent)
    else -> idle
}

@Composable
private fun LabelKey(text: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean, accent: Color?, height: Dp, size: TextUnit) {
    val source = remember { MutableInteractionSource() }
    val on = accent != null && enabled
    Box(
        modifier.heightIn(min = height).glassKey(source, accent ?: Msc.touch, on, enabled, 12.dp)
            .clickable(source, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = size, fontWeight = FontWeight.SemiBold, color = keyInk(accent ?: Msc.touch, on, enabled), maxLines = 1) }
}

/** Acción principal. [danger] es para lo que borra o para; [playing], para el botón mientras suena. */
@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false, playing: Boolean = false) =
    LabelKey(text, onClick, modifier, enabled, if (danger) Msc.alert else if (playing) Msc.signal else Msc.touch, 44.dp, 15.sp)

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    LabelKey(text, onClick, modifier, enabled, null, 40.dp, 14.sp)

/** Botón cuadrado con estado: silencio, solo, bloqueo. */
@Composable
fun StateKey(text: String, on: Boolean, color: Color, description: String, enabled: Boolean = true, modifier: Modifier = Modifier.size(44.dp), onChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.glassKey(source, color, on, enabled, 10.dp)
            .toggleable(on, source, null, enabled, Role.Switch, onChange)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = keyInk(color, on, enabled)) }
}

/** Una opción entre varias. La elegida se llena de su color; las demás solo lo llevan en el borde. */
@Composable
fun Choice(text: String, selected: Boolean, color: Color = Msc.touch, onClick: () -> Unit) =
    OptionKey(selected, onClick, Modifier.heightIn(min = 40.dp), color) { ink ->
        Text(text, Modifier.padding(horizontal = 14.dp), fontSize = 14.sp, color = ink, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }

@Composable
fun OptionKey(selected: Boolean, onClick: () -> Unit, modifier: Modifier, color: Color = Msc.touch, content: @Composable (ink: Color) -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.glassKey(source, color, selected, true, 12.dp, edge = if (color == Msc.touch) null else color.copy(alpha = 0.60f))
            .selectable(selected, source, null, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content(keyInk(color, selected, true, Msc.muted)) }
}

/** Fila o pestaña que se puede elegir: la elegida descansa en una burbuja de cristal con borde cian. */
@Composable
fun Modifier.glassRow(selected: Boolean, radius: Dp = 14.dp, resting: Boolean = true, onSelect: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectKeyboardFocus()
    val lift by animateFloatAsState(if (pressed) 1.6f else if (hovered) 1f else 0f, tween(if (hovered || pressed) 90 else 240))
    val body = when {
        selected -> lerp(Msc.raised, Msc.touch, 0.14f + 0.06f * lift)
        resting -> lerp(StagePalette.PanelRaised, StagePalette.ControlHover, 0.7f * lift)
        else -> StagePalette.ControlHover.copy(alpha = (0.75f * lift).coerceAtMost(1f))
    }
    val rim = if (focused) Msc.critical else if (selected) lerp(Msc.line, Msc.touch, 0.60f) else StagePalette.Hairline
    val glass = if (selected || resting || focused) Modifier.glassBody(body, radius, rim = rim) else Modifier.background(body, RoundedCornerShape(radius))
    return then(glass).selectable(selected, source, null, role = Role.Tab, onClick = onSelect)
}

/** Aviso dentro de una pantalla: el color dice qué clase de aviso es. */
fun Modifier.notice(accent: Color): Modifier =
    glassBody(lerp(StagePalette.PanelRaised, accent, 0.12f), 12.dp, opacity = 1f, rim = lerp(Msc.line, accent, 0.55f))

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
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Msc.well, unfocusedContainerColor = Msc.well, disabledContainerColor = Msc.well,
            focusedTextColor = Msc.critical, unfocusedTextColor = Msc.text,
        ),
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
    val source = remember { MutableInteractionSource() }
    // `null` puede ser una opción más, como la salida predeterminada.
    val current = options.indexOfFirst { it == selected }
    Column(modifier) {
        Hint(label)
        Box(Modifier.padding(top = 4.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).glassKey(source, Msc.touch, false, enabled, 12.dp)
                    .clickable(source, null, enabled = enabled, role = Role.DropdownList) { open = true }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (current >= 0) name(options[current]) else "Elegir…", Modifier.weight(1f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (enabled) Msc.text else StagePalette.OffText)
                Text("▾", color = Msc.muted)
            }
            // Opaco: debajo hay más texto.
            DropdownMenu(
                open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 220.dp),
                shape = RoundedCornerShape(16.dp), containerColor = StagePalette.PanelRaised, border = BorderStroke(1.dp, Msc.line),
            ) {
                if (options.isEmpty()) DropdownMenuItem(text = { Text("No hay ninguno", color = Msc.muted) }, onClick = { open = false })
                options.forEachIndexed { i, o ->
                    DropdownMenuItem(text = { Text(name(o), color = if (i == current) Msc.touch else Msc.text) }, onClick = { open = false; onPick(o) })
                }
            }
        }
    }
}

/** Deslizador fino, con el recorrido hundido y un botón de cristal. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSlider(
    value: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    range: ClosedFloatingPointRange<Float> = 0f..1f, onFinished: (() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val focused by source.collectKeyboardFocus()
    val lift by animateFloatAsState(if ((hovered || focused) && enabled) 1f else 0f, tween(if (hovered) 90 else 240))
    val tone = if (enabled) Msc.touch else StagePalette.OffText
    val slider = remember(range) { SliderState(value = value, trackRange = range) }
    slider.value = value
    androidx.compose.material3.Slider(
        state = slider, onValueChange = onChange, modifier = modifier.height(36.dp).hoverable(source), enabled = enabled,
        onValueChangeFinished = onFinished, interactionSource = source,
        thumb = {
            Box(
                Modifier.size(width = 26.dp, height = 18.dp).outerGlow(tone, 9.dp) { 0.9f * lift }
                    .glassBody(lerp(lerp(tone, Color.White, 0.55f), Color.White, 0.5f * lift), 9.dp, lit = true, rim = if (focused) Msc.critical else tone),
            )
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(Msc.well, cornerRadius = r)
                drawRoundRect(Msc.line, cornerRadius = r, style = Stroke(1.dp.toPx()))
                drawRoundRect(tone.copy(alpha = 0.7f + 0.3f * lift), size = Size(size.width * state.coercedValueAsFraction, size.height), cornerRadius = r)
            }
        },
    )
}

/** Ajuste fino con su valor a la vista. */
@Composable
fun Parameter(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String,
    modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Float) -> Unit,
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.weight(1f), fontSize = 14.sp, color = Msc.muted)
            Figure(format(value), 15.sp)
        }
        GlassSlider(value.coerceIn(range), onChange, Modifier.semantics { contentDescription = label; stateDescription = format(value) }, enabled, range)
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

// ------------------------------------------------------------------ Medidores

/**
 * Prepara un medidor de luces en [area]: verde, amarillo desde −12 dB y rojo en los últimos 3 dB,
 * sobre negro puro. Guarda dos imágenes, apagado y encendido; en cada cuadro solo cambia hasta dónde
 * se ve la encendida.
 */
private fun CacheDrawScope.ledMeter(area: Rect): DrawScope.(position: Float) -> Unit {
    val inset = 1.dp.toPx().roundToInt().coerceAtLeast(1)
    val step = 4.dp.toPx().roundToInt().coerceAtLeast(3)
    val lamp = Size(step - (step / 4f).roundToInt().coerceAtLeast(1).toFloat(), (area.height - inset * 2).coerceAtLeast(0f))
    val count = ((area.width - inset * 2) / step).toInt().coerceAtLeast(0)
    fun strip(alpha: Float) = snapshot(area.size) {
        drawRoundRect(StagePalette.MeterBlack, cornerRadius = CornerRadius(minOf(area.height / 2f, 3.dp.toPx())))
        repeat(count) { i ->
            val at = (i + 1f) / count
            val tone = when {
                at > 0.95f -> StagePalette.MeterPeak
                at > 0.80f -> StagePalette.MeterMid
                else -> lerp(StagePalette.MeterLow, StagePalette.MeterMid, ((at - 0.72f) / 0.08f).coerceIn(0f, 1f))
            }
            drawRect(tone, Offset(inset + i * step.toFloat(), inset.toFloat()), lamp, alpha = alpha)
        }
    }
    val dark = strip(0.14f)
    val bright = strip(1f)
    val at = IntOffset(area.left.roundToInt(), area.top.roundToInt())
    return { position ->
        // Las luces se encienden enteras.
        val lit = if (position <= 0f) 0 else minOf(bright.width, inset + ceil(count * position).toInt() * step)
        drawImage(dark, dstOffset = at, srcSize = IntSize(dark.width, dark.height), filterQuality = FilterQuality.None)
        if (lit > 0) drawImage(bright, dstOffset = at, srcSize = IntSize(lit, bright.height), filterQuality = FilterQuality.None)
    }
}

@Composable
fun MeterBar(level: () -> Float, modifier: Modifier = Modifier) {
    Box(
        modifier.drawWithCache {
            val meter = ledMeter(Rect(Offset.Zero, size))
            onDrawBehind { meter(meterPosition(level())) }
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
    color: Color = Msc.touch, dimmed: Boolean = false, enabled: Boolean = true, height: Dp = 44.dp, meter: () -> Float = { 0f },
) {
    val current by rememberUpdatedState(level)
    val change by rememberUpdatedState(onLevel)
    val signal by rememberUpdatedState(meter)
    var dragged by remember { mutableFloatStateOf(level) }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectKeyboardFocus()
    val tint = if (dimmed || !enabled) StagePalette.OffText else color
    Box(
        modifier.height(height)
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
            .drawWithCache {
                val r = CornerRadius(10.dp.toPx())
                val x = size.width * level.coerceIn(0f, 1f)
                val led = (size.height * 0.17f).coerceIn(7.dp.toPx(), 12.dp.toPx())
                val meterArea = Rect(Offset(8.dp.toPx(), size.height - led - 5.dp.toPx()), Size((size.width - 16.dp.toPx()).coerceAtLeast(1f), led))
                val lights = ledMeter(meterArea)
                val body = Brush.verticalGradient(listOf(StagePalette.Well, StagePalette.Panel))
                val strength = if (dimmed) 0.55f else 1f
                val fill = Brush.verticalGradient(listOf(tint.copy(alpha = 0.40f * strength), tint.copy(alpha = 0.20f * strength)))
                val w = 6.dp.toPx()
                val thumbAt = Offset((x - w / 2).coerceIn(0f, (size.width - w).coerceAtLeast(0f)), 3.dp.toPx())
                val thumbSize = Size(w, size.height - 6.dp.toPx())
                val thumb = Brush.verticalGradient(listOf(lerp(tint, Color.White, if (dimmed) 0.15f else 0.55f), tint))
                val unity = size.width * Fader.UNITY
                val line = 1.dp.toPx()
                val edge = Size(size.width - line, size.height - line)
                // Todo lo que no se mueve con la señal queda en una sola imagen.
                val still = snapshot {
                    drawRoundRect(body, cornerRadius = r)
                    if (x > 1f) drawRoundRect(fill, size = Size(x, size.height), cornerRadius = r)
                    drawLine(Msc.muted.copy(alpha = 0.75f), Offset(unity, 0f), Offset(unity, 6.dp.toPx()), 1.5.dp.toPx())
                    drawRoundRect(if (focused) Msc.critical else Msc.line, Offset(line / 2, line / 2), edge, r, style = Stroke(if (focused) line * 2 else line))
                }
                onDrawBehind {
                    drawImage(still)
                    lights(meterPosition(signal()))
                    drawRoundRect(thumb, thumbAt, thumbSize, CornerRadius(w / 2))
                }
            },
    ) {
        Figure(
            Fader.label(level), if (height >= 60.dp) 17.sp else 14.sp,
            Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = (height - 44.dp) / 4 + 6.dp),
            if (dimmed) Msc.muted else Msc.critical, FontWeight.Medium,
        )
    }
}

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier) = Box(modifier.size(10.dp).outerGlow(color, 5.dp) { if (color == Msc.line || color == Msc.muted) 0f else 0.5f }.background(color, CircleShape))

/** Franja de color de un grupo. */
@Composable
fun GroupMark(color: Color, height: Dp) = Box(Modifier.size(5.dp, height).background(color, RoundedCornerShape(2.5.dp)))

@Composable
fun Reading(label: String, value: String, modifier: Modifier = Modifier, color: Color = Msc.critical) {
    Column(modifier) {
        Hint(label)
        Figure(value, 19.sp, color = color)
    }
}
