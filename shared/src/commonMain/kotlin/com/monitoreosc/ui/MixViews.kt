package com.monitoreosc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.monitoreosc.model.ChannelView
import com.monitoreosc.model.MAX_GROUPS
import com.monitoreosc.model.MasterSettings
import com.monitoreosc.model.MixEdit
import com.monitoreosc.model.MixSettings
import com.monitoreosc.model.STRIP_PRESETS
import com.monitoreosc.model.SendSettings
import com.monitoreosc.model.StripSettings

/**
 * Lista de canales con sus faders. La usan el músico y el técnico en modo espejo. [covered] es lo que
 * tapa la barra de cristal de abajo: la lista pasa por detrás y termina encima de ella.
 */
@Composable
fun MixerList(
    allChannels: List<ChannelView>, sharedNames: List<String>, mix: MixSettings, meters: () -> FloatArray,
    canMoveLocked: Boolean, onEdit: (MixEdit) -> Unit, modifier: Modifier = Modifier, covered: Dp = 0.dp, backdrop: GlassBackdrop? = null,
) {
    var filter by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Int?>(null) }
    var grouping by remember { mutableStateOf(false) }
    val layout = mix.layout
    val channels = if (layout == null) allChannels else allChannels.map { it.copy(group = layout.groups[it.index]) }
    val groupNames = layout?.names ?: sharedNames
    val groups = channels.map { it.group }.filter { it > 0 }.distinct().sorted()
    if (filter != 0 && filter !in groups) filter = 0
    val shown = if (filter == 0) channels else channels.filter { it.group == filter }
    val soloed = mix.sends.withIndex().any { (i, s) -> s.solo && channels.any { it.index == i } }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (channels.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Los grupos se deslizan si no caben; el botón de editarlos siempre queda a la vista.
                if (groups.isNotEmpty()) FadingRow(Modifier.weight(1f, fill = false)) {
                    Choice("Todos", filter == 0) { filter = 0 }
                    groups.forEach { g -> Choice(groupName(groupNames, g), filter == g, Msc.group(g)) { filter = g } }
                }
                QuietButton(if (groups.isEmpty()) "Agrupar canales" else "Editar grupos", { grouping = true })
            }
        }
        if (filter > 0) {
            val g = mix.groups[filter - 1]
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.width(NAME_WIDTH.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    GroupMark(Msc.group(filter), 30.dp)
                    Text("Todo el grupo", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical, maxLines = 1)
                }
                LevelFader(g.level, { onEdit(MixEdit(MixEdit.GROUP, filter - 1, level = it)) }, "Volumen del grupo", Modifier.weight(1f), Msc.group(filter), g.mute)
                StateKey("M", g.mute, Msc.muted, "Silenciar el grupo") { onEdit(MixEdit(MixEdit.GROUP, filter - 1, mute = it)) }
            }
        }
        if (channels.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Hint("El técnico todavía no abrió los canales.") }
        } else {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val fit = fitChannels(maxWidth.value, (maxHeight - covered).value, shown.size)
                val rows = (shown.size + fit.columns - 1) / fit.columns
                FitsAboveDock(backdrop, rows * (fit.rowHeight + ROW_GAP) - ROW_GAP <= (maxHeight - covered).value)
                LazyVerticalGrid(
                    GridCells.Fixed(fit.columns), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = covered),
                    horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP.dp), verticalArrangement = Arrangement.spacedBy(ROW_GAP.dp),
                ) {
                    items(shown, key = { it.index }) { ch ->
                        ChannelRow(ch, mix.sends[ch.index], soloed, canMoveLocked, fit.rowHeight.dp, { meters().getOrElse(ch.index) { 0f } }, { open = ch.index }, onEdit)
                    }
                }
            }
        }
    }
    open?.let { index ->
        val ch = channels.firstOrNull { it.index == index }
        if (ch == null) open = null
        else ChannelDialog(ch, mix.sends[index], ch.locked && !canMoveLocked, onEdit) { open = null }
    }
    if (grouping) SheetDialog("Grupos de esta mezcla", { grouping = false }) {
        Hint("Cada grupo se sube, baja o silencia con un solo control. Agrupar no cambia los volúmenes ni afecta a los demás músicos.")
        GroupEditor(channels, groupNames, canMoveLocked, { ch, g -> onEdit(MixEdit.assign(ch, g)) }, { g, name -> onEdit(MixEdit.groupName(g, name)) })
        if (layout != null) QuietButton("Volver a los grupos del técnico", { onEdit(MixEdit(MixEdit.TECH_GROUPS)); grouping = false })
    }
}

