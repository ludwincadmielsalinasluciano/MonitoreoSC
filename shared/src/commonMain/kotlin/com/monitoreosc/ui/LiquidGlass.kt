package com.monitoreosc.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil

// Cristal líquido (Liquid Glass) adaptado a escenario. Hay dos calidades:
//  - liquidGlass: lente real (desenfoque + refracción del borde). Solo para piezas que flotan sobre
//    contenido que se mueve por debajo, porque se recalcula en cada cuadro.
//  - stagePanel / glassBody: translúcido con brillo en el borde. Para todo lo demás. Detrás solo
//    está la luz ambiental, que es un degradado suave: desenfocarlo daría la misma imagen.

// ------------------------------------------------------------------ Luz ambiental

/** Tamaño de la ventana, para que cada cristal sepa qué parte de la luz ambiental tiene detrás. */
@Stable
class StageAmbient {
    var size by mutableStateOf(Size.Zero)
}

val LocalStageAmbient = staticCompositionLocalOf { StageAmbient() }

/** Negro carbón con tres luces apenas perceptibles: la pantalla no debe iluminar un escenario oscuro. */
private fun DrawScope.drawStageAmbient(area: Size) {
    drawRect(StagePalette.Canvas, size = area)
    val reach = maxOf(area.width, area.height)
    fun light(color: Color, x: Float, y: Float, radius: Float, alpha: Float) = drawRect(
        Brush.radialGradient(
            listOf(1f, 0.62f, 0.30f, 0.09f, 0f).map { color.copy(alpha = alpha * it) },
            center = Offset(area.width * x, area.height * y),
            radius = (reach * radius).coerceAtLeast(1f),
        ),
        size = area,
    )
    light(StagePalette.Track.Keys, 0.04f, -0.04f, 0.52f, 0.050f)
    light(StagePalette.Track.Bass, 0.98f, 0.06f, 0.50f, 0.065f)
    light(StagePalette.Click, 0.62f, 1.12f, 0.46f, 0.025f)
}

/** Fondo de la ventana. */
@Composable
fun Modifier.stageAmbient(): Modifier {
    val ambient = LocalStageAmbient.current
    return onGloballyPositioned { ambient.size = it.size.toSize() }.drawBehind { drawStageAmbient(size) }
}

// ------------------------------------------------------------------ Brillo del borde

/** Reflejo que recorre el borde: fuerte arriba a la izquierda, casi nada en medio, vuelve abajo a la derecha. */
private fun rimLight(size: Size, strength: Float) = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.62f * strength),
    0.26f to Color.White.copy(alpha = 0.16f * strength),
    0.52f to Color.White.copy(alpha = 0.03f * strength),
    0.80f to Color.White.copy(alpha = 0.10f * strength),
    1f to Color.White.copy(alpha = 0.38f * strength),
    start = Offset.Zero,
    end = Offset(size.width, size.height),
)

/** Borde de cristal: línea base siempre visible, reflejo encima y un segundo filo interior (grosor). */
private fun DrawScope.drawGlassRim(radius: Float, base: Color, light: Brush, width: Float) {
    val half = width / 2f
    val corner = CornerRadius((radius - half).coerceAtLeast(0f))
    val box = Size(size.width - width, size.height - width)
    if (box.minDimension <= 0f) return
    drawRoundRect(base, Offset(half, half), box, corner, style = Stroke(width))
    drawRoundRect(light, Offset(half, half), box, corner, style = Stroke(width))
    val inset = width * 1.5f
    drawRoundRect(
        light, Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2),
        CornerRadius((radius - inset).coerceAtLeast(0f)), alpha = 0.22f, style = Stroke(width),
    )
}

/** Borde de cristal por encima del contenido (carátulas, tarjetas, ventanas). */
fun Modifier.glassRim(
    radius: Dp,
    base: Color = StagePalette.ControlBorder,
    strength: Float = 1f,
    width: Dp = 1.dp,
): Modifier = drawWithCache {
    val light = rimLight(size, strength)
    val r = radius.toPx().coerceAtMost(size.minDimension / 2f)
    onDrawWithContent {
        drawContent()
        drawGlassRim(r, base, light, width.toPx())
    }
}

