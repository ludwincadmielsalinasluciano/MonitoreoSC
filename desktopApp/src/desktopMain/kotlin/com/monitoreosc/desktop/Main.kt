package com.monitoreosc.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.monitoreosc.ui.MonitoreoApp

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "MonitoreoSC — Evaluación Fase 0",
        state = rememberWindowState(width = 1120.dp, height = 740.dp),
    ) {
        MonitoreoApp()
    }
}
