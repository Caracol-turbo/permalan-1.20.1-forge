package dev.permalan.p2p.relay

import dev.permalan.util.Blake3
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RelayLiveTest {
    companion object {
        private const val LIVE_RELAY_URL = "https://euc1-1.relay.n0.iroh.link"
        private val MESSAGE = "hola".toByteArray()
    }

    @Test
    fun `loadOrCreate persists the identity and signs challenges verifiably`(@TempDir dir: Path) {
        val file = dir.resolve("relay-identity.txt")
        val first = RelayIdentity.loadOrCreate(file)
        assertTrue(Files.isRegularFile(file), "loadOrCreate should create the identity file")
        assertEquals(RelayFrames.KEY_SIZE, first.endpointId.size)

        val second = RelayIdentity.loadOrCreate(file)
        assertArrayEquals(first.endpointId, second.endpointId)

        val challenge = ByteArray(RelayFrames.CHALLENGE_SIZE) { (it * 7 + 3).toByte() }
        val signature = second.signChallenge(challenge)
        assertEquals(RelayFrames.SIGNATURE_SIZE, signature.size)

        val lines = Files.readAllLines(file)
        val publicKey = KeyFactory.getInstance("Ed25519")
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(lines[1].trim())))
        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(publicKey)
        verifier.update(Blake3.deriveKey(RelayFrames.CHALLENGE_CONTEXT, challenge))
        assertTrue(verifier.verify(signature), "signature should verify with the stored public key")
    }

    @Test
    fun `live relay forwards a datagram between two clients`() {
        assumeTrue(System.getenv("PERMALAN_LIVE_RELAY") == "1", "set PERMALAN_LIVE_RELAY=1 to run the live relay test")
        val identityA = RelayIdentity.generate()
        val identityB = RelayIdentity.generate()
        val inbox = LinkedBlockingQueue<Pair<ByteArray, ByteArray>>()
        val clientA = RelayClient(LIVE_RELAY_URL, identityA, { _, _ -> })
        val clientB = RelayClient(LIVE_RELAY_URL, identityB, { source, data -> inbox.offer(source to data) })
        try {
            clientA.start()
            clientB.start()
            awaitConnected(clientA, clientB)

            assertTrue(clientA.send(identityB.endpointId, MESSAGE), "send was dropped")
            val received = inbox.poll(10, TimeUnit.SECONDS)
            assertNotNull(received, "no datagram received from the relay within 10 s")
            val (source, data) = received ?: return
            assertArrayEquals(identityA.endpointId, source)
            assertArrayEquals(MESSAGE, data)
        } finally {
            clientA.close()
            clientB.close()
        }
    }

    private fun awaitConnected(vararg clients: RelayClient) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (clients.any { it.state != RelayClient.State.CONNECTED } && System.nanoTime() < deadline) {
            Thread.sleep(50)
        }
        for (client in clients) {
            assertEquals(RelayClient.State.CONNECTED, client.state, "client did not connect to $LIVE_RELAY_URL")
        }
    }
}
