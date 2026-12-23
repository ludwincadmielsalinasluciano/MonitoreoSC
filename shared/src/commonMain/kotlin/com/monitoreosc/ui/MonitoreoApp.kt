package com.monitoreosc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.engine.AudioDevice
import com.monitoreosc.engine.CpuBenchResult
import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.engine.OutputMetrics
import com.monitoreosc.engine.PlatformNetwork
import com.monitoreosc.engine.WifiProbeStats
import com.monitoreosc.net.WifiProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val BgDeep = Color(0xFF101215)
private val PanelBg = Color(0xFF191C21)
private val PanelBorder = Color(0xFF2A2F38)
private val AccentGreen = Color(0xFF2ECC71)
private val AccentAmber = Color(0xFFF39C12)
private val AccentRed = Color(0xFFE74C3C)
private val AccentCyan = Color(0xFF26C6DA)
private val TextMuted = Color(0xFF9AA3B2)

private val MonitoreoColors = darkColorScheme(
    primary = AccentGreen,
    onPrimary = Color(0xFF0A140E),
    background = BgDeep,
    surface = PanelBg,
    onBackground = Color(0xFFECEFF4),
    onSurface = Color(0xFFECEFF4),
    error = AccentRed,
)

@Composable
fun MonitoreoApp() {
    MaterialTheme(colorScheme = MonitoreoColors) {
        var selectedTab by remember { mutableIntStateOf(0) }
        val nativeOk = remember { NativeEngine.isAvailable() }

        Surface(modifier = Modifier.fillMaxSize(), color = BgDeep) {
            Column(modifier = Modifier.fillMaxSize()) {
                HeaderBar(nativeOk = nativeOk, selectedTab = selectedTab, onSelect = { selectedTab = it })
                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                    when (selectedTab) {
                        0 -> AudioLatencyTab(nativeOk)
                        1 -> WifiProbeTab()
                        else -> CpuBenchTab(nativeOk)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderBar(nativeOk: Boolean, selectedTab: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0B0D10))
            .border(1.dp, PanelBorder)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text("MonitoreoSC", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                if (nativeOk) "Centro de Evaluación Fase 0 · Motor nativo listo" else "Motor nativo no disponible",
                fontSize = 12.sp,
                color = if (nativeOk) AccentGreen else AccentRed,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TabChip("0.1 Audio y Latencia", selectedTab == 0) { onSelect(0) }
            TabChip("0.2 Red WiFi UDP", selectedTab == 1) { onSelect(1) }
            TabChip("0.4 CPU + Opus", selectedTab == 2) { onSelect(2) }
        }
    }
}

@Composable
private fun TabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) AccentGreen else PanelBg
    val fg = if (selected) Color(0xFF07130C) else Color(0xFFD8DEE9)
    Box(
        modifier = Modifier
            .background(bg, RoundedCornerShape(8.dp))
            .border(1.dp, if (selected) AccentGreen else PanelBorder, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

@Composable
private fun AudioLatencyTab(nativeOk: Boolean) {
    var outputs by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var inputs by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedOutId by remember { mutableStateOf("") }
    var exclusiveMode by remember { mutableStateOf(false) }
    var streamOpen by remember { mutableStateOf(false) }
    var toneEnabled by remember { mutableStateOf(false) }
    var metrics by remember { mutableStateOf(OutputMetrics()) }
    var statusMsg by remember { mutableStateOf("Pulsa 'Actualizar' o 'Abrir salida' para medir latencia.") }

    fun refreshDevices() {
        outputs = NativeEngine.listOutputDevices()
        inputs = NativeEngine.listInputDevices()
        if (selectedOutId.isEmpty()) {
            selectedOutId = outputs.firstOrNull { it.isDefault }?.id ?: outputs.firstOrNull()?.id.orEmpty()
        }
    }

    LaunchedEffect(nativeOk) {
        if (nativeOk) refreshDevices()
    }

    LaunchedEffect(streamOpen) {
        while (streamOpen) {
            metrics = NativeEngine.readOutputMetrics()
            delay(200)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            NativeEngine.setTestTone(false)
            NativeEngine.closeTestOutput()
        }
    }

    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(modifier = Modifier.weight(1.1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelCard("Entradas / Captura (verificar canales USB reales)") {
                if (inputs.isEmpty()) {
                    Text("No se detectaron entradas.", color = TextMuted, fontSize = 13.sp)
                } else {
                    LazyColumn(modifier = Modifier.height(170.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(inputs) { dev ->
                            val isMulti = dev.maxChannels > 2
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF12151A), RoundedCornerShape(6.dp))
                                    .border(1.dp, PanelBorder, RoundedCornerShape(6.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        (if (dev.isDefault) "★ " else "") + dev.name,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text("Máx. ${dev.nativeSampleRate} Hz", fontSize = 11.sp, color = TextMuted)
                                }
                                Badge(
                                    "${dev.maxChannels} ch",
                                    if (isMulti) AccentGreen else AccentAmber,
                                )
                            }
                        }
                    }
                }
            }

            PanelCard("Salidas disponibles (elige dónde medir 0.1)") {
                LazyColumn(modifier = Modifier.weight(1f, fill = false).height(210.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(outputs) { dev ->
                        val active = dev.id == selectedOutId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (active) Color(0xFF183024) else Color(0xFF12151A), RoundedCornerShape(6.dp))
                                .border(1.dp, if (active) AccentGreen else PanelBorder, RoundedCornerShape(6.dp))
                                .clickable { selectedOutId = dev.id }
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (if (dev.isDefault) "★ " else "") + dev.name,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${dev.maxChannels} ch", fontSize = 12.sp, color = TextMuted)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { refreshDevices() }) { Text("Actualizar") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = exclusiveMode, onCheckedChange = { exclusiveMode = it })
                        Text("Intentar Exclusive", fontSize = 12.sp)
                    }
                }
            }
        }

        Column(modifier = Modifier.weight(0.9f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelCard("Medición en vivo — Criterio Fase 0.1 (≤ 20 ms)") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = nativeOk && !streamOpen,
                        onClick = {
                            val code = NativeEngine.openTestOutput(selectedOutId, 0, exclusiveMode)
                            if (code == 0) {
                                streamOpen = true
                                metrics = NativeEngine.readOutputMetrics()
                                statusMsg = "Flujo abierto correctamente."
                            } else {
                                statusMsg = "No se pudo abrir salida (código $code)."
                            }
                        },
                    ) { Text("Abrir salida") }

                    OutlinedButton(
                        enabled = streamOpen,
                        onClick = {
                            toneEnabled = false
                            NativeEngine.setTestTone(false)
                            NativeEngine.closeTestOutput()
                            streamOpen = false
                            statusMsg = "Flujo cerrado."
                        },
                    ) { Text("Cerrar") }

                    Button(
                        enabled = streamOpen,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (toneEnabled) AccentAmber else Color(0xFF2C3440),
                            contentColor = Color.White,
                        ),
                        onClick = {
                            toneEnabled = !toneEnabled
                            NativeEngine.setTestTone(toneEnabled)
                        },
                    ) { Text(if (toneEnabled) "Apagar 440 Hz" else "Tono 440 Hz") }
                }

                Spacer(Modifier.height(14.dp))
                val latStr = if (metrics.latencyMillis > 0) fmt(metrics.latencyMillis, 2) + " ms" else "—"
                val latColor = when {
                    metrics.latencyMillis <= 0 -> TextMuted
                    metrics.passesPhase01 -> AccentGreen
                    else -> AccentRed
                }

                Text("Latencia estimada", fontSize = 12.sp, color = TextMuted)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(latStr, fontSize = 36.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = latColor)
                    if (metrics.latencyMillis > 0) {
                        Badge(if (metrics.passesPhase01) "APRUEBA ≤ 20 ms" else "ALTA > 20 ms", latColor)
                    }
                }

                Spacer(Modifier.height(12.dp))
                MetricRow("API / Modo", "${metrics.apiLabel} · ${metrics.sharingLabel}")
                MetricRow("Frecuencia", if (metrics.sampleRate > 0) "${metrics.sampleRate} Hz" else "—")
                MetricRow("Canales", if (metrics.channelCount > 0) "${metrics.channelCount}" else "—")
                MetricRow("Burst / Buffer", "${metrics.framesPerBurst} / ${metrics.bufferSizeFrames} frames")
                MetricRow("Underruns (xruns)", if (metrics.xRunCount >= 0) "${metrics.xRunCount}" else "No reportado")
                MetricRow("Callbacks", "${metrics.callbackCount}")
                Spacer(Modifier.height(8.dp))
                Text(statusMsg, fontSize = 12.sp, color = AccentCyan)
            }
        }
    }
}

