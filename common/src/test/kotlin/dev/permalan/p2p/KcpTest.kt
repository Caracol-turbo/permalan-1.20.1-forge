package dev.permalan.p2p

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.PriorityQueue
import java.util.Random

class KcpTest {

    private class InFlightPacket(
        val deliverAtMs: Long,
        val seq: Long,
        val toPeerB: Boolean,
        val bytes: ByteArray,
    ) : Comparable<InFlightPacket> {
        override fun compareTo(other: InFlightPacket): Int {
            val t = deliverAtMs.compareTo(other.deliverAtMs)
            return if (t != 0) t else seq.compareTo(other.seq)
        }
    }

    private class SimulatedLink(
        seed: Long,
        private val lossRate: Double,
        private val minDelayMs: Int,
        private val maxJitterMs: Int,
        private val reorderRate: Double,
    ) {
        private val rng = Random(seed)
        private val queue = PriorityQueue<InFlightPacket>()
        private var seqCounter = 0L
        var packetsSent = 0L
            private set
        var packetsDropped = 0L
            private set

        fun enqueue(nowMs: Long, toPeerB: Boolean, bytes: ByteArray) {
            packetsSent++
            if (rng.nextDouble() < lossRate) {
                packetsDropped++
                return
            }
            var delay = minDelayMs + if (maxJitterMs > 0) rng.nextInt(maxJitterMs + 1) else 0
            if (rng.nextDouble() < reorderRate) {
                delay += 5 + rng.nextInt(25)
            }
            queue.add(InFlightPacket(nowMs + delay, seqCounter++, toPeerB, bytes.copyOf()))
        }

        fun deliverDue(nowMs: Long, peerA: Kcp, peerB: Kcp) {
            while (true) {
                val head = queue.peek() ?: break
                if (head.deliverAtMs > nowMs) break
                queue.poll()
                val target = if (head.toPeerB) peerB else peerA
                val rc = target.input(head.bytes, head.bytes.size)
                assertEquals(0, rc, "Expected valid input packet to be accepted")
            }
        }
    }

    @Test
    fun `deliver 2 MB with 0 percent loss and reordering within bounded virtual time`() {
        runTransferTest(lossRate = 0.0, reorderRate = 0.25, seed = 1001L, maxVirtualMs = 15_000L)
    }

    @Test
    fun `deliver 2 MB with 10 percent loss and reordering within bounded virtual time`() {
        runTransferTest(lossRate = 0.10, reorderRate = 0.30, seed = 2002L, maxVirtualMs = 45_000L)
    }

    @Test
    fun `deliver 2 MB with 30 percent loss and reordering within bounded virtual time`() {
        runTransferTest(lossRate = 0.30, reorderRate = 0.35, seed = 3003L, maxVirtualMs = 120_000L)
    }

    private fun runTransferTest(
        lossRate: Double,
        reorderRate: Double,
        seed: Long,
        maxVirtualMs: Long,
    ) {
        val totalBytes = 2 * 1024 * 1024
        val chunkSize = 4096
        val dataRng = Random(seed xor 0x55AA_55AA_55AA_55AAL)
        val expected = ByteArray(totalBytes).also { dataRng.nextBytes(it) }

        val link = SimulatedLink(
            seed = seed,
            lossRate = lossRate,
            minDelayMs = 8,
            maxJitterMs = 16,
            reorderRate = reorderRate,
        )

        var nowMs = 0L
        val sender = Kcp.gameProfile(0x11223344L) { bytes, len ->
            link.enqueue(nowMs, toPeerB = true, bytes = bytes.copyOf(len))
        }
        val receiver = Kcp.gameProfile(0x11223344L) { bytes, len ->
            link.enqueue(nowMs, toPeerB = false, bytes = bytes.copyOf(len))
        }

        val received = ByteArrayOutputStream(totalBytes)
        var sendOffset = 0
        val stepMs = 5L

        while (received.size() < totalBytes && nowMs < maxVirtualMs) {
            while (sendOffset < totalBytes && sender.waitSnd() < 128) {
                val len = minOf(chunkSize, totalBytes - sendOffset)
                val chunk = expected.copyOfRange(sendOffset, sendOffset + len)
                val rc = sender.send(chunk)
                assertTrue(rc >= 0, "send failed with $rc")
                sendOffset += len
            }

            link.deliverDue(nowMs, sender, receiver)
            sender.update(nowMs)
            receiver.update(nowMs)

            while (true) {
                val msg = receiver.recv() ?: break
                received.write(msg)
            }

            nowMs += stepMs
        }

        assertEquals(totalBytes, received.size(), "Did not receive all 2 MB within $maxVirtualMs virtual ms (now=$nowMs)")
        assertArrayEquals(expected, received.toByteArray())
        assertTrue(nowMs <= maxVirtualMs, "Virtual elapsed $nowMs ms exceeded bound $maxVirtualMs ms")
    }

