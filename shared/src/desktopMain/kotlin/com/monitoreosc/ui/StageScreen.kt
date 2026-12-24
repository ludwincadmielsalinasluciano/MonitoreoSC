package com.monitoreosc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.engine.AudioDevice
import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.server.AsioDriver
import com.monitoreosc.server.ControlServer
import com.monitoreosc.server.HubState
import com.monitoreosc.server.JoinCode
import com.monitoreosc.server.LanAddress
import com.monitoreosc.server.LanAddresses
import com.monitoreosc.server.NativeServer
import com.monitoreosc.server.RunState
import com.monitoreosc.server.ServerStats
import com.monitoreosc.server.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Locale

@Composable
fun StageScreen(state: HubState, stats: ServerStats) {
    // La columna del código QR crece con la ventana: así se escanea desde más lejos.
    BoxWithConstraints {
        val side = (maxWidth * 0.28f).coerceIn(300.dp, 440.dp)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SourcePanel(state)
                if (state.running && (state.settings.source == SourceKind.Files || state.settings.source == SourceKind.Demo)) Transport(state, stats)
                if (state.running) {
                    RecordPanel(state, stats)
                    HealthPanel(stats)
                }
            }
            Column(Modifier.width(side).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) { JoinPanel(state) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourcePanel(state: HubState) {
    val server = LocalServer.current
    val s = state.settings
    val idle = state.run == RunState.Stopped
    var inputs by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var drivers by remember { mutableStateOf<List<AsioDriver>>(emptyList()) }
    LaunchedEffect(s.source, idle) {
        withContext(Dispatchers.IO) {
            if (s.source == SourceKind.Wasapi) inputs = NativeEngine.listInputDevices()
            if (s.source == SourceKind.Asio) drivers = runCatching { NativeServer.listAsioDrivers() }.getOrDefault(emptyList())
        }
    }
    Panel(Modifier.fillMaxWidth(), "¿De dónde viene el sonido?") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceKind.entries.forEach { k ->
                Choice(k.label, s.source == k) { if (idle) server.hub.updateSettings { it.copy(source = k, deviceId = "", deviceName = "") } }
            }
        }
        if (!idle) Hint("Detén el servidor para cambiar la fuente.")
        when (s.source) {
            SourceKind.Demo -> Hint("Una banda de 16 canales generada por la app. Sirve para probar teléfonos y preparar mezclas sin consola.")
            SourceKind.Files -> FilesPicker(state, idle)
            SourceKind.Wasapi -> {
                Picker("Entrada", inputs, inputs.firstOrNull { it.id == s.deviceId }, { "${it.name} · ${it.maxChannels} canales" }, enabled = idle) { d ->
                    server.hub.updateSettings { it.copy(deviceId = d.id, deviceName = d.name) }
                }
                val device = inputs.firstOrNull { it.id == s.deviceId }
                if (device != null && device.maxChannels <= 2) {
                    Hint("Windows solo muestra ${device.maxChannels} canales de este equipo. Si tu consola tiene más, prueba con su driver ASIO.", color = Msc.next)
                }
                SwitchRow("Uso exclusivo", s.exclusive, hint = "Menos retraso. Otros programas no podrán usar esta entrada.", enabled = idle) { on -> server.hub.updateSettings { it.copy(exclusive = on) } }
            }
            SourceKind.Asio -> {
                Picker("Driver ASIO", drivers, drivers.firstOrNull { it.id == s.deviceId }, { it.name }, enabled = idle) { d ->
                    server.hub.updateSettings { it.copy(deviceId = d.id, deviceName = d.name) }
                }
                if (drivers.isEmpty()) Hint("No hay drivers ASIO instalados. Baja el de tu consola o interfaz desde la página del fabricante.")
                if (state.running) QuietButton("Abrir el panel del driver", { server.io { NativeServer.showAsioPanel() } })
            }
        }
        if (s.source == SourceKind.Wasapi || s.source == SourceKind.Asio) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Picker("Tamaño de bloque", listOf(0, 32, 64, 128, 256, 512), s.bufferFrames, { if (it == 0) "El del driver" else "$it muestras" }, Modifier.weight(1f), idle) { v -> server.hub.updateSettings { it.copy(bufferFrames = v) } }
                Picker("Primer canal", (0..31).toList(), s.firstChannel, { "${it + 1}" }, Modifier.weight(1f), idle) { v -> server.hub.updateSettings { it.copy(firstChannel = v) } }
                Picker("Cuántos canales", listOf(0, 2, 4, 8, 12, 16, 18, 20, 24, 32), s.channels, { if (it == 0) "Todos (máx. 32)" else "$it" }, Modifier.weight(1f), idle) { v -> server.hub.updateSettings { it.copy(channels = v) } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesPicker(state: HubState, idle: Boolean) {
    val server = LocalServer.current
    val files = state.settings.files
    Hint("Una pista por archivo (WAV, MP3 o FLAC). Todas empiezan juntas. Los archivos estéreo ocupan dos canales.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietButton("Elegir archivos…", {
            val dialog = FileDialog(null as Frame?, "Pistas de la canción", FileDialog.LOAD).apply {
                isMultipleMode = true
                setFilenameFilter { _, n -> n.substringAfterLast('.').lowercase() in setOf("wav", "mp3", "flac") }
                isVisible = true
            }
            val picked = dialog.files.map { it.absolutePath }.sortedWith(String.CASE_INSENSITIVE_ORDER)
            if (picked.isNotEmpty()) server.hub.updateSettings { it.copy(files = picked.take(32)) }
        }, enabled = idle)
    }
    if (files.isNotEmpty()) Hint(files.joinToString("\n") { File(it).name }, color = Msc.text)
}

@Composable
private fun Transport(state: HubState, stats: ServerStats) {
    val server = LocalServer.current
    var dragging by remember { mutableStateOf<Float?>(null) }
    Panel(Modifier.fillMaxWidth(), "Reproducción") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            MainButton(if (stats.playing) "Pausa" else "Tocar", { server.engine.setPlaying(!stats.playing) }, Modifier.width(110.dp), playing = stats.playing)
            if (stats.lengthSeconds > 0) {
                QuietButton("Al inicio", { server.engine.seek(0.0) })
                GlassSlider(
                    dragging ?: (stats.positionSeconds / stats.lengthSeconds).toFloat().coerceIn(0f, 1f), { dragging = it },
                    Modifier.weight(1f).semantics { contentDescription = "Posición en la canción" },
                    onFinished = { dragging?.let { server.engine.seek(it * stats.lengthSeconds) }; dragging = null },
                )
                Figure("${clock(dragging?.let { it * stats.lengthSeconds } ?: stats.positionSeconds)} / ${clock(stats.lengthSeconds)}", 17.sp)
            }
        }
        if (stats.lengthSeconds > 0) SwitchRow("Repetir al terminar", state.settings.looping) { on -> server.hub.updateSettings { it.copy(looping = on) } }
    }
}

