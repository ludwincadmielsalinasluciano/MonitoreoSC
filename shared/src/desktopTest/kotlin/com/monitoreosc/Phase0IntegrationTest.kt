package com.monitoreosc

import com.monitoreosc.engine.NativeEngine
import com.monitoreosc.net.WifiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class Phase0IntegrationTest {
    @Test
    fun nativeEngineLoadsAndBenchmarks16x4() {
        assertTrue("monitoreo_engine.dll debe cargarse por JNI", NativeEngine.isAvailable())
        val outputs = NativeEngine.listOutputDevices()
        val inputs = NativeEngine.listInputDevices()
        assertNotNull(outputs)
        assertNotNull(inputs)

        val bench = NativeEngine.runCpuBenchmark(channels = 16, musicians = 4, durationMs = 500, mode = 1)
        assertNotNull("Benchmark 16x4 no debe ser nulo", bench)
        assertTrue("meanCorePercent debe ser > 0", bench!!.meanCorePercent > 0.0)
        assertTrue("opusBitrateKbps debe ser > 0", bench.opusBitrateKbps > 0.0)
        println("JNI 16x4 DSP+Opus: ${bench.meanCorePercent}% core, p99.9=${bench.p999BlockMs}ms, opus=${bench.opusBitrateKbps}kbps")
    }

    @Test
    fun wifiProbeLoopbackZeroLoss() {
        val recvProbe = WifiProbe()
        val sendProbe = WifiProbe()
        val port = 19940
        var recvResult = com.monitoreosc.engine.WifiProbeStats()

        val receiver = thread {
            recvResult = recvProbe.runReceiver(port = port, durationSeconds = 2) {}
        }
        Thread.sleep(150)
        sendProbe.runSender(destIp = "127.0.0.1", port = port, durationSeconds = 1, musicians = 1) {}
        receiver.join(5_000)

        assertTrue("Debe recibir al menos 350 tramas en 1 s", recvResult.packetsReceived >= 350)
        assertEquals("Pérdida final en loopback debe ser 0", 0L, recvResult.finalLost)
    }
}
