package com.monitoreosc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.server.HubState
import com.monitoreosc.server.LinkHealth
import com.monitoreosc.server.LinkLevel
import com.monitoreosc.server.RunState
import com.monitoreosc.server.ServerStats
import java.util.Locale
import kotlinx.coroutines.delay

enum class ServerSection(val label: String) {
    Stage("Escenario"), Channels("Canales"), Band("Músicos"), Effects("Efectos"), Boards("Tableros"),
    Outputs("Salidas y calidad"), Network("Red WiFi"), Listen("Escuchar aquí"), Tests("Pruebas"),
}

@Composable
fun rememberStats(server: ServerRuntime): State<ServerStats> = produceState(ServerStats(), server) {
    while (true) {
        value = runCatching { server.engine.stats() }.getOrDefault(ServerStats())
        delay(250)
    }
}

@Composable
fun ServerApp(server: ServerRuntime, start: ServerSection = ServerSection.Stage) = MscTheme {
    CompositionLocalProvider(LocalServer provides server) {
        val state by server.hub.state.collectAsState()
        val stats by rememberStats(server)
        var section by remember { mutableStateOf(start) }
        FittedScreen(Modifier.fillMaxSize().stageAmbient(), ::stageScale) {
            Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(
                    Modifier.width(204.dp).fillMaxHeight().stagePanel(22.dp).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Brand(state.run == RunState.Running && stats.sourceConnected)
                    // Si la ventana es baja se desplaza el menú: Detener y los avisos siempre caben.
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        ServerSection.entries.forEach { s ->
                            Box(
                                Modifier.fillMaxWidth().heightIn(min = 42.dp).glassRow(section == s, resting = false) { section = s }.padding(horizontal = 14.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) { Text(s.label, fontSize = 15.sp, color = if (section == s) Msc.touch else Msc.text, fontWeight = if (section == s) FontWeight.SemiBold else FontWeight.Medium) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    RunCard(server, state, stats)
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (section) {
                        ServerSection.Stage -> StageScreen(state, stats)
                        ServerSection.Channels -> ChannelsScreen(state)
                        ServerSection.Band -> BandScreen(state)
                        ServerSection.Effects -> EffectsScreen(state)
                        ServerSection.Boards -> BoardsScreen(state)
                        ServerSection.Outputs -> OutputsScreen(state, stats)
                        ServerSection.Network -> NetworkScreen(state)
                        ServerSection.Listen -> MusicianApp(chooseOutput = true)
                        ServerSection.Tests -> DiagnosticsScreen()
                    }
                }
            }
        }
    }
}

/** Marca de la app: tres faders, uno por músico. Se ponen verdes mientras sale sonido. */
@Composable
private fun Brand(sounding: Boolean) {
    Row(Modifier.padding(start = 4.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(36.dp).glassBody(Msc.well, 12.dp)) { drawBrand(if (sounding) Msc.signal else Msc.touch) }
        Text("MonitoreoSC", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Msc.critical)
    }
}

/** Los mismos tres faders del icono de Android. */
fun DrawScope.drawBrand(color: Color = StagePalette.Active) {
    val w = size.width * 0.09f
    listOf(0.60f, 0.38f, 0.52f).forEachIndexed { i, knob ->
        val x = size.width * (0.27f + 0.23f * i)
        val r = CornerRadius(w / 2)
        val top = size.height * 0.22f
        val bottom = size.height * 0.78f
        val y = size.height * knob
        drawRoundRect(StagePalette.ControlBorder, Offset(x - w / 2, top), Size(w, bottom - top), r)
        drawRoundRect(color, Offset(x - w / 2, y), Size(w, bottom - y), r)
        drawRoundRect(StagePalette.TextCritical, Offset(x - w * 1.15f, y - w * 0.75f), Size(w * 2.3f, w * 1.5f), CornerRadius(w * 0.6f))
    }
}

/** Músicos a los que ahora mismo no les llega bien el sonido, primero los que están peor. */
@Composable
private fun rememberTrouble(server: ServerRuntime): State<List<Pair<String, LinkHealth>>> = produceState(emptyList(), server) {
    while (true) {
        value = server.hub.state.value.show.musicians.mapNotNull { m ->
            server.hub.health(m.id)?.takeIf { it.live && it.worst != LinkLevel.Good }?.let { m.name to it }
        }.sortedByDescending { it.second.worst }
        delay(1000)
    }
}

/** Siempre a la vista: estado del servidor y el botón para arrancarlo o detenerlo. */
@Composable
private fun RunCard(server: ServerRuntime, state: HubState, stats: ServerStats) {
    val (color, text) = when (state.run) {
        RunState.Running -> if (stats.sourceConnected) Msc.signal to "Funcionando" else Msc.alert to "Sin interfaz"
        RunState.Starting -> Msc.next to "Abriendo…"
        RunState.Recovering -> Msc.next to "Recuperando…"
        RunState.Stopped -> Msc.muted to "Detenido"
    }
    Column(Modifier.fillMaxWidth().padding(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (stats.recording) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dot(Msc.alert); Text("Grabando ${clock(stats.recordedSeconds)}", fontSize = 13.sp, color = Msc.critical)
            }
        }
        Row(
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { Dot(color); Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical) }
        if (state.running) {
            Hint(String.format(Locale.US, "%d músicos · %.0f %% de carga", stats.activeMusicians, stats.loadPercent))
            val trouble by rememberTrouble(server)
            trouble.take(2).forEach { (name, health) ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(health.worst.color, Modifier.padding(top = 4.dp))
                    Hint("$name. ${trouble(health)}", color = Msc.text)
                }
            }
            if (trouble.size > 2) Hint("y ${trouble.size - 2} más, en Músicos")
        }
        if (state.message.isNotEmpty()) Text(state.message, fontSize = 13.sp, lineHeight = 17.sp, color = Msc.alert, maxLines = 8, overflow = TextOverflow.Ellipsis)
        StartStop(server, state, stats, Modifier.fillMaxWidth())
    }
}

@Composable
fun StartStop(server: ServerRuntime, state: HubState, stats: ServerStats, modifier: Modifier = Modifier) {
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { delay(4000); sure = false } }
    if (state.run == RunState.Stopped || state.run == RunState.Starting) {
        MainButton("Iniciar", { server.io { server.hub.start() } }, modifier, enabled = state.run == RunState.Stopped)
    } else {
        // Un clic accidental no debe dejar a la banda sin monitores.
        QuietButton(if (sure) "¿Seguro? Detener" else "Detener", {
            if (sure || stats.activeMusicians == 0) { sure = false; server.io { server.hub.stop() } } else sure = true
        }, modifier)
    }
}

fun clock(seconds: Double): String {
    val s = seconds.toInt().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
