package com.monitoreosc.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monitoreosc.engine.ClientStats
import com.monitoreosc.engine.DeviceChecks
import com.monitoreosc.engine.LatencyProfile
import com.monitoreosc.engine.LocalStore
import com.monitoreosc.engine.NativeClient
import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.model.BankRequest
import com.monitoreosc.model.CopyRequest
import com.monitoreosc.model.MixEdit
import com.monitoreosc.model.PersonView
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.MusicianSession
import com.monitoreosc.musician.MusicianUi
import com.monitoreosc.musician.NativeAudioReceiver
import com.monitoreosc.musician.ServerAddress
import com.monitoreosc.musician.summary
import com.monitoreosc.net.DiscoveryClient
import com.monitoreosc.net.FoundServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.util.Locale

/** Vive fuera de la pantalla: girar el teléfono o cambiar de app no corta el sonido. */
object MusicianRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val session by lazy { MusicianSession(scope) }

    /** Dirección recibida al abrir la app desde el QR. */
    val invitation = MutableStateFlow<ServerAddress?>(null)

    /** Está abierta «Medir este teléfono». */
    val testing = MutableStateFlow(false)

    /** Llegó un QR: se muestra la entrada, aunque el músico estuviera midiendo. */
    fun invite(server: ServerAddress) {
        invitation.value = server
        testing.value = false
    }
}

@Composable
fun MusicianApp(chooseOutput: Boolean = false) {
    val session = MusicianRuntime.session
    val ui by session.ui.collectAsState()
    // Dentro del programa de la PC el fondo y la escala ya los pone la ventana.
    val backdrop = if (chooseOutput) Modifier.fillMaxSize() else Modifier.fillMaxSize().stageAmbient()
    FittedScreen(backdrop.safeDrawingPadding(), if (chooseOutput) { _, _ -> 1f } else ::handScale) {
        val lying = maxHeight < 480.dp && maxWidth > maxHeight
        val testing by MusicianRuntime.testing.collectAsState()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            when {
                ui.inMixer -> MusicianMixer(session, ui, lying)
                testing -> Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuietButton("Volver", { MusicianRuntime.testing.value = false })
                    DiagnosticsScreen(Modifier.weight(1f))
                }
                else -> ConnectScreen(session, ui, chooseOutput) { MusicianRuntime.testing.value = true }
            }
        }
    }
}

