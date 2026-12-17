package dev.permalan.p2p

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.SecureRandom

class CryptoTest {

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    @Test
    fun `x25519 raw public key round trip and shared secret symmetry`() {
        val alice = Crypto.generateX25519KeyPair()
        val bob = Crypto.generateX25519KeyPair()

        val alicePubRaw = Crypto.encodePublicKey(alice.public)
        val bobPubRaw = Crypto.encodePublicKey(bob.public)
        assertEquals(32, alicePubRaw.size)
        assertEquals(32, bobPubRaw.size)

        val alicePubDecoded = Crypto.decodePublicKey(alicePubRaw)
        val bobPubDecoded = Crypto.decodePublicKey(bobPubRaw)
        assertArrayEquals(alicePubRaw, Crypto.encodePublicKey(alicePubDecoded))
        assertArrayEquals(bobPubRaw, Crypto.encodePublicKey(bobPubDecoded))

        val shared1 = Crypto.x25519(alice.private, bobPubDecoded)
        val shared2 = Crypto.x25519(bob.private, alicePubDecoded)
        assertEquals(32, shared1.size)
        assertArrayEquals(shared1, shared2)
    }

    @Test
    fun `hkdf sha256 matches rfc 5869 test vector 1`() {
        val ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b")
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val expectedOkm = hex(
            "3cb25f25faacd57a90434f64d0362f2a" +
                "2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865"
        )

        val okm = Crypto.hkdfSha256(salt, ikm, info, 42)
        assertArrayEquals(expectedOkm, okm)
    }

    @Test
    fun `full in memory handshake and bidirectional encrypted channel`() {
        val hostStatic = Crypto.generateX25519KeyPair()
        val token = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val sessionId = 0x42421337

        val clientHello = Handshake.clientHello(sessionId)
        val clientEphPubRaw = Crypto.encodePublicKey(clientHello.ephemeralKeyPair.public)

        val hostResp = Handshake.hostRespond(
            helloPacket = clientHello.packet,
            hostStaticPrivate = hostStatic.private,
            token = token,
            expectedClientPub = clientEphPubRaw
        )
        assertNotNull(hostResp)
        hostResp!!

        val clientKeys = Handshake.clientFinish(
            welcomePacket = hostResp.packet,
            expectedSessionId = sessionId,
            clientEphemeralPrivate = clientHello.ephemeralKeyPair.private,
            hostStaticPublic = hostStatic.public,
            token = token
        )
        assertNotNull(clientKeys)
        clientKeys!!

        assertArrayEquals(clientKeys.send, hostResp.keys.recv)
        assertArrayEquals(clientKeys.recv, hostResp.keys.send)

        val clientChan = SecureChannel(clientKeys, sessionId)
        val hostChan = SecureChannel(hostResp.keys, sessionId)

        val c2hPlain = "hello host over p2p".toByteArray()
        val c2hFrame = clientChan.seal(c2hPlain)
        assertArrayEquals(c2hPlain, hostChan.open(c2hFrame))

        val h2cPlain = "welcome client!".toByteArray()
        val h2cFrame = hostChan.seal(h2cPlain)
        assertArrayEquals(h2cPlain, clientChan.open(h2cFrame))

        // Empty plaintext also works cleanly.
        val emptyFrame = clientChan.seal(ByteArray(0))
        assertArrayEquals(ByteArray(0), hostChan.open(emptyFrame))
    }

    @Test
    fun `tamper detection rejects modified frames`() {
        val hostStatic = Crypto.generateX25519KeyPair()
        val token = ByteArray(16) { 0x2A }
        val sessionId = 7

        val hello = Handshake.clientHello(sessionId)
        val hostResp = Handshake.hostRespond(hello.frame, hostStatic.private, token)!!
        val clientKeys = Handshake.clientFinish(
            hostResp.frame,
            sessionId,
            hello.ephemeralKeyPair.private,
            Crypto.encodePublicKey(hostStatic.public),
            token
        )!!

        val clientChan = SecureChannel(clientKeys, sessionId)
        val hostChan = SecureChannel(hostResp.keys, sessionId)

        val frame = clientChan.seal("sensitive game packet".toByteArray())
        for (idx in frame.indices) {
            val tampered = frame.copyOf()
            tampered[idx] = (tampered[idx].toInt() xor 0x01).toByte()
            assertNull(hostChan.open(tampered), "Tampering at byte $idx must be rejected")
        }

        // Untampered original must still succeed (failed attempts did not poison replay window).
        assertArrayEquals("sensitive game packet".toByteArray(), hostChan.open(frame))

        // Tampering WELCOME sealedAck or sessionId fails clientFinish.
        val badWelcomeAck = hostResp.frame.sealedAck.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        assertNull(
            Handshake.clientFinish(
                hostResp.frame.copy(sealedAck = badWelcomeAck),
                sessionId,
                hello.ephemeralKeyPair.private,
                hostStatic.public,
                token
            )
        )
        assertNull(
            Handshake.clientFinish(
                hostResp.frame,
                sessionId + 1,
                hello.ephemeralKeyPair.private,
                hostStatic.public,
                token
            )
        )
    }

