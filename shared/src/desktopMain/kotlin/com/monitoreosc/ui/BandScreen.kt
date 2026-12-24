package com.monitoreosc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.model.ChannelView
import com.monitoreosc.model.MAX_CHANNELS
import com.monitoreosc.model.MAX_MUSICIANS
import com.monitoreosc.model.MixEdit
import com.monitoreosc.server.CableKind
import com.monitoreosc.server.HubState
import com.monitoreosc.server.LinkHealth
import com.monitoreosc.server.LinkLevel
import com.monitoreosc.server.MonitorHub
import com.monitoreosc.server.MusicianLink
import com.monitoreosc.server.MusicianProfile
import kotlinx.coroutines.delay
import java.util.Locale

private data class Live(val online: Boolean, val link: MusicianLink, val health: LinkHealth?)

@Composable
fun BandScreen(state: HubState) {
    val server = LocalServer.current
    val meters = rememberMeters(48) { server.engine.meters() }
    var selected by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    var reportNote by remember { mutableStateOf("") }
    val live by produceState(emptyMap<String, Live>(), server) {
        while (true) {
            val s = server.hub.state.value
            value = s.seats.withIndex().mapNotNull { (slot, id) -> id?.let { it to Live(server.hub.isOnline(it), server.engine.link(slot), server.hub.health(it)) } }.toMap()
            delay(500)
        }
    }
    // Primero los que están, después los que ya tienen mezcla guardada.
    val people = state.show.musicians.sortedWith(compareBy({ live[it.id]?.online != true }, { it.cablePair == 0 }, { it.name.lowercase() }))
    val person = people.firstOrNull { it.id == selected } ?: people.firstOrNull()

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.width(320.dp).fillMaxHeight().stagePanel().padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (people.isEmpty()) item {
                    Hint("Aquí verás a cada músico cuando entre con el código QR. También puedes crear su mezcla antes de que llegue: escribe su nombre abajo.")
                }
                items(people, key = { it.id }) { m -> PersonRow(m, live[m.id], state, person?.id == m.id, { meters.value[MAX_CHANNELS + it] }) { selected = m.id } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Preparar a un músico", newName, Modifier.weight(1f), "Nombre") { newName = it }
                QuietButton("Crear", { selected = server.hub.addMusician(newName); newName = "" }, enabled = newName.isNotBlank())
            }
            QuietButton("Guardar informe de conexión", {
                server.io { reportNote = server.hub.saveLinkReport().fold({ "Guardado en $it" }, { "No se pudo guardar: ${it.message}" }) }
            }, Modifier.fillMaxWidth())
            if (reportNote.isNotEmpty()) Hint(reportNote)
        }
        if (person != null) key(person.id) { PersonMix(state, person, live[person.id], { meters.value }, Modifier.weight(1f)) }
    }
}

@Composable
private fun PersonRow(m: MusicianProfile, live: Live?, state: HubState, selected: Boolean, output: (Int) -> Float, onSelect: () -> Unit) {
    val slot = state.seatOf(m.id)
    val online = live?.online == true
    val helpedName = state.sessions[m.id]?.helping?.let { id -> state.show.musicians.firstOrNull { it.id == id }?.name }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).glassRow(selected, onSelect = onSelect).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val health = live?.health?.takeIf { online && it.live }
        Dot(if (!online) Msc.line else health?.worst?.color ?: Msc.signal)
        Column(Modifier.weight(1f)) {
            Text(m.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (selected) Msc.critical else if (online || m.cablePair > 0) Msc.text else Msc.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Hint(
                when {
                    helpedName != null -> "Ajusta la mezcla de $helpedName"
                    health != null && health.worst != LinkLevel.Good -> trouble(health)
                    m.cablePair > 0 -> "Cable: salidas ${m.cablePair * 2 - 1} y ${m.cablePair * 2}" + if (online) " · con control" else ""
                    online && live.link.connected -> String.format(Locale.US, "%.0f ms · %d cortes", live.link.totalLatencyMs, live.link.dropouts)
                    online -> "Solo control"
                    m.id.startsWith(MonitorHub.RESERVED) -> "Preparado, aún no entra"
                    else -> "Desconectado"
                },
            )
        }
        if (slot >= 0) MeterBar({ output(slot) }, Modifier.width(72.dp).height(9.dp))
    }
}

/** El problema en pocas palabras. La red va primero porque es lo que el técnico puede arreglar. */
fun trouble(health: LinkHealth): String =
    if (health.network >= (health.device ?: LinkLevel.Good)) "Red: ${health.network.label.lowercase()}" else "Su equipo: ${health.device?.label?.lowercase()}"

