package com.monitoreosc.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser

// Trazos de desktopApp/icono/MonitoreoSC.svg en una cuadrícula de 100 x 100. Salen de Prueba/marca/marca.py: si el
// logo cambia, hay que copiarlos otra vez de ahí.
private val headphones by lazy { brandPath("M14,56L14,47.5A36,36 0 0 1 86,47.5L86,56L77.5,56L77.5,47.5A27.5,27.5 0 0 0 22.5,47.5L22.5,56ZM17.5,50L19.5,50A7.5,7.5 0 0 1 27,57.5L27,75.5A7.5,7.5 0 0 1 19.5,83L17.5,83A7.5,7.5 0 0 1 10,75.5L10,57.5A7.5,7.5 0 0 1 17.5,50ZM80.5,50L82.5,50A7.5,7.5 0 0 1 90,57.5L90,75.5A7.5,7.5 0 0 1 82.5,83L80.5,83A7.5,7.5 0 0 1 73,75.5L73,57.5A7.5,7.5 0 0 1 80.5,50Z") }
private val monogram by lazy { brandPath("M50.1,54.75L38.98,54.75A6.41,6.41 0 0 0 38.98,67.56L42.57,67.56A1.28,1.28 0 0 1 42.57,70.12L33.7,70.12L31.45,75.25L42.57,75.25A6.41,6.41 0 0 0 42.57,62.44L38.98,62.44A1.28,1.28 0 0 1 38.98,59.88L47.85,59.88ZM68.55,54.75L61.69,54.75A10.25,10.25 0 0 0 51.44,65A10.25,10.25 0 0 0 61.69,75.25L68.55,75.25L66.3,70.12L61.69,70.12A5.12,5.12 0 0 1 56.56,65A5.12,5.12 0 0 1 61.69,59.88L66.3,59.88Z") }

private fun brandPath(d: String) = PathParser().parsePathString(d).toPath()

/** Violeta: el color de MonitoreoSC entre los programas de la casa. */
val BrandColor = Color(0xFFA07CFF)

/** Logo de la app sin la placa: audífonos con el monograma SC en medio. */
fun DrawScope.drawBrand(body: Color = BrandColor) {
    scale(size.minDimension / 100f, Offset.Zero) {
        drawPath(headphones, body)
        drawPath(monogram, StagePalette.TextCritical)
    }
}
