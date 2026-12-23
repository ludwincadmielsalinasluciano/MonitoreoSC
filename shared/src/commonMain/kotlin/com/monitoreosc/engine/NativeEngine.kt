package com.monitoreosc.engine

expect object NativeLoader {
    fun ensureLoaded(): Boolean
}

expect object PlatformNetwork {
    fun localIpv4Addresses(): List<String>
    fun acquireLowLatencyWifiLock(): () -> Unit
}

object NativeEngine {
    private var loaded: Boolean? = null

    fun isAvailable(): Boolean {
        val current = loaded
        if (current != null) return current
        val ok = runCatching { NativeLoader.ensureLoaded() }.getOrDefault(false)
        loaded = ok
        return ok
    }

    fun listOutputDevices(): List<AudioDevice> {
        if (!isAvailable()) return emptyList()
        return runCatching { nativeListOutputDevices().mapNotNull(::parseDeviceLine) }.getOrDefault(emptyList())
    }

    fun listInputDevices(): List<AudioDevice> {
        if (!isAvailable()) return emptyList()
        return runCatching { nativeListInputDevices().mapNotNull(::parseDeviceLine) }.getOrDefault(emptyList())
    }

    fun openTestOutput(deviceId: String, preferredBufferFrames: Int = 0, exclusive: Boolean = false): Int {
        if (!isAvailable()) return -3
        return runCatching { nativeOpenTestOutput(deviceId, preferredBufferFrames, exclusive) }.getOrDefault(-4)
    }

    fun closeTestOutput() {
        if (!isAvailable()) return
        runCatching { nativeCloseTestOutput() }
    }

    fun setTestTone(enabled: Boolean) {
        if (!isAvailable()) return
        runCatching { nativeSetTestTone(enabled) }
    }

    fun readOutputMetrics(): OutputMetrics {
        if (!isAvailable()) return OutputMetrics()
        val vals = runCatching { nativeReadOutputMetrics() }.getOrNull() ?: return OutputMetrics()
        if (vals.size < 10) return OutputMetrics()
        return OutputMetrics(
            audioApi = vals[0].toInt(),
            sampleRate = vals[1].toInt(),
            channelCount = vals[2].toInt(),
            framesPerBurst = vals[3].toInt(),
            bufferSizeFrames = vals[4].toInt(),
            bufferCapacityFrames = vals[5].toInt(),
            sharingMode = vals[6].toInt(),
            xRunCount = vals[7].toInt(),
            latencyMillis = vals[8],
            callbackCount = vals[9].toLong(),
        )
    }

    fun runCpuBenchmark(channels: Int, musicians: Int, durationMs: Int, mode: Int): CpuBenchResult? {
        if (!isAvailable()) return null
        val vals = runCatching {
            nativeRunCpuBenchmark(channels, musicians, durationMs, mode)
        }.getOrNull() ?: return null
        if (vals.size < 6) return null
        return CpuBenchResult(
            channels = channels,
            musicians = musicians,
            mode = mode,
            meanCorePercent = vals[0],
            p999BlockMs = vals[1],
            maxBlockMs = vals[2],
            overruns = vals[3].toInt(),
            totalBlocks = vals[4].toInt(),
            opusBitrateKbps = vals[5],
        )
    }

    private fun parseDeviceLine(line: String): AudioDevice? {
        val parts = line.split('\t')
        if (parts.size < 7) return null
        return AudioDevice(
            id = parts[0],
            name = parts[1],
            minChannels = parts[2].toIntOrNull() ?: 1,
            maxChannels = parts[3].toIntOrNull() ?: 2,
            nativeSampleRate = parts[4].toIntOrNull() ?: 0,
            isDefault = parts[5] == "1",
            isInput = parts[6] == "1",
        )
    }

    @JvmStatic private external fun nativeListOutputDevices(): Array<String>
    @JvmStatic private external fun nativeListInputDevices(): Array<String>
    @JvmStatic private external fun nativeOpenTestOutput(deviceId: String, preferredBufferFrames: Int, exclusive: Boolean): Int
    @JvmStatic private external fun nativeCloseTestOutput()
    @JvmStatic private external fun nativeSetTestTone(enabled: Boolean)
    @JvmStatic private external fun nativeReadOutputMetrics(): DoubleArray
    @JvmStatic private external fun nativeRunCpuBenchmark(channels: Int, musicians: Int, durationMs: Int, mode: Int): DoubleArray
}