/** Se elige un grupo y se marcan todos sus canales de una vez, sin entrar canal por canal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupEditor(
    channels: List<ChannelView>, names: List<String>, canMoveLocked: Boolean,
    onAssign: (channel: Int, group: Int) -> Unit, onName: (group: Int, name: String) -> Unit,
) {
    var group by remember { mutableIntStateOf(1) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..MAX_GROUPS).forEach { g -> Choice(groupName(names, g), group == g, Msc.group(g)) { group = g } }
    }
    BoundField("Nombre del grupo", names.getOrNull(group - 1).orEmpty(), group, Modifier.fillMaxWidth(), "Batería, voces…") { onName(group, it) }
    Column {
        channels.forEach { ch ->
            val here = ch.group == group
            val enabled = !ch.locked || canMoveLocked
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(here, enabled = enabled, role = Role.Checkbox) { onAssign(ch.index, if (it) group else 0) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Checkbox(here, onCheckedChange = null, enabled = enabled)
                GroupMark(Msc.strip(ch.group, ch.icon), 26.dp)
                Text((if (ch.icon.isEmpty()) "" else ch.icon + " ") + ch.name, Modifier.weight(1f), fontSize = 15.sp, color = if (enabled) Msc.text else Msc.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val note = if (!enabled) "Fijo" else if (ch.group > 0 && !here) groupName(names, ch.group) else ""
                if (note.isNotEmpty()) Text(note, fontSize = 13.sp, color = Msc.muted, maxLines = 1)
            }
        }
    }
}

fun groupName(names: List<String>, group: Int): String = names.getOrNull(group - 1)?.ifBlank { null } ?: "Grupo $group"

private const val NAME_WIDTH = 130

@Composable
private fun ChannelRow(
    ch: ChannelView, send: SendSettings, soloed: Boolean, canMoveLocked: Boolean, height: Dp,
    meter: () -> Float, onOpen: () -> Unit, onEdit: (MixEdit) -> Unit,
) {
    val enabled = !ch.locked || canMoveLocked
    val silent = send.mute || (soloed && !send.solo)
    // Una fila alta trae letra y teclas más grandes: se acierta mejor y se lee de más lejos.
    val tall = height >= 60.dp
    val key = Modifier.size(if (tall) 54.dp else 44.dp, minOf(height, 56.dp))
    Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.width(if (tall) (NAME_WIDTH + 28).dp else NAME_WIDTH.dp).fillMaxHeight().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClickLabel = "Ajustar sonido", onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            GroupMark(Msc.strip(ch.group, ch.icon), height - 14.dp)
            if (ch.icon.isNotEmpty()) Text(ch.icon, fontSize = if (tall) 18.sp else 14.sp)
            Column {
                Text(
                    ch.name, fontSize = if (tall) 16.sp else 13.sp, lineHeight = if (tall) 19.sp else 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold, color = if (silent) Msc.muted else Msc.text,
                )
                val note = listOfNotNull("Fijo".takeIf { ch.locked }, "Estéreo".takeIf { ch.stereo }, "Mi sonido".takeIf { send.strip != null }).joinToString(" · ")
                if (note.isNotEmpty()) Text(note, fontSize = 11.sp, lineHeight = 13.sp, color = Msc.muted, maxLines = 1)
            }
        }
        LevelFader(
            send.level, { onEdit(MixEdit.level(ch.index, it)) }, "Volumen de ${ch.name}", Modifier.weight(1f),
            Msc.fader(ch.group, ch.icon), silent, enabled, height, meter,
        )
        StateKey("M", send.mute, Msc.muted, "Silenciar ${ch.name}", enabled, key) { onEdit(MixEdit.mute(ch.index, it)) }
        StateKey("S", send.solo, Msc.solo, "Escuchar solo ${ch.name}", enabled, key) { onEdit(MixEdit.solo(ch.index, it)) }
    }
}

@Composable
private fun ChannelDialog(ch: ChannelView, send: SendSettings, readOnly: Boolean, onEdit: (MixEdit) -> Unit, onClose: () -> Unit) {
    SheetDialog(ch.name, onClose) {
        if (readOnly) Hint("El técnico fijó este canal. Puedes verlo, pero no moverlo.")
        Parameter(if (ch.stereo) "Balance" else "Posición", send.pan, -1f..1f, ::panText, enabled = !readOnly) {
            onEdit(MixEdit.pan(ch.index, if (it in -0.04f..0.04f) 0f else it))
        }
        SwitchRow(
            "Usar mi propio sonido", send.strip != null, enabled = !readOnly,
            hint = "Ecualizador, compresor y puerta solo para ti. Apagado, oyes el sonido del técnico.",
        ) { onEdit(MixEdit.strip(ch.index, if (it) STRIP_PRESETS[0].settings else null)) }
        send.strip?.let { strip -> StripEditor(strip, !readOnly) { onEdit(MixEdit.strip(ch.index, it)) } }
    }
}

@Composable
fun SheetDialog(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            // Opaco: detrás hay más texto y se confundiría.
            Modifier.padding(16.dp).widthIn(max = 540.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(StagePalette.PanelRaised).glassRim(24.dp).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Title(title, Modifier.weight(1f))
                QuietButton("Listo", onClose)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

/** Presets primero; los controles finos quedan debajo para quien los quiera. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StripEditor(strip: StripSettings, enabled: Boolean = true, onChange: (StripSettings) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            STRIP_PRESETS.forEach { p -> Choice(p.name, p.settings == strip) { if (enabled) onChange(p.settings) } }
        }
        Section("Ecualizador")
        Parameter("Graves", strip.lowGainDb, -18f..18f, ::db, enabled = enabled) { onChange(strip.copy(lowGainDb = zero(it))) }
        Parameter("Medios bajos", strip.lowMidGainDb, -18f..18f, ::db, enabled = enabled) { onChange(strip.copy(lowMidGainDb = zero(it))) }
        Frequency("Frecuencia de medios bajos", strip.lowMidHz, 100f, 2000f, enabled) { onChange(strip.copy(lowMidHz = it)) }
        Parameter("Medios altos", strip.highMidGainDb, -18f..18f, ::db, enabled = enabled) { onChange(strip.copy(highMidGainDb = zero(it))) }
        Frequency("Frecuencia de medios altos", strip.highMidHz, 500f, 10000f, enabled) { onChange(strip.copy(highMidHz = it)) }
        Parameter("Agudos", strip.highGainDb, -18f..18f, ::db, enabled = enabled) { onChange(strip.copy(highGainDb = zero(it))) }
        SwitchRow("Cortar graves inútiles", strip.hpfOn, enabled = enabled) { onChange(strip.copy(hpfOn = it)) }
        if (strip.hpfOn) Frequency("Cortar por debajo de", strip.hpfHz, 20f, 600f, enabled) { onChange(strip.copy(hpfHz = it)) }
        Section("Compresor")
        SwitchRow("Emparejar el volumen", strip.compOn, enabled = enabled) { onChange(strip.copy(compOn = it)) }
        if (strip.compOn) {
            Parameter("Umbral", strip.compThresholdDb, -60f..0f, ::db, enabled = enabled) { onChange(strip.copy(compThresholdDb = it)) }
            Parameter("Cantidad", strip.compRatio, 1f..20f, { "${(it * 10).toInt() / 10f}:1" }, enabled = enabled) { onChange(strip.copy(compRatio = it)) }
            Parameter("Ataque", strip.compAttackMs, 0.5f..100f, ::ms, enabled = enabled) { onChange(strip.copy(compAttackMs = it)) }
            Parameter("Recuperación", strip.compReleaseMs, 20f..1000f, ::ms, enabled = enabled) { onChange(strip.copy(compReleaseMs = it)) }
            Parameter("Compensar volumen", strip.compMakeupDb, 0f..18f, ::db, enabled = enabled) { onChange(strip.copy(compMakeupDb = it)) }
        }
        Section("Puerta de ruido")
        SwitchRow("Callar cuando nadie toca", strip.gateOn, enabled = enabled) { onChange(strip.copy(gateOn = it)) }
        if (strip.gateOn) {
            Parameter("Se abre a partir de", strip.gateThresholdDb, -80f..0f, ::db, enabled = enabled) { onChange(strip.copy(gateThresholdDb = it)) }
            Parameter("Tarda en cerrar", strip.gateReleaseMs, 10f..1000f, ::ms, enabled = enabled) { onChange(strip.copy(gateReleaseMs = it)) }
        }
    }
}

private fun zero(v: Float) = if (v in -0.4f..0.4f) 0f else v

@Composable
private fun Section(text: String) = Text(text, Modifier.padding(top = 6.dp), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical)

/** El oído percibe las frecuencias por octavas, así que el control también. */
@Composable
private fun Frequency(label: String, value: Float, min: Float, max: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    val span = kotlin.math.ln(max / min)
    Parameter(label, kotlin.math.ln(value / min) / span, 0f..1f, { hz(min * kotlin.math.exp(it * span)) }, enabled = enabled) {
        onChange(min * kotlin.math.exp(it * span))
    }
}

