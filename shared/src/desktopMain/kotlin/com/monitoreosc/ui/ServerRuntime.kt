package com.monitoreosc.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.monitoreosc.model.DISCOVERY_PORT
import com.monitoreosc.net.DiscoveryResponder
import com.monitoreosc.server.ControlServer
import com.monitoreosc.server.MonitorHub
import com.monitoreosc.server.NativeServer
import com.monitoreosc.server.ServerEngine
import com.monitoreosc.server.ShowStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Une el motor, el estado, el control por red y el descubrimiento mientras la app está abierta. */
class ServerRuntime(
    val engine: ServerEngine = NativeServer,
    val store: ShowStore = ShowStore(),
    discoveryPort: Int = DISCOVERY_PORT,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : AutoCloseable {
    val hub = MonitorHub(engine, store, nowMs)
    val control = ControlServer(hub)
    private val discovery = DiscoveryResponder(discoveryPort, hub::discoveryReply)
    /** Vive más que cualquier pantalla: abrir un driver no se cancela por cambiar de pestaña. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val controlOk = control.start(hub.state.value.settings.httpPort) != 0
    val discoveryOk = discovery.start()

    fun io(block: suspend CoroutineScope.() -> Unit) = scope.launch(Dispatchers.IO, block = block)

    override fun close() {
        discovery.stop()
        control.stop()
        hub.close()
        scope.cancel()
    }
}

val LocalServer = staticCompositionLocalOf<ServerRuntime> { error("Falta el servidor") }