@Composable
private fun RecordPanel(state: HubState, stats: ServerStats) {
    val server = LocalServer.current
    var note by remember { mutableStateOf("") }
    Panel(Modifier.fillMaxWidth(), "Grabar los canales por separado") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (stats.recording) {
                MainButton("Terminar", { server.io { server.engine.stopRecording() } }, danger = true)
                Figure(clock(stats.recordedSeconds), 20.sp)
            } else {
                MainButton("Grabar", { server.io { note = server.hub.startRecording().fold({ "Se guarda en $it" }, { it.message.orEmpty() }) } })
            }
            QuietButton("Abrir carpeta", { server.io { runCatching { server.store.recordings.toFile().apply { mkdirs() }.let { Desktop.getDesktop().open(it) } } } })
        }
        Hint(note.ifEmpty { "Un WAV por canal, sin efectos. ${state.channelCount} canales ocupan unos ${megabytesPerMinute(state.channelCount)} MB por minuto." })
        if (stats.recordDiskError) Hint("El disco falló o se llenó. La grabación se detuvo.", color = Msc.alert)
        if (stats.recordDropped > 0) Hint("El disco no alcanza a escribir: se perdieron ${stats.recordDropped} bloques.", color = Msc.alert)
    }
}

// 48000 muestras de 24 bits por segundo y canal.
private fun megabytesPerMinute(channels: Int) = (channels * 48_000L * 3 * 60 / 1_000_000).toInt()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HealthPanel(stats: ServerStats) {
    Panel(Modifier.fillMaxWidth(), "Salud del sistema") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(30.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Reading("Músicos escuchando", "${stats.activeMusicians}")
            Reading("Canales", "${stats.channels} a ${stats.sampleRate / 1000.0} kHz")
            Reading("Carga del procesador", String.format(Locale.US, "%.1f %%", stats.loadPercent), color = if (stats.loadPercent > 60) Msc.alert else Msc.critical)
            Reading("Entrada", String.format(Locale.US, "%.1f ms", stats.inputLatencyMs))
            Reading("Bloques tarde", "${stats.lateBlocks}", color = if (stats.lateBlocks > 0) Msc.alert else Msc.critical)
            Reading("Audio perdido en la entrada", "${stats.overflows}", color = if (stats.overflows > 0) Msc.alert else Msc.critical)
        }
        if (stats.loadPercent > 60) Hint("La PC va justa. Baja la calidad en Salidas y calidad, o quita efectos propios de los músicos.", color = Msc.next)
    }
}

