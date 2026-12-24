package com.monitoreosc.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.text.font.FontFamily

/** Tipografía general de la interfaz. */
expect val StageUiFont: FontFamily

/** Tipografía técnica (tipo DIN) para dB, tiempos y demás lecturas; las cifras no "bailan". */
expect val StageNumberFont: FontFamily

/**
 * Lente de cristal líquido: desenfoca lo que hay detrás y lo curva cerca del borde, como un vidrio
 * grueso. Todas las medidas van en píxeles.
 *
 * @param glass tamaño de la pieza de cristal.
 * @param pad margen dibujado alrededor, para que el desenfoque no se corte en los bordes.
 * @param bevel ancho de la zona curva.
 * @param refraction cuánto se desplaza la imagen en el borde.
 * @return null si el equipo no lo admite: la pieza queda casi opaca, sin lente.
 */
expect fun glassLens(glass: Size, pad: Float, radius: Float, blur: Float, bevel: Float, refraction: Float): RenderEffect?

/** Deja la imagen lista para dibujarse muchas veces sin volver a copiarla a la tarjeta gráfica. */
internal expect fun ImageBitmap.freeze(): ImageBitmap
