package com.monitoreosc.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.server.ShowStore
import com.monitoreosc.ui.MainButton
import com.monitoreosc.ui.MscTheme
import com.monitoreosc.ui.MusicianRuntime
import com.monitoreosc.ui.QuietButton
import com.monitoreosc.ui.ServerApp
import com.monitoreosc.ui.ServerRuntime
import com.monitoreosc.ui.ServerSection
import com.monitoreosc.ui.Hint
import com.monitoreosc.ui.SheetDialog
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import javax.swing.JOptionPane
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val store = ShowStore()
    val problem = when {
        !NativeEngine.isAvailable() -> "No se pudo cargar el motor de audio. Reinstala MonitoreoSC en un Windows de 64 bits."
        !runCatching { store.claim() }.getOrDefault(false) -> "MonitoreoSC ya está abierto, o no se puede escribir en ${store.root}."
        else -> null
    }
    if (problem != null) {
        JOptionPane.showMessageDialog(null, problem, "MonitoreoSC", JOptionPane.WARNING_MESSAGE)
        exitProcess(1)
    }
    val server = ServerRuntime(store = store)
    // Para que la PC del escenario quede lista sola al encenderla: MonitoreoSC.exe --iniciar
    if ("--iniciar" in args) server.io { server.hub.start() }
    val section = args.firstOrNull { it.startsWith("--seccion=") }?.substringAfter('=')
        ?.let { name -> ServerSection.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }

    application {
        var closing by remember { mutableStateOf(false) }
        fun quit() {
            if (MusicianRuntime.session.ui.value.status != LinkStatus.Idle) MusicianRuntime.session.disconnect()
            server.close()
            exitApplication()
        }
        Window(
            onCloseRequest = { if (server.engine.stats().activeMusicians > 0) closing = true else quit() },
            title = "MonitoreoSC",
            state = rememberWindowState(size = remember { startSize() }),
        ) {
            // La interfaz se encoge entera, así que cabe en una ventana más chica que antes.
            window.minimumSize = Dimension(800, 540)
            LaunchedEffect(window) {
                window.iconImages = windowIcons
                darkenTitleBar(window.windowHandle)
            }
            ServerApp(server, section ?: ServerSection.Stage)
            if (closing) MscTheme {
                SheetDialog("Hay músicos escuchando", { closing = false }) {
                    Hint("Si cierras la app, se quedan sin monitores.")
                    MainButton("Cerrar de todos modos", { quit() }, danger = true)
                    QuietButton("Seguir abierta", { closing = false })
                }
            }
        }
    }
}

/** Abre amplia, pero siempre dentro de la pantalla y sin tapar la barra de tareas. */
private fun startSize(): DpSize {
    val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    return DpSize(minOf(1440, screen.width - 60).dp, minOf(900, screen.height - 40).dp)
}
