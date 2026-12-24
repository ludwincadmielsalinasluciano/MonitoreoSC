package com.monitoreosc.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.SystemFont
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

private const val LENS = """
uniform shader content;
uniform float2 glass;
uniform float pad;
uniform float radius;
uniform float bevel;
uniform float refraction;

float edge(float2 p) {
    float2 q = abs(p) - glass * 0.5 + radius;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

half4 main(float2 xy) {
    float2 p = xy - pad - glass * 0.5;
    float t = clamp(1.0 + edge(p) / bevel, 0.0, 1.0);
    if (t <= 0.0) return content.eval(xy);
    float2 slope = float2(edge(p + float2(1.0, 0.0)) - edge(p - float2(1.0, 0.0)),
                          edge(p + float2(0.0, 1.0)) - edge(p - float2(0.0, 1.0)));
    float2 outward = slope / max(length(slope), 0.0001);
    // Perfil circular: plano al centro y cada vez más curvo hacia el borde.
    float2 bend = outward * (1.0 - sqrt(max(1.0 - t * t, 0.0))) * refraction;
    // Dispersión leve: cada color se curva un poco distinto, como en un vidrio real.
    half4 mid = content.eval(xy - bend);
    return half4(content.eval(xy - bend * 0.90).r, mid.g, content.eval(xy - bend * 1.10).b, mid.a);
}
"""

private val lensEffect: RuntimeEffect? by lazy { runCatching { RuntimeEffect.makeForShader(LENS) }.getOrNull() }

actual fun glassLens(glass: Size, pad: Float, radius: Float, blur: Float, bevel: Float, refraction: Float): RenderEffect? {
    val effect = lensEffect ?: return null
    return runCatching {
        val builder = RuntimeShaderBuilder(effect).apply {
            uniform("glass", glass.width, glass.height)
            uniform("pad", pad)
            uniform("radius", radius)
            uniform("bevel", bevel)
            uniform("refraction", refraction)
        }
        ImageFilter.makeRuntimeShader(builder, "content", ImageFilter.makeBlur(blur, blur, FilterTileMode.CLAMP))
            .asComposeRenderEffect()
    }.getOrNull()
}

/** Primera familia instalada de la lista, con sus pesos; si no hay ninguna, [fallback]. */
@OptIn(ExperimentalTextApi::class)
private fun installedFamily(vararg names: String, fallback: FontFamily): FontFamily {
    val name = names.firstOrNull { runCatching { FontMgr.default.matchFamily(it).count() > 0 }.getOrDefault(false) }
        ?: return fallback
    val weights = listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
    return FontFamily(weights.map { SystemFont(name, it) })
}

actual val StageUiFont: FontFamily by lazy {
    installedFamily("Segoe UI Variable Text", "Segoe UI", fallback = FontFamily.Default)
}

// Bahnschrift (DIN) viene con Windows 10 y 11: no hace falta incluir ni descargar fuentes.
actual val StageNumberFont: FontFamily by lazy {
    installedFamily("Bahnschrift", "Segoe UI", fallback = FontFamily.Monospace)
}

internal actual fun ImageBitmap.freeze(): ImageBitmap = also { it.asSkiaBitmap().setImmutable() }
