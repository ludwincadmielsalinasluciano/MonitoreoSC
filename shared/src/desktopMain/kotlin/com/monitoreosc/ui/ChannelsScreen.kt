package com.monitoreosc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.model.ChannelSettings
import com.monitoreosc.model.ChannelView
import com.monitoreosc.model.MAX_GROUPS
import com.monitoreosc.server.HubState

// Emojis que ya existían en Android 8, para que se vean en teléfonos viejos.
private val ICONS = listOf("", "🎤", "👥", "🥁", "🎸", "🎹", "🎻", "🎺", "🎷", "🎧", "💻", "⏱", "📢", "🎵")

@Composable
fun ChannelsScreen(state: HubState) {
    val server = LocalServer.current
    val meters = rememberMeters(48) { server.engine.meters() }
    var selected by remember { mutableIntStateOf(0) }
    var grouping by remember { mutableStateOf(false) }
    val visible = state.visibleChannels()
    if (selected !in visible) selected = visible.lastOrNull { it <= selected } ?: 0

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        LazyColumn(Modifier.width(330.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { QuietButton("Agrupar varios canales a la vez", { grouping = true }, Modifier.fillMaxWidth()) }
            items(visible, key = { it }) { i ->
                val c = state.show.channels[i]
                val pair = c.stereo && i + 1 < state.channelCount
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(if (i == selected) Msc.raised else Msc.panel, RoundedCornerShape(8.dp))
                        .selectable(i == selected, role = Role.Tab) { selected = i }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(4.dp, 28.dp).background(Msc.group(c.group), RoundedCornerShape(2.dp)))
                    Text(if (pair) "${i + 1}-${i + 2}" else "${i + 1}", Modifier.width(36.dp), fontSize = 13.sp, color = Msc.muted)
                    Column(Modifier.weight(1f)) {
                        Text((if (c.icon.isEmpty()) "" else c.icon + " ") + state.channelName(i), fontSize = 15.sp, color = if (c.hidden) Msc.muted else Msc.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val note = listOfNotNull("Oculto".takeIf { c.hidden }, "Fijo".takeIf { c.locked }).joinToString(" · ")
                        if (note.isNotEmpty()) Text(note, fontSize = 11.sp, color = Msc.muted)
                    }
                    Column(Modifier.width(84.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        MeterBar({ meters.value[i] }, Modifier.fillMaxWidth().height(6.dp))
                        if (pair) MeterBar({ meters.value[i + 1] }, Modifier.fillMaxWidth().height(6.dp))
                    }
                }
            }
        }
        key(selected, state.boardName) { ChannelEditor(state, selected, Modifier.weight(1f)) }
    }
    if (grouping) SheetDialog("Grupos de la banda", { grouping = false }) {
        Hint("Son los grupos con los que empieza cada músico. Quien arme los suyos ya no sigue estos.")
        val views = visible.map { i -> state.show.channels[i].let { ChannelView(i, state.channelName(i), it.icon, it.stereo, it.group, it.locked) } }
        GroupEditor(views, state.show.groupNames, true, { ch, g -> server.hub.updateChannel(ch) { it.copy(group = g) } }, { g, name -> server.hub.setGroupName(g - 1, name) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelEditor(state: HubState, index: Int, modifier: Modifier) {
    val server = LocalServer.current
    val c = state.show.channels[index]
    fun change(f: (ChannelSettings) -> ChannelSettings) = server.hub.updateChannel(index, f)
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel(Modifier.fillMaxWidth(), "Canal ${index + 1}") {
            BoundField("Nombre", c.name, Unit, Modifier.fillMaxWidth(), state.labels.getOrNull(index).orEmpty()) { v -> change { it.copy(name = v) } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ICONS.forEach { icon ->
                    val on = c.icon == icon
                    Box(
                        Modifier.size(40.dp).background(if (on) Msc.touch.copy(alpha = 0.24f) else Msc.raised, RoundedCornerShape(8.dp))
                            .border(1.dp, if (on) Msc.touch else Msc.line, RoundedCornerShape(8.dp))
                            .selectable(on, role = Role.RadioButton) { change { it.copy(icon = icon) } }
                            .semantics { contentDescription = if (icon.isEmpty()) "Sin icono" else "Icono $icon" },
                        contentAlignment = Alignment.Center,
                    ) { Text(icon.ifEmpty { "—" }, fontSize = 18.sp, color = Msc.muted) }
                }
            }
            Hint("Grupo")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Choice("Ninguno", c.group == 0, Msc.group(0)) { change { it.copy(group = 0) } }
                (1..MAX_GROUPS).forEach { g -> Choice(groupName(state.show.groupNames, g), c.group == g, Msc.group(g)) { change { it.copy(group = g) } } }
            }
            if (c.group > 0) BoundField("Nombre del grupo", state.show.groupNames[c.group - 1], c.group, Modifier.fillMaxWidth(), "Batería, voces…") { server.hub.setGroupName(c.group - 1, it) }
            if (index + 1 < state.channelCount) SwitchRow("Par estéreo con el canal ${index + 2}", c.stereo) { on -> change { it.copy(stereo = on) } }
            SwitchRow("Fijo para los músicos", c.locked, hint = "Lo ven pero no lo mueven. Útil para el clic o la voz del director.") { on -> change { it.copy(locked = on) } }
            SwitchRow("Oculto", c.hidden, hint = "No aparece ni suena en ninguna mezcla.") { on -> change { it.copy(hidden = on) } }
        }
        Panel(Modifier.fillMaxWidth(), "Nivel y ambiente") {
            Parameter("Ganancia", c.trimDb, -24f..24f, ::db) { v -> change { it.copy(trimDb = if (v in -0.4f..0.4f) 0f else v) } }
            Parameter("Cuánto va a la reverberación", c.reverb, 0f..1f, ::percent) { v -> change { it.copy(reverb = v) } }
            Parameter("Cuánto va al eco", c.delay, 0f..1f, ::percent) { v -> change { it.copy(delay = v) } }
        }
        Panel(Modifier.fillMaxWidth(), "Sonido del canal") {
            Hint("Lo oyen todos, salvo quien elija usar su propio sonido en este canal.")
            StripEditor(c.strip) { v -> change { it.copy(strip = v) } }
        }
    }
}

@Composable
fun EffectsScreen(state: HubState) {
    val server = LocalServer.current
    val fx = state.show.fx
    Column(Modifier.width(620.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Hint("Estos dos efectos son comunes. En Canales decides cuánto entra de cada uno, y cada músico decide cuánto oye.")
        Panel(Modifier.fillMaxWidth(), "Reverberación") {
            Parameter("Duración", fx.reverbSeconds, 0.2f..8f, { "${(it * 10).toInt() / 10f} s" }) { server.hub.setFx(fx.copy(reverbSeconds = it)) }
            Parameter("Oscura", fx.reverbDamping, 0f..0.95f, ::percent) { server.hub.setFx(fx.copy(reverbDamping = it)) }
            Parameter("Separación de la voz", fx.reverbPreDelayMs, 0f..200f, ::ms) { server.hub.setFx(fx.copy(reverbPreDelayMs = it)) }
        }
        Panel(Modifier.fillMaxWidth(), "Eco") {
            Parameter("Tiempo", fx.delayMs, 20f..1200f, ::ms) { server.hub.setFx(fx.copy(delayMs = it)) }
            TapTempo { server.hub.setFx(fx.copy(delayMs = it)) }
            Parameter("Repeticiones", fx.delayFeedback, 0f..0.85f, ::percent) { server.hub.setFx(fx.copy(delayFeedback = it)) }
            Parameter("Oscuro", fx.delayTone, 0f..0.95f, ::percent) { server.hub.setFx(fx.copy(delayTone = it)) }
        }
    }
}

@Composable
private fun TapTempo(onBeat: (Float) -> Unit) {
    var taps by remember { mutableStateOf<List<Long>>(emptyList()) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        QuietButton("Marcar el pulso", {
            val now = System.nanoTime() / 1_000_000
            taps = (if (taps.isNotEmpty() && now - taps.last() > 2000) emptyList() else taps.takeLast(5)) + now
            if (taps.size >= 3) {
                val beat = (taps.last() - taps.first()).toFloat() / (taps.size - 1)
                // Con canciones lentas la negra no cabe: se usa la corchea.
                onBeat(if (beat > 1200f) beat / 2 else beat)
            }
        })
        Text(if (taps.size < 3) "Pulsa al ritmo de la canción" else "${(60000f * (taps.size - 1) / (taps.last() - taps.first())).toInt()} ppm", fontSize = 13.sp, color = Msc.muted, fontWeight = FontWeight.Normal)
    }
}
