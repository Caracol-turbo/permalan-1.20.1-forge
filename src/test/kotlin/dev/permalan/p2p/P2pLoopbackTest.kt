package dev.permalan.p2p

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.lease.Transport
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class P2pLoopbackTest {

    private class EchoServer : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val running = AtomicBoolean(true)
        private val workerThreads = mutableListOf<Thread>()

        val port: Int get() = serverSocket.localPort

        init {
            Thread({
                while (running.get() && !serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    val t = Thread({
                        client.use { sock ->
                            val input = sock.getInputStream()
                            val output = sock.getOutputStream()
                            val buf = ByteArray(8192)
                            while (true) {
                                val n = try {
                                    input.read(buf)
                                } catch (_: Exception) {
                                    -1
                                }
                                if (n < 0) break
                                output.write(buf, 0, n)
                                output.flush()
                            }
                        }
                    }, "Test-Echo-Worker").apply { isDaemon = true }
                    synchronized(workerThreads) { workerThreads.add(t) }
                    t.start()
                }
            }, "Test-Echo-Accept").apply { isDaemon = true }.start()
        }

        override fun close() {
            running.set(false)
            try {
                serverSocket.close()
            } catch (_: Exception) {
            }
        }
    }

    private class LossyUdpProxy(
        private val hostUdpPort: Int,
        private val dropRate: Double,
        seed: Long,
    ) : AutoCloseable {
        private val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        private val running = AtomicBoolean(true)
        private val rng = Random(seed)
        private val hostAddr = InetSocketAddress(InetAddress.getLoopbackAddress(), hostUdpPort)

        @Volatile
        private var clientAddr: SocketAddress? = null

        val port: Int get() = socket.localPort
        val forwarded = AtomicLong(0L)
        val dropped = AtomicLong(0L)

        init {
            Thread({
                val buf = ByteArray(4096)
                while (running.get() && !socket.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(pkt)
                    } catch (_: Exception) {
                        break
                    }
                    val sender = pkt.socketAddress
                    val target: SocketAddress? = if ((sender as? InetSocketAddress)?.port == hostUdpPort) {
                        clientAddr
                    } else {
                        clientAddr = sender
                        hostAddr
                    }
                    if (target == null) continue
                    if (rng.nextDouble() < dropRate) {
                        dropped.incrementAndGet()
                        continue
                    }
                    forwarded.incrementAndGet()
                    try {
                        socket.send(DatagramPacket(pkt.data, pkt.offset, pkt.length, target))
                    } catch (_: Exception) {
                    }
                }
            }, "Test-Lossy-Udp-Proxy").apply { isDaemon = true }.start()
        }

        override fun close() {
            running.set(false)
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `direct loopback transfers 3 concurrent 1MB TCP streams intact`(@TempDir tempDir: Path) {
        val backend = LocalFolderBackend(tempDir.resolve("cloud"))
        val keyFile = tempDir.resolve("p2p-key")
        val cloudId = "world-direct"

        EchoServer().use { echo ->
            val host = P2pHost(
                backend = backend,
                cloudId = cloudId,
                lanPort = echo.port,
                keyFile = keyFile,
                stunServers = emptyList(),
                includeLoopback = true,
                candidateTransform = { cands -> cands.filter { it.endpoint.host == "127.0.0.1" } },
            )
            val offer = host.start()
            assertNotNull(offer, "Host should publish a p2p offer")
            offer!!
            assertEquals("p2p", offer.type)
            assertTrue(Files.isRegularFile(keyFile) && Files.size(keyFile) == 64L)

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
                val localPort = client.connect(timeoutMs = 12_000L)
                assertNotNull(localPort, "Client should connect over loopback")
                localPort!!

                assertTrue(
                    backend.list(P2pSignal.requestPrefix(cloudId)).isEmpty(),
                    "Client should delete its signaling file after connecting",
                )

                verifyThreeStreamsEcho(localPort, bytesPerStream = 1024 * 1024)

                val clientStats = client.stats()
                assertNotNull(clientStats)
                assertTrue(clientStats!!.connected)
                assertTrue(clientStats.bytesIn > 0 && clientStats.bytesOut > 0)

                val hostStats = host.stats()
                assertEquals(1, hostStats.size)
                assertEquals("Alex", hostStats[0].peerName)
                assertTrue(hostStats[0].connected)
                assertTrue(hostStats[0].bytesIn > 0 && hostStats[0].bytesOut > 0)
            } finally {
                client.close()
                host.stop()
            }
        }
    }

    /**
     * Live (opt-in, PERMALAN_LIVE_RELAY=1): the join request travels through a public n0 relay,
     * which the host lists in its offer, and the session then carries data as usual.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `join request arrives through the relay named in the offer`(@TempDir tempDir: Path) {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("PERMALAN_LIVE_RELAY") == "1")
        val previousRelays = System.getProperty("permalan.relays")
        val previousNtfy = System.getProperty("permalan.ntfy.base")
        System.setProperty("permalan.relays", LIVE_RELAY_URL)
        System.setProperty("permalan.ntfy.base", "")
        val backend = LocalFolderBackend(tempDir.resolve("cloud"))
        val cloudId = "world-relay"
        try {
            EchoServer().use { echo ->
                val host = P2pHost(
                    backend = backend,
                    cloudId = cloudId,
                    lanPort = echo.port,
                    keyFile = tempDir.resolve("p2p-key"),
                    stunServers = emptyList(),
                    includeLoopback = true,
                    candidateTransform = { cands -> cands.filter { it.endpoint.host == "127.0.0.1" } },
                )
                val offer = host.start()!!
                val decoded = P2pSignal.decodeOffer(offer)!!
                assertEquals(LIVE_RELAY_URL, decoded.relay)
                assertNotNull(decoded.rid)
                // Give the host's relay connection a moment to authenticate.
                Thread.sleep(1_500)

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
                    val localPort = client.connect(timeoutMs = 12_000L)
                    assertNotNull(localPort, "Client should connect")
                    assertEquals("relay", P2pDiagnostics.lastRequestVia, "The request should arrive via the relay first")
                    verifyThreeStreamsEcho(localPort!!, bytesPerStream = 64 * 1024)
                } finally {
                    client.close()
                    host.stop()
                }
            }
        } finally {
            if (previousRelays == null) System.clearProperty("permalan.relays") else System.setProperty("permalan.relays", previousRelays)
            if (previousNtfy == null) System.clearProperty("permalan.ntfy.base") else System.setProperty("permalan.ntfy.base", previousNtfy)
        }
    }

    /** Runs [body] with the public n0 EU relay enabled and ntfy off, restoring both properties after. */
    private fun withLiveRelay(body: () -> Unit) {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("PERMALAN_LIVE_RELAY") == "1")
        val previousRelays = System.getProperty("permalan.relays")
        val previousNtfy = System.getProperty("permalan.ntfy.base")
        System.setProperty("permalan.relays", LIVE_RELAY_URL)
        System.setProperty("permalan.ntfy.base", "")
        try {
            body()
        } finally {
            if (previousRelays == null) System.clearProperty("permalan.relays") else System.setProperty("permalan.relays", previousRelays)
            if (previousNtfy == null) System.clearProperty("permalan.ntfy.base") else System.setProperty("permalan.ntfy.base", previousNtfy)
        }
    }

    /** Live: with no direct candidate at all (an impossible NAT), the whole session runs through the relay. */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `session runs entirely through the relay when no direct path exists`(@TempDir tempDir: Path) = withLiveRelay {
        val backend = LocalFolderBackend(tempDir.resolve("cloud"))
        val cloudId = "world-relay-only"
        EchoServer().use { echo ->
            val host = P2pHost(
                backend = backend,
                cloudId = cloudId,
                lanPort = echo.port,
                keyFile = tempDir.resolve("p2p-key"),
                stunServers = emptyList(),
                candidateTransform = { emptyList() },
            )
            val offer = host.start()!!
            Thread.sleep(1_500)
            val client = P2pClient(
                backend = backend,
                cloudId = cloudId,
                offer = offer,
                stunServers = emptyList(),
                peerName = "Alex",
                candidateTransform = { emptyList() },
            )
            try {
                val localPort = client.connect(timeoutMs = 15_000L)
                assertNotNull(localPort, "Client should connect through the relay")
                verifyThreeStreamsEcho(localPort!!, bytesPerStream = 256 * 1024)
                assertEquals("relay", client.stats()!!.pathKind)
                assertEquals("relay", host.stats().single().pathKind)
            } finally {
                client.close()
                host.stop()
            }
        }
    }

    /** Live: when a direct path works, the session ends up on it even if the relay answered first. */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `session settles on the direct path when one works`(@TempDir tempDir: Path) = withLiveRelay {
        val backend = LocalFolderBackend(tempDir.resolve("cloud"))
        val cloudId = "world-relay-direct"
        EchoServer().use { echo ->
            val host = P2pHost(
                backend = backend,
                cloudId = cloudId,
                lanPort = echo.port,
                keyFile = tempDir.resolve("p2p-key"),
                stunServers = emptyList(),
                includeLoopback = true,
                candidateTransform = { cands -> cands.filter { it.endpoint.host == "127.0.0.1" } },
            )
            val offer = host.start()!!
            Thread.sleep(1_500)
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
                val localPort = client.connect(timeoutMs = 15_000L)
                assertNotNull(localPort)
                val deadline = System.currentTimeMillis() + 10_000
                while (client.stats()?.pathKind == "relay" && System.currentTimeMillis() < deadline) Thread.sleep(100)
                assertEquals("local4", client.stats()!!.pathKind)
                verifyThreeStreamsEcho(localPort!!, bytesPerStream = 256 * 1024)
            } finally {
                client.close()
                host.stop()
            }
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `lossy udp proxy dropping 10 percent delivers 3 concurrent 1MB TCP streams intact`(@TempDir tempDir: Path) {
        val backend = LocalFolderBackend(tempDir.resolve("cloud"))
        val keyFile = tempDir.resolve("p2p-key")
        val cloudId = "world-lossy"

        EchoServer().use { echo ->
            val host = P2pHost(
                backend = backend,
                cloudId = cloudId,
                lanPort = echo.port,
                keyFile = keyFile,
                stunServers = emptyList(),
                includeLoopback = true,
                candidateTransform = { cands -> cands.filter { it.endpoint.host == "127.0.0.1" } },
            )
            val rawOffer = host.start()
            assertNotNull(rawOffer)
            rawOffer!!

            val decodedOffer = P2pSignal.decodeOffer(rawOffer)!!
            val hostUdpPort = decodedOffer.cands.first().port

            LossyUdpProxy(hostUdpPort = hostUdpPort, dropRate = 0.10, seed = 4242L).use { proxy ->
                val proxiedOffer = Transport(
                    type = P2pSignal.TRANSPORT_TYPE,
                    addr = rawOffer.addr.replace(":$hostUdpPort", ":${proxy.port}"),
                )
                val offerForClient = P2pSignal.encodeOffer(
                    P2pSignal.decodeBase64(decodedOffer.pub)!!,
                    listOf(Candidate("local4", Endpoint("127.0.0.1", proxy.port))),
                )
                assertEquals(P2pSignal.TRANSPORT_TYPE, proxiedOffer.type)

                val client = P2pClient(
                    backend = backend,
                    cloudId = cloudId,
                    offer = offerForClient,
                    stunServers = emptyList(),
                    peerName = "Alex",
                    includeLoopback = false,
                    candidateTransform = { listOf(Candidate("local4", Endpoint("127.0.0.1", proxy.port))) },
                )

                try {
                    val localPort = client.connect(timeoutMs = 15_000L)
                    assertNotNull(localPort, "Client should connect through 10% lossy UDP proxy")
                    localPort!!

                    verifyThreeStreamsEcho(localPort, bytesPerStream = 1024 * 1024)

                    assertTrue(proxy.forwarded.get() > 0, "Proxy should have forwarded packets")
                    assertTrue(proxy.dropped.get() > 0, "Proxy should have dropped ~10% of packets")
                } finally {
                    client.close()
                    host.stop()
                }
            }
        }
    }

    private fun verifyThreeStreamsEcho(localPort: Int, bytesPerStream: Int) {
        val pool = Executors.newFixedThreadPool(3)
        try {
            val tasks = (0 until 3).map { idx ->
                Callable {
                    val expected = ByteArray(bytesPerStream).also { Random(1000L + idx).nextBytes(it) }
                    Socket("127.0.0.1", localPort).use { socket ->
                        socket.soTimeout = 30_000
                        val writer = Thread({
                            val out = socket.getOutputStream()
                            var offset = 0
                            while (offset < expected.size) {
                                val len = minOf(8192, expected.size - offset)
                                out.write(expected, offset, len)
                                offset += len
                            }
                            out.flush()
                            socket.shutdownOutput()
                        }, "Test-Stream-Writer-$idx").apply { isDaemon = true }
                        writer.start()

                        val actual = readExactOrEof(socket.getInputStream(), expected.size)
                        writer.join(15_000L)
                        assertEquals(expected.size, actual.size, "Stream $idx echo length mismatch")
                        assertArrayEquals(expected, actual, "Stream $idx echo payload mismatch")
                    }
                }
            }
            val futures = tasks.map { pool.submit(it) }
            for (f in futures) {
                f.get(45, TimeUnit.SECONDS)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun readExactOrEof(input: InputStream, expectedBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(expectedBytes)
        val buf = ByteArray(8192)
        while (out.size() < expectedBytes) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        /** Relay for the live tests: PERMALAN_LIVE_RELAY_URL, or n0's public EU relay. */
        val LIVE_RELAY_URL: String = System.getenv("PERMALAN_LIVE_RELAY_URL") ?: "https://euc1-1.relay.n0.iroh.link"
    }

}