// ------------------------------------------------------------------ Dibujo guardado

/**
 * Dibuja [block] una sola vez y lo guarda como imagen. Los medidores redibujan la pantalla unas 20
 * veces por segundo: repetir una imagen cuesta mucho menos que volver a trazar cada degradado.
 */
internal fun CacheDrawScope.snapshot(area: Size = size, block: DrawScope.() -> Unit): ImageBitmap {
    val image = ImageBitmap(ceil(area.width).toInt().coerceAtLeast(1), ceil(area.height).toInt().coerceAtLeast(1))
    CanvasDrawScope().draw(this, layoutDirection, Canvas(image), area, block)
    return image.freeze()
}

/** Lo más grande que se guarda como imagen, en pixeles. Un panel entero ocuparía demasiada memoria. */
private const val SNAPSHOT_LIMIT = 260_000f

// ------------------------------------------------------------------ Cristal ligero

/**
 * Cuerpo de un botón o tarjeta de cristal. Con [lit] es una pieza encendida: color sólido con el
 * reflejo de la luz arriba, como una tecla retroiluminada.
 */
fun Modifier.glassBody(
    fill: Color,
    radius: Dp,
    lit: Boolean = false,
    opacity: Float = 0.88f,
    rim: Color = StagePalette.ControlBorder,
): Modifier = drawWithCache {
    val r = radius.toPx().coerceAtMost(size.minDimension / 2f)
    val body = if (lit) {
        Brush.verticalGradient(listOf(lerp(fill, Color.White, 0.30f), fill, lerp(fill, Color.Black, 0.10f)))
    } else {
        Brush.verticalGradient(
            listOf(lerp(fill, Color.White, 0.09f), fill, lerp(fill, Color.Black, 0.14f)).map { it.copy(alpha = opacity) },
        )
    }
    val light = rimLight(size, if (lit) 1f else 0.72f)
    val draw: DrawScope.() -> Unit = {
        drawRoundRect(body, cornerRadius = CornerRadius(r))
        drawGlassRim(r, rim, light, 1.dp.toPx())
    }
    val image = if (size.width * size.height in 1f..SNAPSHOT_LIMIT) snapshot(block = draw) else null
    onDrawBehind { if (image != null) drawImage(image) else draw() }
}

/** Panel fijo (no se pulsa) para agrupar contenido. */
fun Modifier.stagePanel(radius: Dp = 18.dp): Modifier =
    drawWithCache {
        val body = Brush.verticalGradient(
            listOf(StagePalette.PanelRaised.copy(alpha = 0.72f), StagePalette.Panel.copy(alpha = 0.78f)),
        )
        val light = rimLight(size, 0.42f)
        val r = radius.toPx().coerceAtMost(size.minDimension / 2f)
        onDrawBehind {
            drawRoundRect(body, cornerRadius = CornerRadius(r))
            drawGlassRim(r, StagePalette.Hairline, light, 1.dp.toPx())
        }
    }

/**
 * Resplandor alrededor de una pieza encendida o bajo el cursor. Es la suma de unos pocos trazos, sin
 * desenfoque: cuesta casi nada aunque haya varias a la vez.
 */
fun Modifier.outerGlow(color: Color, radius: Dp, strength: () -> Float): Modifier = drawBehind {
    val s = strength().coerceIn(0f, 1f)
    if (s < 0.01f) return@drawBehind
    val rings = 5
    val step = 10.dp.toPx() / rings
    for (i in 1..rings) {
        val out = step * (i - 0.5f)
        val fade = 1f - (i - 1f) / rings
        drawRoundRect(
            color.copy(alpha = 0.34f * s * fade * fade), Offset(-out, -out), Size(size.width + out * 2f, size.height + out * 2f),
            CornerRadius(radius.toPx() + out), style = Stroke(step),
        )
    }
}

// ------------------------------------------------------------------ Lente real

/** Lo que pasa por debajo de un cristal: se marca con [glassSource] y se mira con [liquidGlass]. */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)

    /** Si algo pasa de verdad por debajo. Cuando no, el cristal va liso y no gasta en desenfocar el fondo. */
    var crossed by mutableStateOf(true)
}

