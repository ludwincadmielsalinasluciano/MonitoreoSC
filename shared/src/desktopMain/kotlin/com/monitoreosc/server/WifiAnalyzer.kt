package com.monitoreosc.server

import java.util.concurrent.TimeUnit

data class NearbyNetwork(val ssid: String, val signal: Int, val channel: Int, val ghz5: Boolean)

data class ChannelScore(val channel: Int, val busy: Int, val networks: Int)

data class WifiReport(
    val networks: List<NearbyNetwork>,
    val connectedSsid: String?,
    val connectedChannel: Int?,
    val best: ChannelScore?,
    val scores: List<ChannelScore>,
    val advice: String,
)

/** Mira las redes vecinas con las herramientas de Windows y propone el canal más libre de 5 GHz. */
object WifiAnalyzer {
    // Bloques de 80 MHz que casi todos los routers permiten sin esperar por radares (DFS).
    private val candidates = listOf(36, 40, 44, 48, 149, 153, 157, 161)

    fun analyze(): Result<WifiReport> = runCatching {
        val networks = parseNetworks(run("netsh", "wlan", "show", "networks", "mode=bssid"))
        val (ssid, channel) = parseInterface(run("netsh", "wlan", "show", "interfaces"))
        check(networks.isNotEmpty() || channel != null) {
            "Windows no entregó la lista de redes. Enciende el WiFi y la Ubicación en Configuración › Privacidad."
        }
        report(networks, ssid, channel)
    }

    internal fun report(networks: List<NearbyNetwork>, ssid: String?, channel: Int?): WifiReport {
        // La red propia no compite consigo misma.
        val others = networks.filter { it.ssid != ssid || it.ssid.isEmpty() }
        val scores = candidates.map { c ->
            val near = others.filter { it.ghz5 && overlaps80(it.channel, c) }
            ChannelScore(c, near.sumOf { it.signal }, near.size)
        }
        val best = scores.minByOrNull { it.busy }
        val current = channel?.let { c -> scores.firstOrNull { overlaps80(it.channel, c) } }
        val advice = when {
            channel != null && channel <= 14 ->
                "Esta PC está en 2.4 GHz (canal $channel). Usa la banda de 5 GHz del router: es lo que más reduce los cortes."
            best == null -> ""
            current != null && current.busy <= best.busy + 40 ->
                "Tu canal $channel está bien. No hace falta cambiarlo."
            channel != null ->
                "En el router, cambia el canal de 5 GHz a ${best.channel}: ahora compites con ${current?.networks ?: 0} redes vecinas y ahí hay ${best.networks}."
            else -> "Pon el router en el canal ${best.channel} de 5 GHz. Conecta esta PC al router con cable."
        }
        return WifiReport(networks.sortedByDescending { it.signal }, ssid, channel, best, scores, advice)
    }

    private fun overlaps80(a: Int, b: Int): Boolean = block80(a) == block80(b)
    private fun block80(channel: Int): Int = when (channel) {
        in 36..64 -> (channel - 36) / 16
        in 100..144 -> 10 + (channel - 100) / 16
        in 149..177 -> 20 + (channel - 149) / 16
        else -> -channel
    }

    /**
     * `netsh` responde en el idioma de Windows, así que se reconoce la forma de los valores y no
     * sus etiquetas: tras cada BSSID, el porcentaje es la señal y el primer número suelto, el canal.
     */
    internal fun parseNetworks(text: String): List<NearbyNetwork> {
        val out = mutableListOf<NearbyNetwork>()
        var ssid = ""
        var inBssid = false
        var signal: Int? = null
        var channel: Int? = null
        fun flush() {
            val s = signal
            val c = channel
            if (inBssid && s != null && c != null) out += NearbyNetwork(ssid, s, c, c > 14)
            signal = null
            channel = null
        }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val value = line.substringAfter(':', "").trim()
            when {
                Regex("^SSID \\d+").containsMatchIn(line) -> {
                    flush()
                    inBssid = false
                    ssid = value
                }
                Regex("^BSSID \\d+").containsMatchIn(line) -> {
                    flush()
                    inBssid = true
                }
                inBssid && signal == null && Regex("^\\d{1,3}%$").matches(value) -> signal = value.dropLast(1).toInt()
                inBssid && channel == null && Regex("^\\d{1,3}$").matches(value) && value.toInt() in 1..196 && signal != null -> channel = value.toInt()
            }
        }
        flush()
        return out
    }

    internal fun parseInterface(text: String): Pair<String?, Int?> {
        var ssid: String? = null
        var channel: Int? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val value = line.substringAfter(':', "").trim()
            if (Regex("^SSID\\s*:").containsMatchIn(line)) ssid = value.ifEmpty { null }
            if (Regex("^(Canal|Channel|Kanal|Canale)\\s*:").containsMatchIn(line)) channel = value.toIntOrNull()
        }
        return ssid to channel
    }

    private fun run(vararg command: String): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        process.outputStream.close()
        val bytes = process.inputStream.readBytes()
        process.waitFor(5, TimeUnit.SECONDS)
        // netsh escribe en UTF-8 o en la página de códigos de la consola, según la versión.
        val utf8 = bytes.decodeToString()
        return if ('\uFFFD' in utf8) String(bytes, charset("windows-1252")) else utf8
    }
}