@Composable
private fun ConnectScreen(session: MusicianSession, ui: MusicianUi, chooseOutput: Boolean, onTest: () -> Unit) {
    var name by remember { mutableStateOf(LocalStore.get("name").orEmpty()) }
    var address by remember { mutableStateOf(LocalStore.get("address").orEmpty()) }
    var pin by remember { mutableStateOf("") }
    var cableOnly by remember { mutableStateOf(LocalStore.get("cableOnly") == "1") }
    var found by remember { mutableStateOf<List<FoundServer>>(emptyList()) }
    var scanned by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val invitation by MusicianRuntime.invitation.collectAsState()
    val busy = ui.status == LinkStatus.Connecting

    LaunchedEffect(busy) {
        while (!busy) {
            found = withContext(Dispatchers.IO) { runCatching { DiscoveryClient.scan() }.getOrDefault(emptyList()) }
            scanned = true
            delay(2500)
        }
    }

    fun join(server: ServerAddress) {
        problem = ""
        if (name.isBlank()) { problem = "Escribe tu nombre para que el técnico te reconozca."; return }
        LocalStore.put("name", name.trim())
        LocalStore.put("address", if (server.port == com.monitoreosc.model.CONTROL_PORT) server.host else "${server.host}:${server.port}")
        LocalStore.put("cableOnly", if (cableOnly) "1" else "0")
        MusicianRuntime.invitation.value = null
        session.connect(server.copy(pin = server.pin.ifEmpty { pin }), name.trim(), audio = !cableOnly)
    }

    val whoAndWhere: @Composable ColumnScope.() -> Unit = {
        Text("Tu mezcla, en tus oídos", fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = Msc.critical)
        Field("Tu nombre", name, Modifier.fillMaxWidth(), "Ana, bajo, batería…") { name = it }

        val message = problem.ifEmpty { ui.message }
        if (message.isNotEmpty()) {
            val accent = if (ui.status == LinkStatus.Rejected || problem.isNotEmpty()) Msc.alert else Msc.next
            Text(
                message, Modifier.fillMaxWidth().notice(accent).padding(14.dp).semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 14.sp, lineHeight = 19.sp, color = Msc.critical,
            )
        }
        if (busy) QuietButton("Cancelar", { session.disconnect() }, Modifier.fillMaxWidth())
        else {
            invitation?.let { inv ->
                Panel(Modifier.fillMaxWidth(), "Invitación del código QR") {
                    Hint("Servidor en ${inv.host}")
                    MainButton("Entrar", { join(inv) }, Modifier.fillMaxWidth())
                }
            }

            val pinNeeded = found.any { it.reply.pin } || (ui.status == LinkStatus.Rejected && "PIN" in ui.message)
            if (pinNeeded) Field("PIN del servidor", pin, Modifier.fillMaxWidth(), "Te lo da el técnico") { pin = it.filter(Char::isDigit).take(8) }

            Panel(Modifier.fillMaxWidth(), "Servidores en esta red") {
                if (found.isEmpty()) {
                    Hint(if (scanned) "Todavía no aparece ninguno. Revisa que el teléfono esté en el WiFi del escenario, o escanea el código QR de la PC con la cámara." else "Buscando…")
                }
                found.forEach { server ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).glassBody(Msc.raised, 12.dp)
                            .clickable(role = Role.Button) { join(ServerAddress(server.host, server.reply.port)) }.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(server.reply.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint(server.host + if (server.reply.pin) " · pide PIN" else "")
                        }
                        Text("Entrar", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Msc.touch)
                    }
                }
            }
        }
    }
    val howToListen: @Composable ColumnScope.() -> Unit = {
        if (!busy) {
            Panel(Modifier.fillMaxWidth(), "Entrar con la dirección") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field("Dirección", address, Modifier.weight(1f), "192.168.0.10") { address = it }
                    MainButton("Entrar", {
                        val parsed = MusicianSession.parseAddress(address)
                        if (parsed == null) problem = "Esa dirección no es válida. Debe verse como 192.168.0.10" else join(parsed)
                    }, enabled = address.isNotBlank())
                }
            }

            SwitchRow("Mis audífonos van por cable a la interfaz", cableOnly, hint = "El teléfono solo controla la mezcla y no recibe audio.") { cableOnly = it }
            if (chooseOutput && !cableOnly) OutputPicker()
            Checklist()
            // En Windows las mismas pruebas están en el menú del servidor.
            if (!chooseOutput) QuietButton("Medir este teléfono y su WiFi", onTest, Modifier.fillMaxWidth())
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = if (chooseOutput) 0.dp else 16.dp).padding(top = if (chooseOutput) 0.dp else 14.dp), contentAlignment = Alignment.TopCenter) {
        Panes(Modifier.widthIn(max = if (maxWidth < 720.dp) 620.dp else maxWidth), breakAt = 720.dp, bottom = 16.dp, first = whoAndWhere, second = howToListen)
    }
}

@Composable
private fun OutputPicker() {
    val devices = remember { NativeEngine.listOutputDevices() }
    var id by remember { mutableStateOf(NativeAudioReceiver.deviceId) }
    Picker("Salida de audio", listOf(null) + devices, devices.firstOrNull { it.id == id }, { it?.name ?: "La predeterminada de Windows" }) {
        id = it?.id.orEmpty()
        NativeAudioReceiver.deviceId = id
    }
}

@Composable
private fun Checklist() {
    var checks by remember { mutableStateOf(DeviceChecks.run()) }
    LaunchedEffect(Unit) { while (true) { delay(2000); checks = DeviceChecks.run() } }
    Panel(Modifier.fillMaxWidth(), "Antes de tocar") {
        checks.forEach { c ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Dot(when (c.ok) { true -> Msc.signal; false -> Msc.alert; null -> Msc.muted }, Modifier.padding(top = 5.dp))
                Column {
                    Text(c.title, fontSize = 15.sp, color = Msc.text)
                    if (c.ok != true) Hint(c.hint)
                }
            }
        }
    }
}

