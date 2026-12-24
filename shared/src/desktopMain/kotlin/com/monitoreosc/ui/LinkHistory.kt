package com.monitoreosc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.server.LinkHealth
import com.monitoreosc.server.LinkLevel
import com.monitoreosc.server.LinkMonitor
import com.monitoreosc.server.LinkSample
import com.monitoreosc.server.deviceLevel
import com.monitoreosc.server.networkLevel
import java.util.Locale

val LinkLevel.color: Color get() = when (this) { LinkLevel.Good -> StagePalette.MeterLow; LinkLevel.Fair -> StagePalette.MeterMid; LinkLevel.Bad -> StagePalette.MeterPeak }

private const val STEP_MS = 5000L
private const val BARS = (LinkMonitor.HISTORY_MS / STEP_MS).toInt()

/** Semáforo e historial: arriba la red, abajo el equipo. Cada barra son 5 segundos. */
@Composable
fun LinkHistory(health: LinkHealth) {
    // Tramos fijos en el reloj: si dependieran del "ahora", las barras cambiarían de color solas.
    val bars = remember(health) {
        val last = health.samples.lastOrNull()?.let { it.atMs / STEP_MS } ?: 0
        val byStep = health.samples.groupBy { (last - it.atMs / STEP_MS).toInt() }
        List(BARS) { byStep[BARS - 1 - it].orEmpty() }
    }
    var pointed by remember { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Strip("Su red", health.network, bars, { it.networkLevel() }, pointed) { pointed = it }
        if (health.device != null) Strip("Su equipo", health.device, bars, { it.deviceLevel() }, pointed) { pointed = it }
        Hint(pointed?.let { describe(it, bars[it]) } ?: "Últimos 5 minutos. Barra baja y verde: todo bien. Alta y roja: se oyó mal. Pasa el cursor para ver los datos.")
        if (health.device == null) Hint("Su equipo no informa si da abasto con el sonido, así que aquí solo se ve su red.")
    }
}

@Composable
private fun Strip(
    label: String, level: LinkLevel, bars: List<List<LinkSample>>, levelOf: (List<LinkSample>) -> LinkLevel?,
    pointed: Int?, onPoint: (Int?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(level.color)
            Text(label, fontSize = 15.sp, color = Msc.critical, fontWeight = FontWeight.SemiBold)
            Text(level.label, fontSize = 15.sp, color = Msc.muted)
        }
        val bad = bars.count { it.isNotEmpty() && levelOf(it) == LinkLevel.Bad }
        val fair = bars.count { it.isNotEmpty() && levelOf(it) == LinkLevel.Fair }
        Canvas(
            Modifier.fillMaxWidth().height(40.dp)
                .semantics { contentDescription = "$label, últimos 5 minutos: ${bad * 5} segundos inestable y ${fair * 5} con tropiezos" }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val x = event.changes.first().position.x
                            onPoint(if (event.type == PointerEventType.Exit) null else (x / size.width * BARS).toInt().coerceIn(0, BARS - 1))
                        }
                    }
                },
        ) {
            val slot = size.width / BARS
            val width = (slot - 2.dp.toPx()).coerceAtLeast(1f)
            drawRoundRect(StagePalette.MeterBlack, cornerRadius = CornerRadius(6.dp.toPx()))
            bars.forEachIndexed { i, samples ->
                if (i == pointed) drawRect(Msc.raised, Offset(i * slot, 0f), Size(slot, size.height))
                val l = if (samples.isEmpty()) null else levelOf(samples)
                if (l != null) {
                    // La altura dice lo mismo que el color, para quien no los distingue.
                    val h = size.height * when (l) { LinkLevel.Good -> 0.18f; LinkLevel.Fair -> 0.55f; LinkLevel.Bad -> 1f }
                    drawRoundRect(l.color, Offset(i * slot + 1.dp.toPx(), size.height - h), Size(width, h), CornerRadius(minOf(width / 2, 2.dp.toPx())))
                }
            }
        }
    }
}

private fun describe(index: Int, samples: List<LinkSample>): String {
    val ago = (BARS - 1 - index) * (STEP_MS / 1000).toInt()
    val time = if (ago == 0) "Ahora" else "Hace ${ago / 60}:${"%02d".format(ago % 60)}"
    if (samples.isEmpty()) return "$time · sin datos"
    if (samples.any { !it.connected }) return "$time · se perdió la señal"
    val cuts = samples.sumOf { it.cuts }
    val glitches = samples.mapNotNull { it.glitches }.takeIf { it.isNotEmpty() }?.sum()
    return listOfNotNull(
        time,
        if (cuts == 1) "1 corte" else "$cuts cortes",
        String.format(Locale.US, "%.2f %% perdido", samples.sumOf { it.lossPercent } / samples.size),
        "${samples.sumOf { it.recovered }} rescatados",
        String.format(Locale.US, "variación %.1f ms", samples.maxOf { it.jitterMs }),
        String.format(Locale.US, "retraso %.0f ms", samples.sumOf { it.latencyMs } / samples.size),
        glitches?.let { if (it == 1) "1 tropiezo del equipo" else "$it tropiezos del equipo" },
    ).joinToString(" · ")
}
