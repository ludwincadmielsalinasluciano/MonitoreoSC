package com.monitoreosc.engine

data class AudioDevice(
    val id: String,
    val name: String,
    val minChannels: Int,
    val maxChannels: Int,
    val nativeSampleRate: Int,
    val isDefault: Boolean,
    val isInput: Boolean,
)

data class OutputMetrics(
    val audioApi: Int = 0,
    val sampleRate: Int = 0,
    val channelCount: Int = 0,
    val framesPerBurst: Int = 0,
    val bufferSizeFrames: Int = 0,
    val bufferCapacityFrames: Int = 0,
    val sharingMode: Int = -1,
    val xRunCount: Int = -1,
    val latencyMillis: Double = -1.0,
    val callbackCount: Long = 0,
) {
    val apiLabel: String
        get() = when (audioApi) {
            1 -> "OpenSL ES"
            2 -> "AAudio"
            3 -> "WASAPI"
            4 -> "ASIO"
            else -> "Sin abrir"
        }

    val sharingLabel: String
        get() = when (sharingMode) {
            0 -> "Exclusive"
            1 -> "Shared"
            else -> "—"
        }

    val passesPhase01: Boolean
        get() = latencyMillis > 0.0 && latencyMillis <= 20.0
}

data class CpuBenchResult(
    val channels: Int,
    val musicians: Int,
    val mode: Int,
    val meanCorePercent: Double,
    val p999BlockMs: Double,
    val maxBlockMs: Double,
    val overruns: Int,
    val totalBlocks: Int,
    val opusBitrateKbps: Double,
) {
    val modeLabel: String
        get() = when (mode) {
            0 -> "Solo mezcla"
            1 -> "DSP compartido + Opus"
            else -> "DSP propio + Opus (peor caso)"
        }

    val passesPhase04: Boolean
        get() = meanCorePercent < 50.0 && overruns == 0
}

data class WifiProbeStats(
    val running: Boolean = false,
    val mode: String = "",
    val packetsSent: Long = 0,
    val packetsReceived: Long = 0,
    val uniqueFrames: Long = 0,
    val grossLost: Long = 0,
    val recoveredByN1: Long = 0,
    val finalLost: Long = 0,
    val grossLossPct: Double = 0.0,
    val finalLossPct: Double = 0.0,
    val meanJitterMs: Double = 0.0,
    val p999JitterMs: Double = 0.0,
    val maxJitterMs: Double = 0.0,
    val statusText: String = "Listo",
) {
    val passesPhase02: Boolean
        get() = packetsReceived > 0 && finalLossPct < 0.1 && p999JitterMs <= 10.0
}
