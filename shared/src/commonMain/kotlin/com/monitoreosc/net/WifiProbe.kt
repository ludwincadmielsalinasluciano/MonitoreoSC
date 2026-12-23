package com.monitoreosc.net

import com.monitoreosc.engine.WifiProbeStats
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.floor
import kotlin.math.min

/**
 * Implementacion compartida (Windows + Android) del protocolo UDP "MSC0" de 2.5 ms
 * con copia redundante N-1 para ejecutar la prueba Fase 0.2 directamente desde la app.
 */
class WifiProbe {
    companion object {
        const val MAGIC: Int = 0x4D534330 // "MSC0"
        const val VERSION: Byte = 1
        const val FLAG_HAS_PREV: Byte = 0x01
        const val HEADER_SIZE = 24
        const val FRAME_BYTES = 50
        const val DEFAULT_PORT = 9940
        private const val FRAME_NS = 2_500_000L
        private const val WINDOW_SIZE = 64
    }

    private val cancelFlag = AtomicBoolean(false)

    fun cancel() {
        cancelFlag.set(true)
    }

    fun runSender(
        destIp: String,
        port: Int,
        durationSeconds: Int,
        musicians: Int,
        onProgress: (WifiProbeStats) -> Unit,
    ): WifiProbeStats {
        cancelFlag.set(false)
        val totalFrames = (durationSeconds.coerceAtLeast(1) * 400L)
        val addr = InetAddress.getByName(destIp)
        val socket = DatagramSocket()
        var sentPackets = 0L

        val currPayload = ByteArray(FRAME_BYTES) { 0x5A }
        val prevPayload = ByteArray(FRAME_BYTES) { 0xA5.toByte() }
        val buf = ByteArray(HEADER_SIZE + FRAME_BYTES * 2)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        val startNs = System.nanoTime()
        var lastReportNs = startNs

        return try {
            for (seq in 0L until totalFrames) {
                if (cancelFlag.get()) break
                val dueNs = startNs + seq * FRAME_NS
                waitUntilNanos(dueNs)

                val nowUs = System.nanoTime() / 1_000L
                val hasPrev = seq > 0L
                val pktLen = HEADER_SIZE + FRAME_BYTES + if (hasPrev) FRAME_BYTES else 0

                for (mix in 0 until musicians.coerceAtLeast(1)) {
                    bb.clear()
                    bb.putInt(MAGIC)
                    bb.put(VERSION)
                    bb.put(mix.toByte())
                    bb.put(if (hasPrev) FLAG_HAS_PREV else 0)
                    bb.put(120.toByte())
                    bb.putInt(seq.toInt())
                    bb.putLong(nowUs)
                    bb.putShort(FRAME_BYTES.toShort())
                    bb.putShort((if (hasPrev) FRAME_BYTES else 0).toShort())
                    bb.put(currPayload)
                    if (hasPrev) bb.put(prevPayload)

                    val packet = DatagramPacket(buf, pktLen, addr, port)
                    socket.send(packet)
                    sentPackets++
                }

                val nowNs = System.nanoTime()
                if (nowNs - lastReportNs >= 500_000_000L) {
                    lastReportNs = nowNs
                    val elapsed = (nowNs - startNs) / 1_000_000_000.0
                    onProgress(
                        WifiProbeStats(
                            running = true,
                            mode = "Emisor",
                            packetsSent = sentPackets,
                            statusText = "Enviando a $destIp:$port (${elapsed.toInt()}s / ${durationSeconds}s)",
                        ),
                    )
                }
            }
            WifiProbeStats(
                running = false,
                mode = "Emisor",
                packetsSent = sentPackets,
                statusText = if (cancelFlag.get()) "Envio cancelado" else "Envio finalizado ($sentPackets paquetes)",
            )
        } finally {
            socket.close()
        }
    }

