package dev.permalan.p2p.relay

import java.nio.ByteBuffer
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RelayFramesTest {
    private fun bytes(size: Int, start: Int = 0): ByteArray = ByteArray(size) { (start + it).toByte() }

    private fun frame(type: Int, vararg parts: ByteArray): ByteArray {
        var result = byteArrayOf(type.toByte())
        for (part in parts) result += part
        return result
    }

    @Test
    fun `clientAuth layout is type, key, signature length and signature`() {
        val key = bytes(RelayFrames.KEY_SIZE, 1)
        val signature = bytes(RelayFrames.SIGNATURE_SIZE, 100)
        val encoded = RelayFrames.clientAuth(key, signature)
        assertEquals(98, encoded.size)
        assertEquals(RelayFrames.CLIENT_AUTH.toByte(), encoded[0])
        assertArrayEquals(key, encoded.copyOfRange(1, 33))
        assertEquals(0x40.toByte(), encoded[33])
        assertArrayEquals(signature, encoded.copyOfRange(34, 98))
    }

    @Test
    fun `datagram layout is type, destination, ecn byte and payload`() {
        val destination = bytes(RelayFrames.KEY_SIZE, 10)
        val payload = "hola".toByteArray()
        val encoded = RelayFrames.datagram(destination, payload)
        assertEquals(RelayFrames.CLIENT_TO_RELAY_DATAGRAM, encoded[0].toInt() and 0xff)
        assertArrayEquals(destination, encoded.copyOfRange(1, 33))
        assertEquals(0.toByte(), encoded[33])
        assertArrayEquals(payload, encoded.copyOfRange(34, encoded.size))
        assertEquals(1 + RelayFrames.KEY_SIZE + 1 + payload.size, encoded.size)
    }

    @Test
    fun `datagram rejects payload larger than the maximum size`() {
        assertFailsWith<IllegalArgumentException> {
            RelayFrames.datagram(ByteArray(RelayFrames.KEY_SIZE), ByteArray(RelayFrames.MAX_DATAGRAM_SIZE + 1))
        }
    }

    @Test
    fun `parse challenge reads the 16 challenge bytes`() {
        val challenge = bytes(RelayFrames.CHALLENGE_SIZE, 7)
        val parsed = RelayFrames.parse(frame(0x00, challenge)) as RelayFrame.Challenge
        assertArrayEquals(challenge, parsed.challenge)
    }

    @Test
    fun `parse auth confirmed`() {
        assertEquals(RelayFrame.AuthConfirmed, RelayFrames.parse(frame(0x02)))
    }

    @Test
    fun `parse auth denied reads the varint length and reason`() {
        val reason = "signature invalid"
        val parsed = RelayFrames.parse(byteArrayOf(0x03, reason.length.toByte()) + reason.toByteArray()) as RelayFrame.AuthDenied
        assertEquals(reason, parsed.reason)
    }

    @Test
    fun `parse single relay datagram`() {
        val source = bytes(RelayFrames.KEY_SIZE, 20)
        val payload = "data".toByteArray()
        val parsed = RelayFrames.parse(frame(0x06, source, byteArrayOf(5), payload)) as RelayFrame.Datagrams
        assertArrayEquals(source, parsed.source)
        assertEquals(1, parsed.datagrams.size)
        assertArrayEquals(payload, parsed.datagrams[0])
    }

    @Test
    fun `parse relay datagram batch splits into segment sized datagrams`() {
        val source = bytes(RelayFrames.KEY_SIZE, 30)
        val body = bytes(7, 1)
        val parsed = RelayFrames.parse(
            frame(0x07, source, byteArrayOf(0), byteArrayOf(0, 3), body),
        ) as RelayFrame.Datagrams
        assertArrayEquals(source, parsed.source)
        assertEquals(listOf(3, 3, 1), parsed.datagrams.map { it.size })
        assertArrayEquals(body.copyOfRange(0, 3), parsed.datagrams[0])
        assertArrayEquals(body.copyOfRange(3, 6), parsed.datagrams[1])
        assertArrayEquals(body.copyOfRange(6, 7), parsed.datagrams[2])
    }

    @Test
    fun `parse peer gone, ping and pong`() {
        val endpointId = bytes(RelayFrames.KEY_SIZE, 40)
        val gone = RelayFrames.parse(frame(0x08, endpointId)) as RelayFrame.PeerGone
        assertArrayEquals(endpointId, gone.endpointId)

        val pingPayload = bytes(RelayFrames.PING_SIZE, 50)
        val ping = RelayFrames.parse(frame(0x09, pingPayload)) as RelayFrame.Ping
        assertArrayEquals(pingPayload, ping.payload)

        val pongPayload = bytes(RelayFrames.PING_SIZE, 60)
        val pong = RelayFrames.parse(frame(0x0a, pongPayload)) as RelayFrame.Pong
        assertArrayEquals(pongPayload, pong.payload)
    }

    @Test
    fun `parse restarting reads two big-endian u32 durations`() {
        val body = ByteBuffer.allocate(8).putInt(1500).putInt(9000).array()
        val parsed = RelayFrames.parse(frame(0x0c, body)) as RelayFrame.Restarting
        assertEquals(1500L, parsed.reconnectInMillis)
        assertEquals(9000L, parsed.tryForMillis)
    }

    @Test
    fun `parse status rate limited`() {
        val parsed = RelayFrames.parse(frame(0x0d, byteArrayOf(0x02))) as RelayFrame.Status
        assertEquals(RelayFrame.STATUS_RATE_LIMITED, parsed.code)
        assertTrue(parsed.rateLimited)
    }

    @Test
    fun `parse unknown frame type reports its number`() {
        assertEquals(RelayFrame.Unknown(11), RelayFrames.parse(frame(0x0b)))
    }

    @Test
    fun `parse rejects truncated and empty frames`() {
        assertFailsWith<IllegalArgumentException> { RelayFrames.parse(frame(0x06, ByteArray(10))) }
        assertFailsWith<IllegalArgumentException> { RelayFrames.parse(frame(0x00, ByteArray(5))) }
        assertFailsWith<IllegalArgumentException> { RelayFrames.parse(ByteArray(0)) }
    }
}
