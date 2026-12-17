package dev.permalan.p2p

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FramesTest {

    private fun bytes(size: Int, seed: Int = 1): ByteArray =
        ByteArray(size) { i -> ((i * 31 + seed) and 0xFF).toByte() }

    @Test
    fun `round trip all frame types`() {
        val frames = listOf(
            Frame.Hello(sessionId = 0x12345678, ephClient = bytes(32, 3)),
            Frame.Welcome(sessionId = -42, ephHost = bytes(32, 7), sealedAck = bytes(18, 11)),
            Frame.Data(sessionId = 99, counter = 0L, payload = bytes(16, 13)),
            Frame.Data(sessionId = 99, counter = 1_000_000_000_001L, payload = bytes(256, 17)),
            Frame.Probe(sessionId = 777, counter = 42L, mac = bytes(16, 19)),
            Frame.ProbeAck(sessionId = 777, counter = 42L, mac = bytes(16, 23)),
            Frame.Keepalive(sessionId = 555),
            Frame.Close(sessionId = 555)
        )

        for (frame in frames) {
            val encoded = Frames.encode(frame)
            val decoded = Frames.decode(encoded)
            assertEquals(frame, decoded, "Round-trip failed for $frame")
        }
    }

    @Test
    fun `decode with explicit offset and length`() {
        val frame = Frame.Welcome(sessionId = 101, ephHost = bytes(32, 5), sealedAck = bytes(24, 9))
        val encoded = Frames.encode(frame)
        val padded = ByteArray(10 + encoded.size + 10) { 0x7E }
        System.arraycopy(encoded, 0, padded, 10, encoded.size)

        assertEquals(frame, Frames.decode(padded, offset = 10, length = encoded.size))
        assertNull(Frames.decode(padded, offset = 10, length = encoded.size - 1))
        assertNull(Frames.decode(padded, offset = 10, length = encoded.size + 1))
        assertNull(Frames.decode(padded, offset = -1, length = encoded.size))
        assertNull(Frames.decode(padded, offset = padded.size, length = 5))
    }

    @Test
    fun `truncated frames return null`() {
        val frames = listOf(
            Frame.Hello(1, bytes(32, 1)),
            Frame.Welcome(2, bytes(32, 2), bytes(20, 3)),
            Frame.Data(3, 10L, bytes(32, 4)),
            Frame.Probe(4, 1L, bytes(16, 5)),
            Frame.ProbeAck(5, 2L, bytes(16, 6)),
            Frame.Keepalive(6),
            Frame.Close(7)
        )

        for (frame in frames) {
            val encoded = Frames.encode(frame)
            // DATA carries "rest of packet" ciphertext with no length prefix: a cut inside the ciphertext is
            // caught by the AEAD tag check in SecureChannel, so here only cuts below header + tag must fail.
            val limit = if (frame is Frame.Data) 13 + 16 else encoded.size
            for (truncLen in 0 until limit) {
                val truncated = encoded.copyOf(truncLen)
                assertNull(
                    Frames.decode(truncated),
                    "Expected null for ${frame.type} truncated to $truncLen/${encoded.size} bytes"
                )
            }
        }
    }

    @Test
    fun `trailing garbage and malformed headers return null`() {
        val fixedFrames = listOf(
            Frame.Hello(1, bytes(32, 1)),
            Frame.Probe(4, 1L, bytes(16, 5)),
            Frame.ProbeAck(5, 2L, bytes(16, 6)),
            Frame.Keepalive(6),
            Frame.Close(7)
        )
        for (frame in fixedFrames) {
            val withExtra = Frames.encode(frame) + byteArrayOf(0x00)
            assertNull(Frames.decode(withExtra), "Expected null for ${frame.type} with trailing byte")
        }

        // WELCOME with trailing byte after sealedAck
        val welcomeWithExtra = Frames.encode(Frame.Welcome(1, bytes(32, 2), bytes(18, 3))) + byteArrayOf(0x01)
        assertNull(Frames.decode(welcomeWithExtra))

        // WELCOME with sealedAckLen smaller than 16-byte AEAD tag
        val badWelcome = Frames.encode(Frame.Welcome(1, bytes(32, 2), bytes(18, 3))).copyOf()
        badWelcome[1 + 4 + 32] = 0
        badWelcome[1 + 4 + 32 + 1] = 15
        assertNull(Frames.decode(badWelcome.copyOf(1 + 4 + 32 + 2 + 15)))

        // DATA with negative counter
        val dataBytes = Frames.encode(Frame.Data(1, 0L, bytes(16, 1)))
        dataBytes[5] = 0x80.toByte()
        assertNull(Frames.decode(dataBytes))

        // Empty and unknown frame types
        assertNull(Frames.decode(ByteArray(0)))
        assertNull(Frames.decode(byteArrayOf(0x7F, 0, 0, 0, 1)))
        assertNull(Frames.decode(byteArrayOf(0x00, 0, 0, 0, 1, 2, 3, 4)))
    }
}