    fun runReceiver(
        port: Int,
        durationSeconds: Int,
        onProgress: (WifiProbeStats) -> Unit,
    ): WifiProbeStats {
        cancelFlag.set(false)
        val socket = DatagramSocket(port)
        socket.receiveBufferSize = 1024 * 1024
        socket.soTimeout = 200

        val recvBuf = ByteArray(2048)
        val bb = ByteBuffer.wrap(recvBuf).order(ByteOrder.LITTLE_ENDIAN)
        val slotOccupied = BooleanArray(WINDOW_SIZE)
        val slotRecovered = BooleanArray(WINDOW_SIZE)
        val slotSeq = LongArray(WINDOW_SIZE) { -1L }
        val jitterSamples = ArrayList<Double>(durationSeconds.coerceAtLeast(1) * 400)

        var started = false
        var firstSeq = 0L
        var highestSeq = 0L
        var expectedNext = 0L
        var baseOffsetUs = 0L
        var hasBaseOffset = false
        var packetsRecv = 0L
        var uniqueFrames = 0L
        var grossLost = 0L
        var recovered = 0L
        var finalLost = 0L
        var sumJitterMs = 0.0
        var maxJitterMs = 0.0
        var lastPacketNs = 0L

        fun recordSlot(idx: Int) {
            if (slotOccupied[idx]) {
                uniqueFrames++
                if (slotRecovered[idx]) {
                    recovered++
                    grossLost++
                }
            } else {
                grossLost++
                finalLost++
            }
            slotOccupied[idx] = false
            slotRecovered[idx] = false
            slotSeq[idx] = -1L
        }

        fun buildStats(running: Boolean, status: String): WifiProbeStats {
            val expectedTotal = uniqueFrames + finalLost
            val grossPct = if (expectedTotal > 0) 100.0 * grossLost / expectedTotal else 0.0
            val finalPct = if (expectedTotal > 0) 100.0 * finalLost / expectedTotal else 0.0
            val meanJ = if (jitterSamples.isNotEmpty()) sumJitterMs / jitterSamples.size else 0.0
            val p999 = if (jitterSamples.isNotEmpty()) {
                val copy = jitterSamples.toDoubleArray()
                copy.sort()
                val idx = min(copy.size - 1, floor(0.999 * copy.size).toInt())
                copy[idx]
            } else {
                0.0
            }
            return WifiProbeStats(
                running = running,
                mode = "Receptor",
                packetsReceived = packetsRecv,
                uniqueFrames = uniqueFrames,
                grossLost = grossLost,
                recoveredByN1 = recovered,
                finalLost = finalLost,
                grossLossPct = grossPct,
                finalLossPct = finalPct,
                meanJitterMs = meanJ,
                p999JitterMs = p999,
                maxJitterMs = maxJitterMs,
                statusText = status,
            )
        }

        val startNs = System.nanoTime()
        val endNs = startNs + (durationSeconds.coerceAtLeast(1) + 2L) * 1_000_000_000L
        var lastReportNs = startNs

        return try {
            while (!cancelFlag.get() && System.nanoTime() < endNs) {
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    if (lastPacketNs != 0L && System.nanoTime() - lastPacketNs > 1_500_000_000L) break
                    continue
                }

                val nowNs = System.nanoTime()
                lastPacketNs = nowNs
                if (packet.length < HEADER_SIZE) continue

                bb.position(0)
                val magic = bb.int
                val ver = bb.get()
                val mixId = bb.get().toInt() and 0xFF
                val flags = bb.get().toInt() and 0xFF
                bb.get() // frameSamplesCode
                val seq = bb.int.toLong() and 0xFFFF_FFFFL
                val senderTimeUs = bb.long
                val currBytes = bb.short.toInt() and 0xFFFF
                val prevBytes = bb.short.toInt() and 0xFFFF

                if (magic != MAGIC || ver != VERSION || mixId != 0) continue
                if (packet.length < HEADER_SIZE + currBytes + prevBytes) continue

                packetsRecv++
                if (!started) {
                    started = true
                    firstSeq = seq
                    highestSeq = seq
                    expectedNext = seq
                }

                val arrivalUs = nowNs / 1_000L
                val offsetUs = arrivalUs - senderTimeUs
                if (!hasBaseOffset) {
                    baseOffsetUs = offsetUs
                    hasBaseOffset = true
                } else {
                    if (offsetUs < baseOffsetUs) baseOffsetUs = offsetUs
                    val jitterMs = (offsetUs - baseOffsetUs) * 0.001
                    sumJitterMs += jitterMs
                    if (jitterMs > maxJitterMs) maxJitterMs = jitterMs
                    if (jitterSamples.size < 300_000) jitterSamples.add(jitterMs)
                }

                if (seq < expectedNext) continue
                if (seq > highestSeq) highestSeq = seq

                while (seq - expectedNext >= WINDOW_SIZE) {
                    val idx = (expectedNext % WINDOW_SIZE).toInt()
                    if (slotOccupied[idx] && slotSeq[idx] != expectedNext) slotOccupied[idx] = false
                    recordSlot(idx)
                    expectedNext++
                }

                val currIdx = (seq % WINDOW_SIZE).toInt()
                slotOccupied[currIdx] = true
                slotRecovered[currIdx] = false
                slotSeq[currIdx] = seq

                val hasPrev = (flags and FLAG_HAS_PREV.toInt()) != 0 && prevBytes > 0 && seq > firstSeq
                if (hasPrev) {
                    val prevSeq = seq - 1
                    if (prevSeq >= expectedNext) {
                        val prevIdx = (prevSeq % WINDOW_SIZE).toInt()
                        if (!slotOccupied[prevIdx] || slotSeq[prevIdx] != prevSeq) {
                            slotOccupied[prevIdx] = true
                            slotRecovered[prevIdx] = true
                            slotSeq[prevIdx] = prevSeq
                        }
                    }
                }

                if (nowNs - lastReportNs >= 500_000_000L) {
                    lastReportNs = nowNs
                    onProgress(buildStats(true, "Escuchando en puerto $port..."))
                }
            }

            if (started) {
                while (expectedNext <= highestSeq) {
                    val idx = (expectedNext % WINDOW_SIZE).toInt()
                    if (slotOccupied[idx] && slotSeq[idx] != expectedNext) slotOccupied[idx] = false
                    recordSlot(idx)
                    expectedNext++
                }
            }

            val finalStatus = if (cancelFlag.get()) "Recepcion cancelada" else "Prueba completada"
            buildStats(false, finalStatus)
        } finally {
            socket.close()
        }
    }

    private fun waitUntilNanos(targetNs: Long) {
        while (!cancelFlag.get()) {
            val remain = targetNs - System.nanoTime()
            if (remain <= 0L) return
            if (remain > 1_200_000L) {
                LockSupport.parkNanos(400_000L)
            } else {
                Thread.onSpinWait()
            }
        }
    }
}
