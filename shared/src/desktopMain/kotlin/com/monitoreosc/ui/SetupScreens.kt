package com.monitoreosc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.engine.AudioDevice
import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.server.CableKind
import com.monitoreosc.server.HubState
import com.monitoreosc.server.RunState
import com.monitoreosc.server.ServerStats
import com.monitoreosc.server.ShowStore
import com.monitoreosc.server.ShowVersion
import com.monitoreosc.server.SourceKind
import com.monitoreosc.server.WifiAnalyzer
import com.monitoreosc.server.WifiReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun BoardsScreen(state: HubState) {
    val server = LocalServer.current
    var name by remember(state.boardName) { mutableStateOf(state.boardName) }
    var opened by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var trash by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(state.boards, state.show) { trash = withContext(Dispatchers.IO) { server.store.deletedShows() } }

    Panes(first = {
        Panel(Modifier.fillMaxWidth(), "Tableros") {
            if (state.boards.isEmpty()) Hint("Todavía no guardas ninguno.")
            state.boards.forEach { b ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(b + if (b == state.boardName) "  (en uso)" else "", Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (b == state.boardName) Msc.touch else Msc.text)
                    if (deleting == b) {
                        MainButton("Borrar", { deleting = null; server.io { server.hub.deleteBoard(b) } }, danger = true)
                        QuietButton("No", { deleting = null })
                    } else {
                        QuietButton("Borrar", { deleting = b })
                        QuietButton("Versiones", { opened = if (opened == b) null else b })
                        MainButton("Usar", { server.io { server.hub.loadBoard(b) } })
                    }
                }
                if (opened == b) Versions(b)
            }
            QuietButton("Empezar uno nuevo", { server.io { server.hub.newBoard() } })
            Hint("Al cambiar de tablero nadie se desconecta, y lo que estaba en uso queda en Recuperar.")
        }
    }, second = {
        Panel(Modifier.fillMaxWidth(), "Guardar lo que hay ahora") {
            Hint("Un tablero guarda canales, grupos, efectos y la mezcla de cada músico. Además, todo se guarda solo mientras trabajas.")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Nombre del tablero", name, Modifier.weight(1f), "Domingo, concierto…") { name = it }
                MainButton(if (ShowStore.safeFileName(name) in state.boards) "Actualizar" else "Guardar", { server.io { server.hub.saveBoard(name) } }, enabled = name.isNotBlank())
            }
        }
        if (trash.isNotEmpty()) Panel(Modifier.fillMaxWidth(), "Recuperar") {
            trash.forEach { b ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(b, Modifier.weight(1f), fontSize = 16.sp, color = Msc.text)
                    QuietButton("Ver", { opened = if (opened == b) null else b })
                }
                if (opened == b) Versions(b)
            }
        }
        Hint("Se guardan en ${server.store.root}. Si esa carpeta está en OneDrive, ya tienes copia en la nube.")
    })
}

private val whenSaved = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.forLanguageTag("es"))

@Composable
private fun Versions(name: String) {
    val server = LocalServer.current
    var list by remember { mutableStateOf<List<ShowVersion>?>(null) }
    LaunchedEffect(name) { list = withContext(Dispatchers.IO) { server.store.versions(name) } }
    if (list?.isEmpty() == true) Hint("No hay versiones anteriores.")
    list?.forEach { v ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint(v.savedAt.format(whenSaved), Modifier.weight(1f))
            QuietButton("Usar esta", { server.io { server.hub.loadVersion(name, v) } })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OutputsScreen(state: HubState, stats: ServerStats) {
    val server = LocalServer.current
    val s = state.settings
    val idle = state.run == RunState.Stopped
    var outputs by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    LaunchedEffect(Unit) { outputs = withContext(Dispatchers.IO) { NativeEngine.listOutputDevices() } }
    Panes(first = {
        Panel(Modifier.fillMaxWidth(), "Audífonos por cable") {
            Hint("La mezcla sale por las salidas físicas de una interfaz hacia un amplificador de audífonos. El retraso del WiFi y del teléfono desaparece, y sirve con iPhone: el teléfono solo mueve los controles.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CableKind.entries.filter { it != CableKind.SameAsio || s.source == SourceKind.Asio }.forEach { k ->
                    Choice(k.label, s.cable == k) { if (idle) server.hub.updateSettings { it.copy(cable = k) } }
                }
            }
            if (s.cable == CableKind.Wasapi) {
                Picker("Equipo de salida", outputs, outputs.firstOrNull { it.id == s.cableDeviceId }, { "${it.name} · ${it.maxChannels} salidas" }, Modifier.fillMaxWidth(), idle) { d -> server.hub.updateSettings { it.copy(cableDeviceId = d.id) } }
            }
            if (s.cable != CableKind.None) {
                Hint("Después, en Músicos, elige qué par de salidas usa cada uno.")
                if (state.running) Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                    Reading("Pares disponibles", "${stats.cablePairs}")
                    Reading("Retraso de salida", String.format(Locale.US, "%.1f ms", stats.cableLatencyMs))
                    Reading("Cortes", "${stats.cableUnderruns}", color = if (stats.cableUnderruns > 0) Msc.alert else Msc.critical)
                }
            }
            if (!idle) Hint("Detén el servidor para cambiar esto.")
        }
    }, second = {
        Panel(Modifier.fillMaxWidth(), "Calidad por la red") {
            SwitchRow("Sin compresión", s.uncompressed, hint = "Quita 5 ms de retraso, pero usa ocho veces más red. Solo con un router muy bueno y pocos músicos.", enabled = idle) { on -> server.hub.updateSettings { it.copy(uncompressed = on) } }
            if (!s.uncompressed) {
                Picker("Calidad de cada mezcla", listOf(96_000, 128_000, 160_000, 192_000, 256_000), s.bitrate, { "${it / 1000} kbps" + if (it == 160_000) " (recomendada)" else "" }, Modifier.fillMaxWidth(), idle) { v -> server.hub.updateSettings { it.copy(bitrate = v) } }
                Picker("Esfuerzo del procesador", listOf(0, 3, 5, 8, 10), s.complexity, { when (it) { 0 -> "Mínimo, para PCs viejas"; 3 -> "Bajo"; 5 -> "Normal"; 8 -> "Alto"; else -> "Máximo" } }, Modifier.fillMaxWidth(), idle) { v -> server.hub.updateSettings { it.copy(complexity = v) } }
            }
        }
    })
}