private enum class MusicianTab(val label: String) { Mix("Mezcla"), Sound("Mi sonido"), Banks("Guardadas"), Band("Banda"), Link("Conexión") }

@Composable
private fun MusicianMixer(session: MusicianSession, ui: MusicianUi, lying: Boolean) {
    var tab by remember { mutableStateOf(MusicianTab.Mix) }
    val helping = ui.state.person.isNotEmpty()
    // Se cambia de pestaña cuando la mezcla ajena ya llegó, para no mover la propia por error.
    LaunchedEffect(ui.state.person) { if (helping) tab = MusicianTab.Mix }
    if (tab == MusicianTab.Band && !ui.state.helper) tab = MusicianTab.Mix
    val tabs = MusicianTab.entries.filter { it != MusicianTab.Band || ui.state.helper }
    var stats by remember { mutableStateOf(ClientStats()) }
    LaunchedEffect(ui.audio) { while (ui.audio) { stats = NativeClient.stats(); delay(500) } }
    val meters = rememberMeters(33, ui.audio) {
        if (ui.audio) NativeClient.meters().let { m -> FloatArray(33) { if (it < 32) m.getOrElse(it) { 0f } else NativeClient.stats().outputPeak } }
        else session.remoteMeters?.let { (it.inputs + it.output).toFloatArray() }
    }

    Column(Modifier.fillMaxSize()) {
        StatusBar(ui, stats)
        if (helping) HelpingBar(session, ui)
        FloatingDock(
            {
                val master: @Composable (Modifier) -> Unit = { MasterFader(ui.mix, { meters.value[32] }, it.padding(horizontal = 10.dp, vertical = 8.dp), session::edit) }
                val names: @Composable (Modifier) -> Unit = { m ->
                    Row(m.padding(horizontal = 6.dp).padding(bottom = 6.dp, top = if (lying) 6.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        tabs.forEach { t ->
                            Box(Modifier.weight(1f).heightIn(min = 46.dp).glassRow(tab == t, 15.dp, resting = false) { tab = t }, contentAlignment = Alignment.Center) {
                                Text(
                                    if (t == MusicianTab.Sound && helping) "Su sonido" else t.label, fontSize = if (tabs.size > 4) 12.sp else 14.sp, maxLines = 1,
                                    fontWeight = FontWeight.SemiBold, color = if (tab == t) Msc.touch else Msc.text,
                                )
                            }
                        }
                    }
                }
                // Con el teléfono acostado falta alto: la mezcla general y las pestañas comparten renglón.
                if (lying) Row(verticalAlignment = Alignment.CenterVertically) { master(Modifier.weight(1f)); names(Modifier.weight(1f)) }
                else Column { master(Modifier); names(Modifier) }
            },
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 8.dp),
        ) { covered, backdrop ->
            // Con `key`, un canal o un texto abiertos de una mezcla no se quedan en pantalla al pasar a otra.
            key(ui.state.person) {
                Box(Modifier.fillMaxSize().padding(horizontal = 2.dp)) {
                    when (tab) {
                        MusicianTab.Mix -> MixerList(ui.state.channels, ui.state.groupNames, ui.mix, { meters.value }, helping, session::edit, Modifier.fillMaxSize(), covered, backdrop)
                        MusicianTab.Sound -> Scrolled(covered, backdrop) {
                            Panel(Modifier.fillMaxWidth(), if (helping) "Sonido de toda su mezcla" else "Sonido de toda mi mezcla") { MasterEditor(ui.mix.master) { session.edit(MixEdit.master(it)) } }
                        }
                        MusicianTab.Banks -> Banks(session, ui, covered)
                        MusicianTab.Band -> Scrolled(covered, backdrop) { Band(session, ui) }
                        MusicianTab.Link -> Scrolled(covered, backdrop) { LinkPanel(session, ui, stats) }
                    }
                }
            }
        }
    }
}

/** Oye por la red o por una salida de la interfaz, no solo controla. */
private val MusicianUi.hears get() = audio || state.cablePair > 0

