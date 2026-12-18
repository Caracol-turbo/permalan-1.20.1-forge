package dev.permalan.p2p

import dev.permalan.cloud.LocalFolderBackend
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class VoiceBridgeTest {
    @AfterEach
    fun reset() {
        VoiceChat.testInstalled = null
        VoiceChat.testHostPort = null
        VoiceChat.testGuestPort = null
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `voice datagrams travel both ways over the p2p session`(@TempDir tempDir: Path) {
        val loopback = InetAddress.getLoopbackAddress()
        // Stand-in for the host's voice server: echoes every packet, reversed.
        val voiceServer = DatagramSocket(InetSocketAddress(loopback, 0))
        val echo = Thread {
            val buf = ByteArray(2048)
            while (!voiceServer.isClosed) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    voiceServer.receive(p)
                    val reply = p.data.copyOf(p.length).reversedArray()
                    voiceServer.send(DatagramPacket(reply, reply.size, p.socketAddress))
                } catch (_: Exception) {
                    break
                }
            }
        }.apply { isDaemon = true; start() }

        val guestPort = DatagramSocket(0).use { it.localPort }
        VoiceChat.testInstalled = true
        VoiceChat.testHostPort = voiceServer.localPort
        VoiceChat.testGuestPort = guestPort

        val backend = LocalFolderBackend(tempDir.resolve("cloud"))
        val cloudId = "world-voice"
        val gamePort = ServerSocket(0).use { it.localPort }
        val host = P2pHost(
            backend = backend,
            cloudId = cloudId,
            lanPort = gamePort,
            keyFile = tempDir.resolve("p2p-key"),
            stunServers = emptyList(),
            includeLoopback = true,
            candidateTransform = { cands -> cands.filter { it.endpoint.host == "127.0.0.1" } },
        )
        val offer = host.start()
        assertNotNull(offer)
        assertEquals(voiceServer.localPort, P2pSignal.decodeOfferJson(offer!!.addr)?.voice)
        val client = P2pClient(
            backend = backend,
            cloudId = cloudId,
            offer = offer,
            stunServers = emptyList(),
            peerName = "Alex",
            includeLoopback = true,
            candidateTransform = { cands -> cands.filter { it.endpoint.host == "127.0.0.1" } },
        )
        try {
            assertNotNull(client.connect(timeoutMs = 12_000L))
            DatagramSocket(InetSocketAddress(loopback, 0)).use { voiceClient ->
                voiceClient.soTimeout = 1_000
                val sent = ByteArray(600) { it.toByte() }
                var got: ByteArray? = null
                // The first packets may arrive before the bridges are up; retry a few times.
                for (attempt in 0 until 10) {
                    voiceClient.send(DatagramPacket(sent, sent.size, loopback, guestPort))
                    try {
                        val p = DatagramPacket(ByteArray(2048), 2048)
                        voiceClient.receive(p)
                        got = p.data.copyOf(p.length)
                        break
                    } catch (_: SocketTimeoutException) {
                    }
                }
                assertNotNull(got, "The voice reply should come back through the bridge")
                assertArrayEquals(sent.reversedArray(), got)
            }
        } finally {
            client.close()
            host.stop()
            voiceServer.close()
            echo.join(2_000)
        }
    }
}
