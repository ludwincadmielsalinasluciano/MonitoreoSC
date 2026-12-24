package com.monitoreosc.ui

import androidx.compose.ui.graphics.ImageBitmap
import android.os.Build
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.text.font.FontFamily

actual val StageUiFont: FontFamily = FontFamily.Default
actual val StageNumberFont: FontFamily = FontFamily.Default

/** Solo el desenfoque, sin curvar los bordes: es lo que la tarjeta gráfica de un teléfono modesto hace sin esfuerzo. */
actual fun glassLens(glass: Size, pad: Float, radius: Float, blur: Float, bevel: Float, refraction: Float): RenderEffect? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BlurEffect(blur * 1.5f, blur * 1.5f, TileMode.Clamp) else null

internal actual fun ImageBitmap.freeze(): ImageBitmap = also { it.prepareToDraw() }