/** Siempre a la vista mientras se mueve una mezcla que no es la propia. */
@Composable
private fun HelpingBar(session: MusicianSession, ui: MusicianUi) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp)
            .notice(Msc.touch).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Mezcla de ${ui.state.personName}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Hint(if (ui.hears) "Escuchas lo mismo que ${ui.state.personName}" else "Lo que muevas lo oye ${ui.state.personName}", color = Msc.text)
        }
        MainButton("Volver a la mía", { session.assist("") })
    }
}

/** Solo la ve quien tiene permiso del técnico. */
@Composable
private fun Band(session: MusicianSession, ui: MusicianUi) {
    Panel(Modifier.fillMaxWidth(), "Ajustar la mezcla de otro músico") {
        Hint(if (ui.hears) "Vas a oír y mover su mezcla desde aquí. La tuya te espera como la dejaste." else "Vas a mover su mezcla desde aquí. La tuya te espera como la dejaste.")
        if (ui.message.isNotEmpty()) Hint(ui.message, color = Msc.alert)
        if (ui.state.people.isEmpty()) Hint("Aquí aparecerá cada músico cuando entre.")
        ui.state.people.forEach { p ->
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Dot(if (p.online) Msc.signal else Msc.line)
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 16.sp, color = Msc.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!p.online) Hint("Desconectado")
                }
                if (p.id == ui.state.person) Hint("En pantalla") else QuietButton("Ajustar", { session.assist(p.id) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CopyPanel(session: MusicianSession, ui: MusicianUi) {
    val helping = ui.state.person.isNotEmpty()
    val sources = (if (helping) listOf(PersonView("", "Mi mezcla")) else emptyList()) + ui.state.people.filter { it.id != ui.state.person }
    if (sources.isEmpty()) return
    var chosen by remember { mutableStateOf<String?>(null) }
    var sure by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf("") }
    val from = sources.firstOrNull { it.id == chosen }
    Panel(Modifier.fillMaxWidth(), "Copiar de un compañero") {
        Picker("De quién", sources, from, { it.name }, Modifier.fillMaxWidth()) { chosen = it.id; sure = false; done = "" }
        Hint("Solo sus grupos: ordena los canales igual y no cambia ningún volumen. Toda su mezcla: reemplaza la que está en pantalla.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sure && from != null) {
                MainButton("Sí, reemplazar", { session.copyFrom(from.id, CopyRequest.MIX) { done = "Mezcla copiada de ${from.name}." }; sure = false }, danger = true)
                QuietButton("Cancelar", { sure = false })
            } else {
                QuietButton("Solo sus grupos", { from?.let { f -> session.copyFrom(f.id, CopyRequest.GROUPS) { done = "Grupos copiados de ${f.name}." } } }, enabled = from != null)
                QuietButton("Toda su mezcla", { sure = true; done = "" }, enabled = from != null)
            }
        }
        if (ui.message.isNotEmpty()) Hint(ui.message, color = Msc.alert)
        else if (done.isNotEmpty()) Hint(done, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Msc.signal)
    }
}

@Composable
private fun Scrolled(covered: Dp, backdrop: GlassBackdrop, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    FitsAboveDock(backdrop, scroll.maxValue == 0)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 1000.dp).fillMaxHeight().verticalScroll(scroll).padding(bottom = covered),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }
}