@Composable
private fun JoinPanel(state: HubState) {
    val server = LocalServer.current
    var addresses by remember { mutableStateOf<List<LanAddress>>(emptyList()) }
    var chosen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            addresses = withContext(Dispatchers.IO) { LanAddresses.list() }
            delay(3000)
        }
    }
    val address = addresses.firstOrNull { it.ip == chosen } ?: addresses.firstOrNull()
    Panel(Modifier.fillMaxWidth(), "Entrar desde el teléfono") {
        if (!server.controlOk) {
            Hint("No se pudo abrir el puerto de control. Cierra otras copias de la app y vuelve a abrirla.", color = Msc.alert)
        } else if (address == null) {
            Hint("Esta PC no está en ninguna red. Conéctala al router con cable, o crea una zona con cobertura inalámbrica móvil en Windows.", color = Msc.next)
        } else {
            val url = JoinCode.url(address.ip, state.httpPort, state.settings.pin)
            QrCode(url, Modifier.widthIn(max = 340.dp).fillMaxWidth(0.86f).aspectRatio(1f).align(Alignment.CenterHorizontally))
            SelectionContainer(Modifier.align(Alignment.CenterHorizontally)) {
                Figure("http://${address.ip}:${state.httpPort}", 18.sp)
            }
            Hint("Escanéalo con la cámara. Abre la página para controlar la mezcla" + (if (ControlServer.androidApp() != null) " y para instalar la app de Android." else " y desde ahí la app, si ya está instalada."))
            if (addresses.size > 1) Picker("Red", addresses, address, { "${it.ip} · ${it.label}" }) { chosen = it.ip }
        }
        BoundField("Nombre del servidor", state.settings.serverName, Unit, Modifier.fillMaxWidth()) { v -> server.hub.updateSettings { it.copy(serverName = v) } }
        BoundField("PIN (opcional)", state.settings.pin, Unit, Modifier.fillMaxWidth(), "4 a 8 números") { v -> server.hub.updateSettings { it.copy(pin = v) } }
        if (state.settings.pin.isEmpty()) Hint("Sin PIN, cualquiera en esta red puede entrar a escuchar y mover su propia mezcla.")
        if (!server.discoveryOk) Hint("La búsqueda automática está ocupada por otro programa. Los músicos pueden entrar con el QR.", color = Msc.next)
    }
}

@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val matrix = remember(text) { JoinCode.matrix(text) }
    Canvas(modifier.background(Color.White, RoundedCornerShape(14.dp)).semantics { contentDescription = "Código QR para entrar: $text" }) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            // Un poco más grande que su celda para que no queden rayas entre módulos.
            if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.6f, cell + 0.6f))
        }
    }
}