@Composable
private fun PersonMix(state: HubState, m: MusicianProfile, live: Live?, meters: () -> FloatArray, modifier: Modifier) {
    val server = LocalServer.current
    var tab by remember { mutableStateOf(0) }
    val channels = state.visibleChannels().filter { !state.show.channels[it].hidden }.map {
        val c = state.show.channels[it]
        ChannelView(it, state.channelName(it), c.icon, c.stereo, c.group, c.locked)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Title(m.name, Modifier.weight(1f))
            Choice("Su mezcla", tab == 0) { tab = 0 }
            Choice("Su sonido", tab == 1) { tab = 1 }
            Choice("Conexión", tab == 2) { tab = 2 }
        }
        val slot = state.seatOf(m.id)
        val sound = rememberScrollState()
        FloatingDock(
            { MasterFader(m.mix, { if (slot >= 0) meters()[MAX_CHANNELS + slot] else 0f }, Modifier.padding(10.dp)) { server.hub.editMix(m.id, it) } },
            Modifier.weight(1f).fillMaxWidth(),
        ) { covered, backdrop ->
            when (tab) {
                0 -> MixerList(channels, state.show.groupNames, m.mix, meters, true, { server.hub.editMix(m.id, it) }, Modifier.fillMaxSize(), covered, backdrop)
                1 -> Column(Modifier.verticalScroll(sound).padding(bottom = covered)) { FitsAboveDock(backdrop, sound.maxValue == 0); Panel(Modifier.fillMaxWidth()) { MasterEditor(m.mix.master) { server.hub.editMix(m.id, MixEdit.master(it)) } } }
                else -> PersonLink(state, m, live, covered)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonLink(state: HubState, m: MusicianProfile, live: Live?, covered: Dp) {
    val server = LocalServer.current
    val link = live?.link
    val session = state.sessions[m.id]
    val listening: @Composable ColumnScope.() -> Unit = {
        live?.health?.let { health ->
            Panel(Modifier.fillMaxWidth(), "¿Le llega bien el sonido?") {
                LinkHistory(health)
                if (health.live && health.network != LinkLevel.Good) {
                    Hint("Dale más colchón aquí abajo. Si varios músicos están igual, revisa el canal en Red WiFi o acerca el router.", color = Msc.next)
                }
                if (health.live && health.device != null && health.device != LinkLevel.Good) {
                    Hint("Su teléfono no da abasto, y más colchón no lo arregla. Que cierre otras apps, quite el ahorro de batería o use otro equipo.", color = Msc.next)
                }
            }
        }
        if (session?.audio == true) {
            Panel(Modifier.fillMaxWidth(), "Colchón contra cortes") {
                if (session.latency == null) Hint("Su app es de una versión anterior y no deja cambiarlo desde aquí.")
                else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LatencyProfile.entries.forEach { p -> Choice(p.label, session.latency == p) { server.hub.setLatency(m.id, p) } }
                    }
                    Hint("${session.latency.hint}. Cambia en su teléfono al momento y sin cortar el sonido.")
                }
            }
        }
        if (link?.connected == true) {
            Panel(Modifier.fillMaxWidth(), "Mediciones") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(30.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Reading("Retraso estimado", ms1(link.totalLatencyMs))
                    Reading("Salida del equipo", ms1(link.outputLatencyMs), color = if (link.outputLatencyMs > 35) Msc.next else Msc.critical)
                    Reading("Colchón", ms1(link.bufferMs))
                    Reading("Variación", ms1(link.jitterMs))
                    Reading("Cortes", "${link.dropouts}", color = if (link.dropouts > 3) Msc.alert else Msc.critical)
                    Reading("Pérdida", String.format(Locale.US, "%.2f %%", link.lossPercent))
                    Reading("Rescatados", "${link.framesRecovered}")
                }
                server.engine.address(state.seatOf(m.id)).let { if (it.isNotEmpty()) Hint(it) }
                if (link.outputLatencyMs > 35) Hint("El retraso lo pone su teléfono, no la red. Le conviene otro equipo o audífonos por cable a la interfaz.", color = Msc.next)
            }
        }
    }
    val person: @Composable ColumnScope.() -> Unit = {
        Panel(Modifier.fillMaxWidth(), "Salida por cable") {
            Picker(
                "Dónde escucha", (0..8).toList(), m.cablePair,
                { p -> if (p == 0) "Por la red, en su teléfono" else "Salidas ${p * 2 - 1} y ${p * 2}" + (state.show.musicians.firstOrNull { it.cablePair == p && it.id != m.id }?.let { " (ahora ${it.name})" } ?: "") },
                Modifier.fillMaxWidth(),
            ) { server.hub.setCablePair(m.id, it) }
            if (m.cablePair > 0 && state.settings.cable == CableKind.None) Hint("Falta elegir el equipo de salida en Salidas y calidad.", color = Msc.next)
        }
        Panel(Modifier.fillMaxWidth(), "Este músico") {
            BoundField("Nombre", m.name, m.id, Modifier.fillMaxWidth()) { if (it.isNotBlank()) server.hub.renameMusician(m.id, it) }
            val others = state.show.musicians.filter { it.id != m.id }
            if (others.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Picker("Copiar la mezcla de", others, null, { it.name }, Modifier.weight(1f)) { server.hub.copyMix(it.id, m.id) }
                Picker("Copiar solo los grupos de", others, null, { it.name }, Modifier.weight(1f)) { server.hub.copyGroups(it.id, m.id) }
            }
            val reserved = m.id.startsWith(MonitorHub.RESERVED)
            SwitchRow(
                "Puede ajustar la mezcla de los demás", m.id in state.settings.helpers, enabled = !reserved,
                hint = if (reserved) "Se podrá activar cuando entre con su teléfono." else "Para quien ayuda desde el escenario. Oye y mueve la mezcla de cada músico en su propio teléfono.",
            ) { server.hub.setHelper(m.id, it) }
            var sure by remember { mutableStateOf(false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.seatOf(m.id) >= 0 && m.cablePair == 0) QuietButton("Desconectar", { server.hub.kick(m.id) })
                if (sure) {
                    MainButton("Sí, borrar su mezcla", { server.hub.removeMusician(m.id) }, danger = true)
                    QuietButton("Cancelar", { sure = false })
                } else QuietButton("Borrar músico…", { sure = true })
            }
            Hint("Caben $MAX_MUSICIANS músicos a la vez. Los desconectados conservan su mezcla.")
        }
    }
    // Sin nadie conectado no hay mediciones: lo suyo ocupa todo el ancho.
    if (live?.health == null && session?.audio != true && link?.connected != true) Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = covered), Arrangement.spacedBy(14.dp), content = person)
    else Panes(bottom = covered, first = listening, second = person)
}

private fun ms1(v: Double) = String.format(Locale.US, "%.1f ms", v)