@Composable
private fun WifiProbeTab() {
    val scope = rememberCoroutineScope()
    val probe = remember { WifiProbe() }
    val localIps = remember { PlatformNetwork.localIpv4Addresses() }

    var targetIp by remember { mutableStateOf("192.168.1.100") }
    var portText by remember { mutableStateOf(WifiProbe.DEFAULT_PORT.toString()) }
    var secondsText by remember { mutableStateOf("60") }
    var musiciansText by remember { mutableStateOf("1") }
    var stats by remember { mutableStateOf(WifiProbeStats()) }

    DisposableEffect(Unit) {
        onDispose { probe.cancel() }
    }

    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelCard("Configuración Prueba 0.2 (UDP 2.5 ms + copia N-1)") {
                Text(
                    "IPs locales detectadas: ${if (localIps.isEmpty()) "ninguna" else localIps.joinToString(", ")}",
                    fontSize = 12.sp,
                    color = AccentCyan,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = targetIp,
                    onValueChange = { targetIp = it.trim() },
                    label = { Text("IP destino (para modo Emisor)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter(Char::isDigit) },
                        label = { Text("Puerto UDP") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = secondsText,
                        onValueChange = { secondsText = it.filter(Char::isDigit) },
                        label = { Text("Segundos (600 = 10 min)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = musiciansText,
                        onValueChange = { musiciansText = it.filter(Char::isDigit) },
                        label = { Text("Mezclas") },
                        singleLine = true,
                        modifier = Modifier.weight(0.7f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !stats.running,
                        onClick = {
                            val port = portText.toIntOrNull() ?: WifiProbe.DEFAULT_PORT
                            val secs = secondsText.toIntOrNull() ?: 60
                            scope.launch {
                                val release = PlatformNetwork.acquireLowLatencyWifiLock()
                                stats = WifiProbeStats(running = true, mode = "Receptor", statusText = "Escuchando en :$port...")
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        probe.runReceiver(port, secs) { s -> stats = s }
                                    }.getOrElse { e ->
                                        WifiProbeStats(running = false, statusText = "Error: ${e.message}")
                                    }
                                }
                                release()
                                stats = result
                            }
                        },
                    ) { Text("Iniciar Receptor") }

                    Button(
                        enabled = !stats.running,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color(0xFF061619)),
                        onClick = {
                            val port = portText.toIntOrNull() ?: WifiProbe.DEFAULT_PORT
                            val secs = secondsText.toIntOrNull() ?: 60
                            val mus = musiciansText.toIntOrNull() ?: 1
                            scope.launch {
                                val release = PlatformNetwork.acquireLowLatencyWifiLock()
                                stats = WifiProbeStats(running = true, mode = "Emisor", statusText = "Enviando a $targetIp:$port...")
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        probe.runSender(targetIp, port, secs, mus) { s -> stats = s }
                                    }.getOrElse { e ->
                                        WifiProbeStats(running = false, statusText = "Error: ${e.message}")
                                    }
                                }
                                release()
                                stats = result
                            }
                        },
                    ) { Text("Iniciar Emisor") }

                    OutlinedButton(
                        enabled = stats.running,
                        onClick = { probe.cancel() },
                    ) { Text("Detener") }
                }
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelCard("Resultados en vivo — Meta: pérdida < 0.1 % y p99.9 ≤ 10 ms") {
                Text(stats.statusText, fontSize = 13.sp, color = AccentCyan)
                Spacer(Modifier.height(10.dp))
                MetricRow("Modo", stats.mode.ifEmpty { "—" })
                MetricRow("Enviados / Recibidos", "${stats.packetsSent} / ${stats.packetsReceived}")
                MetricRow("Pérdida bruta", "${fmt(stats.grossLossPct, 4)} % (${stats.grossLost})")
                MetricRow("Recuperadas por N-1", "${stats.recoveredByN1}")
                MetricRow("Pérdida final", "${fmt(stats.finalLossPct, 4)} % (${stats.finalLost})")
                MetricRow("Variación media", "${fmt(stats.meanJitterMs, 3)} ms")
                MetricRow("Variación p99.9", "${fmt(stats.p999JitterMs, 3)} ms (máx ${fmt(stats.maxJitterMs, 3)} ms)")
                if (!stats.running && stats.packetsReceived > 0) {
                    Spacer(Modifier.height(10.dp))
                    Badge(
                        if (stats.passesPhase02) "APRUEBA FASE 0.2" else "NO APRUEBA FASE 0.2",
                        if (stats.passesPhase02) AccentGreen else AccentRed,
                    )
                }
            }
        }
    }
}

