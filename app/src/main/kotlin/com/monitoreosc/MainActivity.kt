package com.monitoreosc

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private lateinit var lowLatencyLock: WifiLowLatencyLock

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Mantener pantalla encendida para permitir WiFi de baja latencia en pruebas 0.1/0.2.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lowLatencyLock = WifiLowLatencyLock(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF101215))) {
                AndroidPhase0Screen(lowLatencyLock)
            }
        }
    }
}

@Composable
private fun AndroidPhase0Screen(lock: WifiLowLatencyLock) {
    var lockActive by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { lock.release() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101215))
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("MonitoreoSC — Android (Fase 0)", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(8.dp))
        Text(
            "Listo para enlazar libmonitoreo_engine.so (Oboe + Opus) cuando se instale el Android SDK/NDK.",
            fontSize = 14.sp,
            color = Color(0xFF9AA3B2),
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = {
            if (lockActive) {
                lock.release()
                lockActive = false
            } else {
                lock.acquire()
                lockActive = true
            }
        }) {
            Text(if (lockActive) "Liberar WiFi baja latencia" else "Activar WiFi baja latencia")
        }
    }
}