    @Test
    fun `replay rejection and 1024 counter sliding window`() {
        val keyA = ByteArray(32) { 0x11 }
        val keyB = ByteArray(32) { 0x22 }
        val sender = SecureChannel(SessionKeys(keyA, keyB), sessionId = 123)
        val receiver = SecureChannel(SessionKeys(keyB, keyA), sessionId = 123)

        val packets = (0 until 1030).map { i -> sender.seal("pkt-$i".toByteArray()) }

        // Deliver packet 0, then replay it -> rejected.
        assertArrayEquals("pkt-0".toByteArray(), receiver.open(packets[0]))
        assertNull(receiver.open(packets[0]))

        // Jump ahead to 1024 (window now spans 1..1024).
        assertArrayEquals("pkt-1024".toByteArray(), receiver.open(packets[1024]))
        assertNull(receiver.open(packets[1024]))

        // Packet 1 is still inside the 1024-counter window (1024 - 1 = 1023 < 1024).
        assertArrayEquals("pkt-1".toByteArray(), receiver.open(packets[1]))
        assertNull(receiver.open(packets[1]))

        // Deliver 1025 (window now spans 2..1025); packet 1 was already seen, packet 2 is at edge,
        // and jumping to 1029 pushes packets 0..5 outside the 1024 window.
        assertArrayEquals("pkt-1029".toByteArray(), receiver.open(packets[1029]))
        assertNull(receiver.open(packets[5]), "Counter 5 is 1024 behind 1029 and must be rejected")
        assertArrayEquals("pkt-6".toByteArray(), receiver.open(packets[6]))
        assertNull(receiver.open(packets[6]))
    }

    @Test
    fun `wrong token rejected`() {
        val hostStatic = Crypto.generateX25519KeyPair()
        val clientToken = ByteArray(16) { 0x01 }
        val wrongHostToken = ByteArray(16) { 0x02 }
        val sessionId = 55

        val hello = Handshake.clientHello(sessionId)
        val hostResp = Handshake.hostRespond(hello.frame, hostStatic.private, wrongHostToken)!!
        val clientKeys = Handshake.clientFinish(
            hostResp.frame,
            sessionId,
            hello.ephemeralKeyPair.private,
            hostStatic.public,
            clientToken
        )
        assertNull(clientKeys)
    }

    @Test
    fun `wrong static key or mismatched signaling key rejected`() {
        val hostStatic = Crypto.generateX25519KeyPair()
        val wrongHostStatic = Crypto.generateX25519KeyPair()
        val otherClientKey = Crypto.generateX25519KeyPair()
        val token = ByteArray(16) { 0x77 }
        val sessionId = 88

        val hello = Handshake.clientHello(sessionId)

        // Host rejects HELLO if ephClient doesn't match the signaling file's key.
        assertNull(
            Handshake.hostRespond(
                hello.frame,
                hostStatic.private,
                token,
                expectedClientPub = Crypto.encodePublicKey(otherClientKey.public)
            )
        )

        // Client rejects WELCOME if host used a different static key than expected.
        val hostResp = Handshake.hostRespond(hello.frame, wrongHostStatic.private, token)!!
        assertNull(
            Handshake.clientFinish(
                hostResp.frame,
                sessionId,
                hello.ephemeralKeyPair.private,
                hostStatic.public,
                token
            )
        )
    }

    @Test
    fun `nonce never reused and send counter strictly increases`() {
        val keyA = ByteArray(32) { 0x33 }
        val keyB = ByteArray(32) { 0x44 }
        val channel = SecureChannel(SessionKeys(keyA, keyB), sessionId = 9)

        val samePlain = "identical payload".toByteArray()
        val seenCounters = mutableSetOf<Long>()
        val seenFrames = mutableListOf<ByteArray>()

        repeat(20) { expectedCounter ->
            val raw = channel.seal(samePlain)
            val decoded = Frames.decode(raw) as Frame.Data
            assertEquals(expectedCounter.toLong(), decoded.counter)
            assertTrue(seenCounters.add(decoded.counter))
            for (prev in seenFrames) {
                assertFalse(prev.contentEquals(raw))
            }
            seenFrames.add(raw)
        }
    }

    @Test
    fun `probe mac verifies valid token and rejects wrong token or frame type`() {
        val token = ByteArray(16) { 0x5A }
        val wrongToken = ByteArray(16) { 0x5B }
        val mac = Crypto.probeMac(token, FrameType.PROBE, sessionId = 12, counter = 99L)

        assertTrue(Crypto.verifyProbeMac(token, FrameType.PROBE, sessionId = 12, counter = 99L, mac))
        assertFalse(Crypto.verifyProbeMac(wrongToken, FrameType.PROBE, sessionId = 12, counter = 99L, mac))
        assertFalse(Crypto.verifyProbeMac(token, FrameType.PROBE_ACK, sessionId = 12, counter = 99L, mac))
        assertFalse(Crypto.verifyProbeMac(token, FrameType.PROBE, sessionId = 13, counter = 99L, mac))
        assertFalse(Crypto.verifyProbeMac(token, FrameType.PROBE, sessionId = 12, counter = 100L, mac))
    }
}