@Composable
fun rememberGlassBackdrop(): GlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/** Este contenido se verá refractado a través de los cristales que usen [backdrop]. */
fun Modifier.glassSource(backdrop: GlassBackdrop): Modifier =
    onGloballyPositioned { backdrop.origin = it.positionInRoot() }.drawWithContent {
        if (backdrop.crossed) {
            backdrop.layer.record { this@drawWithContent.drawContent() }
            drawLayer(backdrop.layer)
        } else drawContent()
    }

/**
 * Cristal que flota sobre [backdrop]: lo desenfoca, lo curva en los bordes y lo oscurece lo justo
 * para que el texto de encima se lea a distancia ([veil] = cuánto tapa, de 0 a 1).
 */
@Composable
fun Modifier.liquidGlass(backdrop: GlassBackdrop, radius: Dp = 22.dp, veil: Float = 0.52f): Modifier {
    val ambient = LocalStageAmbient.current
    val layer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }
        .clip(RoundedCornerShape(radius))
        .drawWithCache {
            val r = radius.toPx().coerceAtMost(size.minDimension / 2f)
            val blur = 4.dp.toPx()
            val pad = ceil(blur * 3f)
            val outline = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(r))) }
            val lens = glassLens(size, pad, r, blur, bevel = 24.dp.toPx(), refraction = 52.dp.toPx())
            val area = IntSize(ceil(size.width + pad * 2).toInt(), ceil(size.height + pad * 2).toInt())
            // Sin lente (Android 11 o anterior) lo de abajo llega nítido y pelearía con el texto: se tapa casi todo.
            val cover = if (lens == null) 0.95f else veil
            val tint = Brush.verticalGradient(
                listOf(StagePalette.PanelRaised.copy(alpha = cover * 0.92f), StagePalette.Panel.copy(alpha = cover)),
            )
            val light = rimLight(size, 1f)
            onDrawWithContent {
                if (backdrop.crossed) {
                    layer.renderEffect = lens
                    layer.record(size = area) {
                        translate(pad - origin.x, pad - origin.y) {
                            drawStageAmbient(ambient.size)
                            translate(backdrop.origin.x, backdrop.origin.y) { drawLayer(backdrop.layer) }
                        }
                    }
                    clipPath(outline) { translate(-pad, -pad) { drawLayer(layer) } }
                }
                drawRoundRect(tint, cornerRadius = CornerRadius(r))
                drawContent()
                drawGlassRim(r, StagePalette.ControlBorder, light, 1.dp.toPx())
            }
        }
}

/**
 * Barra de cristal que flota abajo, sobre un contenido que se desliza por detrás. [content] recibe
 * cuánto tapa la barra, para dejar ese espacio al final de su lista y que nada quede escondido, y el
 * fondo del cristal, para avisar con `crossed` si cabe entero y nada llega a pasar por debajo.
 */
@Composable
fun FloatingDock(dock: @Composable BoxScope.() -> Unit, modifier: Modifier = Modifier, content: @Composable (covered: Dp, backdrop: GlassBackdrop) -> Unit) {
    val backdrop = rememberGlassBackdrop()
    var height by remember { mutableIntStateOf(0) }
    Box(modifier) {
        Box(Modifier.fillMaxSize().glassSource(backdrop)) { content(with(LocalDensity.current) { height.toDp() } + 10.dp, backdrop) }
        Box(
            // El toque vacío evita que un roce en la barra mueva el canal que pasa por debajo.
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { height = it.height }.liquidGlass(backdrop).pointerInput(Unit) {},
            content = dock,
        )
    }
}

/** Avisa a [backdrop] mientras este contenido esté en pantalla y quepa entero encima de la barra. */
@Composable
fun FitsAboveDock(backdrop: GlassBackdrop?, fits: Boolean) {
    if (backdrop != null) DisposableEffect(backdrop, fits) {
        backdrop.crossed = !fits
        onDispose { backdrop.crossed = true }
    }
}