    @Test
    fun `100 KB single message is fragmented and reassembled intact`() {
        val msgSize = 100 * 1024
        val rng = Random(4242L)
        val payload = ByteArray(msgSize).also { rng.nextBytes(it) }

        val link = SimulatedLink(
            seed = 777L,
            lossRate = 0.10,
            minDelayMs = 5,
            maxJitterMs = 15,
            reorderRate = 0.40,
        )

        var nowMs = 0L
        var wirePacketsFromSender = 0
        val sender = Kcp.gameProfile(99L) { bytes, len ->
            wirePacketsFromSender++
            link.enqueue(nowMs, toPeerB = true, bytes = bytes.copyOf(len))
        }
        val receiver = Kcp.gameProfile(99L) { bytes, len ->
            link.enqueue(nowMs, toPeerB = false, bytes = bytes.copyOf(len))
        }

        val sent = sender.send(payload)
        assertEquals(msgSize, sent)
        assertTrue(sender.waitSnd() > 80, "Expected 100 KB message to split into > 80 fragments at MTU 1200")

        var reassembled: ByteArray? = null
        while (reassembled == null && nowMs < 30_000L) {
            link.deliverDue(nowMs, sender, receiver)
            sender.update(nowMs)
            receiver.update(nowMs)
            reassembled = receiver.recv()
            nowMs += 5L
        }

        assertNotNull(reassembled, "100 KB message was not reassembled in time")
        assertArrayEquals(payload, reassembled)
        assertTrue(wirePacketsFromSender > 1)
    }

    @Test
    fun `packets with mismatched conv are rejected by input`() {
        val captured = mutableListOf<ByteArray>()
        val sender = Kcp(conv = 0xCAFE_BABEL) { _, _ -> }
        sender.setOutput { bytes -> captured.add(bytes) }
        sender.nodelay(1, 10, 2, 1)

        val receiverWrongConv = Kcp.gameProfile(0xDEAD_BEEFL) { _, _ -> }
        val receiverRightConv = Kcp.gameProfile(0xCAFE_BABEL) { _, _ -> }

        val msg = "hello kcp".encodeToByteArray()
        assertTrue(sender.send(msg) >= 0)
        sender.update(0L)

        assertTrue(captured.isNotEmpty(), "Expected sender to emit at least one packet")
        for (pkt in captured) {
            val rcWrong = receiverWrongConv.input(pkt, pkt.size)
            assertTrue(rcWrong < 0, "Expected mismatched conv to be rejected, got $rcWrong")

            val rcRight = receiverRightConv.input(pkt, pkt.size)
            assertEquals(0, rcRight, "Expected matching conv to be accepted")
        }

        assertNull(receiverWrongConv.recv())
        assertArrayEquals(msg, receiverRightConv.recv())
    }

    @Test
    fun `header layout and check scheduling match KCP spec`() {
        val emitted = mutableListOf<ByteArray>()
        val kcp = Kcp(0x01020304L) { bytes, len -> emitted.add(bytes.copyOf(len)) }
        assertEquals(1200, kcp.mtu)
        assertEquals(1176, kcp.mss)
        assertEquals(-1, kcp.setMtu(10))
        assertEquals(-1, kcp.peekSize())

        assertEquals(100L, kcp.check(100L))
        kcp.nodelay(1, 20, 2, 1)
        kcp.send(byteArrayOf(1, 2, 3, 4))
        kcp.update(100L)

        assertEquals(1, emitted.size)
        val pkt = emitted[0]
        assertEquals(Kcp.IKCP_OVERHEAD + 4, pkt.size)
        // Little-endian conv = 0x01020304
        assertEquals(0x04.toByte(), pkt[0])
        assertEquals(0x03.toByte(), pkt[1])
        assertEquals(0x02.toByte(), pkt[2])
        assertEquals(0x01.toByte(), pkt[3])
        // cmd = IKCP_CMD_PUSH (81)
        assertEquals(Kcp.IKCP_CMD_PUSH.toByte(), pkt[4])
        // len = 4 little-endian at offset 20..23
        assertEquals(4.toByte(), pkt[20])
        assertEquals(0.toByte(), pkt[21])
        assertEquals(0.toByte(), pkt[22])
        assertEquals(0.toByte(), pkt[23])

        val nextCheck = kcp.check(105L)
        assertTrue(nextCheck in 106L..125L, "Expected next check within interval, got $nextCheck")
    }
}