@Composable
fun NetworkScreen(state: HubState) {
    val server = LocalServer.current
    var report by remember { mutableStateOf<Result<WifiReport>?>(null) }
    var busy by remember { mutableStateOf(false) }
    Panes(first = {
        Panel(Modifier.fillMaxWidth(), "Buscar el canal más libre") {
            Hint("Mira qué redes hay alrededor y te dice qué canal de 5 GHz conviene poner en el router. Hazlo en el lugar del ensayo.")
            MainButton(if (busy) "Buscando…" else "Analizar", {
                busy = true
                server.io { report = WifiAnalyzer.analyze(); busy = false }
            }, enabled = !busy)
            report?.exceptionOrNull()?.let { Hint(it.message.orEmpty(), color = Msc.alert) }
            report?.getOrNull()?.let { r ->
                Text(r.advice, fontSize = 16.sp, lineHeight = 22.sp, color = Msc.critical)
                val max = r.scores.maxOf { it.busy }.coerceAtLeast(100)
                r.scores.distinctBy { (it.channel - 36) / 16 }.forEach { c ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Canales ${c.channel} a ${c.channel + 12}", Modifier.width(140.dp), fontSize = 14.sp, color = Msc.text)
                        Busy(c.busy.toFloat() / max, Modifier.weight(1f).height(10.dp))
                        Hint(if (c.networks == 1) "1 red" else "${c.networks} redes", Modifier.width(64.dp))
                    }
                }
            }
        }
        report?.getOrNull()?.let { r ->
            Panel(Modifier.fillMaxWidth(), "Redes vecinas") {
                r.networks.take(20).forEach { n ->
                    Row {
                        Text(n.ssid.ifBlank { "(sin nombre)" }, Modifier.weight(1f), fontSize = 14.sp, color = Msc.text, maxLines = 1)
                        Hint("Canal ${n.channel} · ${if (n.ghz5) "5 GHz" else "2.4 GHz"} · ${n.signal} %")
                    }
                }
            }
        }
    }, second = {
        Panel(Modifier.fillMaxWidth(), "Para una red sin cortes") {
            listOf(
                "Conecta esta PC al router con cable, no por WiFi.",
                "Usa un router solo para monitores, en 5 GHz y con ancho de canal de 40 MHz. No necesita internet.",
                "Ponlo en alto y a la vista de los músicos. El cuerpo de la gente bloquea los 5 GHz.",
                "Con más de 8 músicos, reparte los teléfonos entre dos routers conectados por cable, cada uno en un canal distinto.",
                "Si Windows pregunta por el firewall, permite MonitoreoSC en redes privadas.",
            ).forEach { Hint("•  $it", color = Msc.text) }
            Hint("Audio: UDP ${server.engine.port().takeIf { it > 0 } ?: state.settings.udpPort}. Control: TCP ${state.httpPort}. Búsqueda: UDP 9941.")
        }
    })
}

/** Cuánto se usa un canal: verde libre, amarillo a medias, rojo lleno. */
@Composable
private fun Busy(fraction: Float, modifier: Modifier) = androidx.compose.foundation.Canvas(modifier) {
    val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
    drawRoundRect(StagePalette.MeterBlack, cornerRadius = r)
    val tone = if (fraction < 0.35f) StagePalette.MeterLow else if (fraction < 0.70f) StagePalette.MeterMid else StagePalette.MeterPeak
    if (fraction > 0f) drawRoundRect(tone, size = androidx.compose.ui.geometry.Size(size.width * fraction.coerceIn(0f, 1f), size.height), cornerRadius = r)
}
