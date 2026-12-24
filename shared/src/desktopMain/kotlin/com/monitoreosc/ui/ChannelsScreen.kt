package com.monitoreosc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.width(320.dp).fillMaxHeight().stagePanel().padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Agrupar varios canales a la vez", { grouping = true }, Modifier.fillMaxWidth())
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // Las filas se estiran para llenar la lista; si son muchas, quedan normales y se desliza.
                val row = ((maxHeight + 6.dp) / visible.size.coerceAtLeast(1) - 6.dp).coerceIn(48.dp, 66.dp)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(visible, key = { it }) { i -> ChannelLine(state, i, i == selected, row, { meters.value[it] }) { selected = i } }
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

@Composable
private fun ChannelLine(state: HubState, i: Int, selected: Boolean, height: Dp, level: (Int) -> Float, onSelect: () -> Unit) {
    val c = state.show.channels[i]
    val pair = c.stereo && i + 1 < state.channelCount
    Row(
        Modifier.fillMaxWidth().height(height).glassRow(selected, onSelect = onSelect).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GroupMark(Msc.strip(c.group, c.icon), height - 20.dp)
        Figure(if (pair) "${i + 1}-${i + 2}" else "${i + 1}", 14.sp, Modifier.width(36.dp), Msc.muted, FontWeight.Medium)
        Column(Modifier.weight(1f)) {
            Text((if (c.icon.isEmpty()) "" else c.icon + " ") + state.channelName(i), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (c.hidden) Msc.muted else if (selected) Msc.critical else Msc.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val note = listOfNotNull("Oculto".takeIf { c.hidden }, "Fijo".takeIf { c.locked }).joinToString(" · ")
            if (note.isNotEmpty()) Text(note, fontSize = 11.sp, lineHeight = 13.sp, color = Msc.muted)
        }
        Column(Modifier.width(72.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            MeterBar({ level(i) }, Modifier.fillMaxWidth().height(9.dp))
            if (pair) MeterBar({ level(i + 1) }, Modifier.fillMaxWidth().height(9.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelEditor(state: HubState, index: Int, modifier: Modifier) {
    val server = LocalServer.current
    val c = state.show.channels[index]
    fun change(f: (ChannelSettings) -> ChannelSettings) = server.hub.updateChannel(index, f)
    Panes(modifier, first = {
        Panel(Modifier.fillMaxWidth(), "Canal ${index + 1}") {
            BoundField("Nombre", c.name, Unit, Modifier.fillMaxWidth(), state.labels.getOrNull(index).orEmpty()) { v -> change { it.copy(name = v) } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ICONS.forEach { icon ->
                    val on = c.icon == icon
                    OptionKey(on, { change { it.copy(icon = icon) } }, Modifier.size(42.dp).semantics { contentDescription = if (icon.isEmpty()) "Sin icono" else "Icono $icon" }) { ink -> Text(icon.ifEmpty { "—" }, fontSize = 18.sp, color = ink) }
                }
            }
            Hint("Grupo")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Choice("Ninguno", c.group == 0) { change { it.copy(group = 0) } }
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
    }, second = {
        Panel(Modifier.fillMaxWidth(), "Sonido del canal") {
            Hint("Lo oyen todos, salvo quien elija usar su propio sonido en este canal.")
            StripEditor(c.strip) { v -> change { it.copy(strip = v) } }
        }
    })
}

@Composable
fun EffectsScreen(state: HubState) {
    val server = LocalServer.current
    val fx = state.show.fx
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Hint("Estos dos efectos son comunes. En Canales decides cuánto entra de cada uno, y cada músico decide cuánto oye.")
        Panes(Modifier.weight(1f), first = {
            Panel(Modifier.fillMaxWidth(), "Reverberación") {
                Parameter("Duración", fx.reverbSeconds, 0.2f..8f, { "${(it * 10).toInt() / 10f} s" }) { server.hub.setFx(fx.copy(reverbSeconds = it)) }
                Parameter("Oscura", fx.reverbDamping, 0f..0.95f, ::percent) { server.hub.setFx(fx.copy(reverbDamping = it)) }
                Parameter("Separación de la voz", fx.reverbPreDelayMs, 0f..200f, ::ms) { server.hub.setFx(fx.copy(reverbPreDelayMs = it)) }
            }
        }, second = {
            Panel(Modifier.fillMaxWidth(), "Eco") {
                Parameter("Tiempo", fx.delayMs, 20f..1200f, ::ms) { server.hub.setFx(fx.copy(delayMs = it)) }
                TapTempo { server.hub.setFx(fx.copy(delayMs = it)) }
                Parameter("Repeticiones", fx.delayFeedback, 0f..0.85f, ::percent) { server.hub.setFx(fx.copy(delayFeedback = it)) }
                Parameter("Oscuro", fx.delayTone, 0f..0.95f, ::percent) { server.hub.setFx(fx.copy(delayTone = it)) }
            }
        })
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
        Text(if (taps.size < 3) "Pulsa al ritmo de la canción" else "${(60000f * (taps.size - 1) / (taps.last() - taps.first())).toInt()} ppm", fontSize = 13.sp, color = if (taps.size < 3) Msc.muted else Msc.critical)
    }
}