@Composable
private fun StatusBar(ui: MusicianUi, stats: ClientStats) {
    val (color, text) = when {
        ui.status == LinkStatus.Reconnecting && !(ui.audio && stats.playing) -> Msc.alert to ui.message
        !ui.state.running -> Msc.next to "El servidor está detenido"
        !ui.state.sourceConnected -> Msc.alert to "El servidor perdió la interfaz de audio"
        ui.status == LinkStatus.Reconnecting -> Msc.next to "Suena, pero sin control de la mezcla"
        // Va aquí y no en un aviso aparte: los faders no deben moverse de lugar.
        ui.state.helpedBy.isNotEmpty() -> Msc.touch to "${ui.state.helpedBy} ajusta tu mezcla"
        !ui.audio -> Msc.signal to if (ui.state.cablePair > 0) "Salidas ${ui.state.cablePair * 2 - 1} y ${ui.state.cablePair * 2}" else "Solo control"
        stats.playing -> Msc.signal to (stats.estimatedLatencyMs?.let { String.format(Locale.US, "Sonando · %.0f ms", it) } ?: "Sonando")
        else -> Msc.next to stats.summary()
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(ui.state.serverName, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Msc.critical, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Dot(color)
        Text(text, fontSize = 13.sp, color = Msc.text, maxLines = 2)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Banks(session: MusicianSession, ui: MusicianUi, covered: Dp) {
    var name by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<String?>(null) }
    Panes(bottom = covered, first = {
        Panel(Modifier.fillMaxWidth(), "Guardar esta mezcla") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Nombre", name, Modifier.weight(1f), "Domingo, acústico…") { name = it }
                MainButton("Guardar", { session.bank(BankRequest.SAVE, name.trim()); name = "" }, enabled = name.isNotBlank())
            }
            if (ui.message.isNotEmpty()) Hint(ui.message, color = Msc.alert)
        }
        Panel(Modifier.fillMaxWidth(), if (ui.state.person.isEmpty()) "Mis mezclas" else "Mezclas de ${ui.state.personName}") {
            if (ui.state.banks.isEmpty()) Hint("Aquí aparecerán las mezclas que guardes. Se quedan en la PC del técnico.")
            ui.state.banks.forEach { bank ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(bank, Modifier.weight(1f), fontSize = 16.sp, color = Msc.text)
                    if (deleting == bank) {
                        MainButton("Borrar", { session.bank(BankRequest.DELETE, bank); deleting = null }, danger = true)
                        QuietButton("No", { deleting = null })
                    } else {
                        QuietButton("Borrar", { deleting = bank })
                        MainButton("Usar", { session.bank(BankRequest.LOAD, bank) })
                    }
                }
            }
        }
    }, second = {
        CopyPanel(session, ui)
        Panel(Modifier.fillMaxWidth(), "Empezar de cero") {
            Hint("Pone todos los canales en su volumen inicial y quita los efectos. Los grupos se quedan. Guarda antes si quieres conservar esta mezcla.")
            var sure by remember { mutableStateOf(false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sure) {
                    MainButton("Sí, reiniciar", { session.edit(MixEdit(MixEdit.RESET)); sure = false }, danger = true)
                    QuietButton("Cancelar", { sure = false })
                } else QuietButton(if (ui.state.person.isEmpty()) "Reiniciar mi mezcla" else "Reiniciar su mezcla", { sure = true })
            }
        }
    })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkPanel(session: MusicianSession, ui: MusicianUi, s: ClientStats) {
    if (ui.audio) {
        Panel(Modifier.fillMaxWidth(), "Retraso y red") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Reading("Retraso estimado", s.estimatedLatencyMs?.let { ms1(it) } ?: "—")
                Reading("Salida de este equipo", if (s.outputLatencyMs < 0) "—" else ms1(s.outputLatencyMs))
                Reading("Colchón contra cortes", ms1(s.bufferMs))
                Reading("Variación de la red", ms1(s.jitterMs))
                Reading("Viaje de ida y vuelta", if (s.rttMs < 0) "—" else ms1(s.rttMs))
                Reading("Cortes", s.dropouts.toString(), color = if (s.dropouts > 3) Msc.alert else Msc.critical)
                Reading("Paquetes rescatados", s.framesRecovered.toString())
                if (s.xRuns >= 0) Reading("Tropiezos de este equipo", s.xRuns.toString())
            }
            if (s.outputLatencyMs > 35) {
                Hint("Este equipo tarda ${ms1(s.outputLatencyMs)} solo en sacar el sonido. Para tocar o cantar conviene otro teléfono, o usar los audífonos por cable a la interfaz.", color = Msc.next)
            }
        }
        val profile by session.profile.collectAsState()
        Panel(Modifier.fillMaxWidth(), "Cuánto arriesgar") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LatencyProfile.entries.forEach { p -> Choice(p.label, profile == p) { session.changeProfile(p) } }
            }
            Hint(profile.hint + ". El técnico también lo puede cambiar desde la PC.")
        }
    }
    Panel(Modifier.fillMaxWidth(), "Sesión") {
        Hint("${ui.state.serverName} · ${ui.server?.host.orEmpty()}")
        QuietButton("Salir", { session.disconnect() })
    }
}

private fun ms1(v: Double) = String.format(Locale.US, "%.1f ms", v)
