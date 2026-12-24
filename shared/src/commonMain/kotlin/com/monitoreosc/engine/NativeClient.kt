package com.monitoreosc.engine

/**
 * Cuánto arriesga el colchón. Más segundos de memoria = menos cortes y un poco más de retraso.
 * `freezes` son las veces que la red debe congelarse en ese tiempo para aceptar más retraso.
 */
enum class LatencyProfile(val label: String, val hint: String, val marginFrames: Float, val holdSeconds: Int, val freezes: Int) {
    Fast("Mínimo retraso", "Para redes muy buenas", 1f, 45, 3),
    Balanced("Equilibrado", "Recomendado", 1.5f, 240, 3),
    Safe("Sin cortes", "Para WiFi saturado", 4f, 900, 1);

    companion object {
        /** null si está vacío o viene de una versión que tiene otros nombres. */
        fun of(name: String?): LatencyProfile? = entries.firstOrNull { it.name == name }
    }
}

data class ClientStats(
    val running: Boolean = false,
    val audioOpen: Boolean = false,
    val playing: Boolean = false,
    val packets: Long = 0,
    val msSinceLastPacket: Int = -1,
    val framesPlayed: Long = 0,
    val framesLost: Long = 0,
    val framesRecovered: Long = 0,
    val dropouts: Long = 0,
    val bufferMs: Double = 0.0,
    val targetMs: Double = 0.0,
    val jitterMs: Double = 0.0,
    val driftPpm: Double = 0.0,
    val rttMs: Double = -1.0,
    val outputPeak: Float = 0f,
    val outputLatencyMs: Double = -1.0,
    val sampleRate: Int = 0,
    val framesPerBurst: Int = 0,
    val xRuns: Int = -1,
    val audioApi: Int = 0,
    val exclusive: Boolean = false,
) {
    val receiving get() = msSinceLastPacket in 0..500

    /**
     * Retraso desde que el servidor mezcla hasta el audífono. Suma lo que se puede medir (viaje
     * por la red, colchón y salida del equipo) más los 5 ms de Opus. No incluye la interfaz.
     */
    val estimatedLatencyMs: Double?
        get() = if (!playing || rttMs < 0 || outputLatencyMs < 0) null else rttMs / 2 + bufferMs + outputLatencyMs + 5.0
}

/** Receptor de audio nativo. Es único por proceso, igual que la salida de audio que ocupa. */
object NativeClient {
    fun start(
        ip: String, port: Int, token: Long, deviceId: String, bufferFrames: Int, exclusive: Boolean, profile: LatencyProfile,
    ): Int {
        if (!NativeEngine.isAvailable()) return -3
        return nativeStart(ip, port, token, deviceId, bufferFrames, exclusive, profile.marginFrames, profile.holdSeconds, profile.freezes)
    }

    fun stop() {
        if (NativeEngine.isAvailable()) nativeStop()
    }

    fun setProfile(profile: LatencyProfile) {
        if (NativeEngine.isAvailable()) nativeSetTuning(profile.marginFrames, profile.holdSeconds, profile.freezes)
    }

    fun setVolume(gain: Float) {
        if (NativeEngine.isAvailable()) nativeSetVolume(gain)
    }

    fun stats(): ClientStats {
        if (!NativeEngine.isAvailable()) return ClientStats()
        val v = nativeReadStats()
        return ClientStats(
            running = v[0] > 0.5, audioOpen = v[1] > 0.5, playing = v[2] > 0.5,
            packets = v[3].toLong(), msSinceLastPacket = v[4].toInt(),
            framesPlayed = v[5].toLong(), framesLost = v[6].toLong(), framesRecovered = v[7].toLong(), dropouts = v[8].toLong(),
            bufferMs = v[9], targetMs = v[10], jitterMs = v[11], driftPpm = v[12], rttMs = v[13], outputPeak = v[14].toFloat(),
            outputLatencyMs = v[15], sampleRate = v[16].toInt(), framesPerBurst = v[17].toInt(), xRuns = v[18].toInt(),
            audioApi = v[19].toInt(), exclusive = v[20].toInt() == 0,
        )
    }

    fun meters(): FloatArray = if (NativeEngine.isAvailable()) nativeReadMeters() else FloatArray(0)

    @JvmStatic private external fun nativeStart(
        ip: String, port: Int, token: Long, deviceId: String, bufferFrames: Int, exclusive: Boolean,
        marginFrames: Float, holdSeconds: Int, freezes: Int,
    ): Int
    @JvmStatic private external fun nativeStop()
    @JvmStatic private external fun nativeSetTuning(marginFrames: Float, holdSeconds: Int, freezes: Int)
    @JvmStatic private external fun nativeSetVolume(gain: Float)
    @JvmStatic private external fun nativeReadStats(): DoubleArray
    @JvmStatic private external fun nativeReadMeters(): FloatArray
}