@Composable
private fun CpuBenchTab(nativeOk: Boolean) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<CpuBenchResult>>(emptyList()) }
    var status by remember { mutableStateOf("Presupuesto por bloque (128 muestras @ 48 kHz) = 2.667 ms") }

    fun runBench(pairs: List<Pair<Int, Int>>, durationMs: Int) {
        if (!nativeOk || running) return
        running = true
        status = "Midiendo CPU de 1 núcleo + Opus 2.5 ms..."
        scope.launch {
            val collected = mutableListOf<CpuBenchResult>()
            withContext(Dispatchers.Default) {
                for ((ch, mus) in pairs) {
                    for (mode in 0..2) {
                        NativeEngine.runCpuBenchmark(ch, mus, durationMs, mode)?.let { collected.add(it) }
                    }
                }
            }
            results = collected
            running = false
            val official = collected.firstOrNull { it.channels == 16 && it.musicians == 4 && it.mode == 1 }
            status = if (official != null) {
                "16×4 DSP compartido + Opus: ${fmt(official.meanCorePercent, 1)} % de 1 núcleo (${if (official.passesPhase04) "APRUEBA" else "REVISAR"})"
            } else {
                "Benchmark finalizado."
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PanelCard("Benchmark Fase 0.4 — Meta 16×4: < 50 % de 1 núcleo y 0 cortes > 2.667 ms") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = nativeOk && !running,
                    onClick = { runBench(listOf(16 to 4), 2500) },
                ) { Text("Prueba Oficial 0.4 (16×4)") }

                OutlinedButton(
                    enabled = nativeOk && !running,
                    onClick = { runBench(listOf(8 to 4, 16 to 4, 16 to 8, 32 to 8, 32 to 16), 1500) },
                ) { Text("Matriz completa (rápida)") }

                Text(status, fontSize = 12.sp, color = AccentCyan)
            }
        }

        PanelCard("Resultados") {
            if (results.isEmpty()) {
                Text("Ejecuta una prueba para medir en este equipo. Para PCs viejas usa también phase0_cpu_bench.exe sin instalar nada.", color = TextMuted, fontSize = 13.sp)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(results) { r ->
                        val color = when {
                            r.overruns > 0 || r.meanCorePercent >= 50.0 -> AccentRed
                            r.meanCorePercent >= 30.0 -> AccentAmber
                            else -> AccentGreen
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF12151A), RoundedCornerShape(6.dp))
                                .border(1.dp, PanelBorder, RoundedCornerShape(6.dp))
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1.3f)) {
                                Text("${r.channels} × ${r.musicians} · ${r.modeLabel}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(
                                    "p99.9 ${fmt(r.p999BlockMs, 2)} ms · máx ${fmt(r.maxBlockMs, 2)} ms · cortes ${r.overruns}",
                                    fontSize = 11.sp,
                                    color = TextMuted,
                                )
                            }
                            if (r.opusBitrateKbps > 0) {
                                Text("${fmt(r.opusBitrateKbps, 0)} kbps", fontSize = 11.sp, color = TextMuted, modifier = Modifier.padding(end = 12.dp))
                            }
                            Badge("${fmt(r.meanCorePercent, 1)} %", color)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PanelBg, RoundedCornerShape(10.dp))
            .border(1.dp, PanelBorder, RoundedCornerShape(10.dp))
            .padding(14.dp),
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 13.sp, color = TextMuted)
        Text(value, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = Color.White)
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

private fun fmt(v: Double, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", v)