/** Volumen general, tono y protección de oído de una mezcla. */
@Composable
fun MasterEditor(m: MasterSettings, onChange: (MasterSettings) -> Unit) {
    val tone: @Composable () -> Unit = {
        SwitchRow("Mejorar el sonido", m.enhance, hint = "Un toque de brillo, cuerpo y amplitud estéreo.") { onChange(m.copy(enhance = it)) }
        SwitchRow("Emparejar toda la mezcla", m.comp, hint = "Compresor suave: nada se dispara de golpe.") { onChange(m.copy(comp = it)) }
        Parameter("Graves", m.lowDb, -12f..12f, ::db) { onChange(m.copy(lowDb = zero(it))) }
        Parameter("Medios", m.midDb, -12f..12f, ::db) { onChange(m.copy(midDb = zero(it))) }
        Parameter("Agudos", m.highDb, -12f..12f, ::db) { onChange(m.copy(highDb = zero(it))) }
    }
    val space: @Composable () -> Unit = {
        Parameter("Reverberación", m.reverb, 0f..1f, ::percent) { onChange(m.copy(reverb = it)) }
        Parameter("Eco", m.delay, 0f..1f, ::percent) { onChange(m.copy(delay = it)) }
        Parameter("Protección de oído: nunca pasa de", m.limiterDb, -24f..-1f, ::db) { onChange(m.copy(limiterDb = it)) }
    }
    val gap = Arrangement.spacedBy(12.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 680.dp) Column(verticalArrangement = gap) { tone(); space() }
        else Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
            Column(Modifier.weight(1f), gap) { tone() }
            Column(Modifier.weight(1f), gap) { space() }
        }
    }
}

/**
 * Volumen general. "Quitar solo" vive aquí y no sobre la lista: si apareciera arriba, los canales
 * se moverían de lugar justo cuando el músico va a tocar otro.
 */
@Composable
fun MasterFader(mix: MixSettings, meter: () -> Float, modifier: Modifier = Modifier, onEdit: (MixEdit) -> Unit) {
    val m = mix.master
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Todo", Modifier.widthIn(min = 64.dp).padding(start = 10.dp), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Msc.critical)
        LevelFader(m.level, { onEdit(MixEdit.master(m.copy(level = it))) }, "Volumen general", Modifier.weight(1f), Msc.text, m.level <= 0f, height = 48.dp, meter = meter)
        if (mix.sends.any { it.solo }) QuietButton("Quitar solo", { onEdit(MixEdit(MixEdit.CLEAR_SOLO)) })
    }
}
