package com.monitoreosc.desktop

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import com.monitoreosc.ui.StagePalette
import com.monitoreosc.ui.drawBrand
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout

private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
private const val DWMWA_CAPTION_COLOR = 35 // Windows 11; en Windows 10 se ignora.

/**
 * Pinta la barra de título de Windows del mismo negro carbón que la app. Es solo estética: si el
 * sistema no lo admite, la ventana queda con la barra normal.
 */
internal fun darkenTitleBar(windowHandle: Long) {
    if (windowHandle == 0L) return
    runCatching {
        Arena.ofConfined().use { arena ->
            val dwm = SymbolLookup.libraryLookup("dwmapi", arena)
            val setAttribute = Linker.nativeLinker().downcallHandle(
                dwm.find("DwmSetWindowAttribute").orElseThrow(),
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                ),
            )
            val value = arena.allocate(ValueLayout.JAVA_INT)
            fun set(attribute: Int, data: Int) {
                value.set(ValueLayout.JAVA_INT, 0L, data)
                setAttribute.invokeWithArguments(MemorySegment.ofAddress(windowHandle), attribute, value, 4)
            }
            set(DWMWA_USE_IMMERSIVE_DARK_MODE, 1)
            set(DWMWA_CAPTION_COLOR, 0x00100D0B) // 0x00BBGGRR = StagePalette.Canvas
        }
    }
}

/** Icono de la ventana y de la barra de tareas: los tres faders de la marca. */
internal object BrandIcon : Painter() {
    override val intrinsicSize = Size(256f, 256f)

    override fun DrawScope.onDraw() {
        drawRoundRect(StagePalette.Panel, cornerRadius = CornerRadius(size.width * 0.22f))
        drawBrand()
    }
}
