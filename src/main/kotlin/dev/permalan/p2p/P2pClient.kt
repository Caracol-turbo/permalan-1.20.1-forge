package dev.permalan.p2p

import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Transport
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class P2pClient(
    private val backend: StorageBackend,
    private val cloudId: String,
    private val offer: Transport,
    private val stunServers: List<Endpoint> = Candidates.DEFAULT_STUN_SERVERS,
    private val peerName: String? = null,
    private val includeLoopback: Boolean = false,
    private val candidateTransform: ((List<Candidate>) -> List<Candidate>)? = null,
) {
    private val closed = AtomicBoolean(false)
    private val nextConv = AtomicLong(1L)

    @Volatile
    private var engine: P2pEngine? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var signalPath: String? = null

    @Volatile
    private var connectFuture: CompletableFuture<Boolean>? = null

    @Volatile
    private var reportHostPubB64: String? = null

    @Volatile
    private var reportClientId: String? = null

    fun connect(timeoutMs: Long = 15_000L): Int? {
        if (closed.get()) return null
        val hostOffer = P2pSignal.decodeOffer(offer) ?: run {
            PermaLan.LOG.info("P2P: failed to decode host offer")
            return null
        }
        val hostPubBytes = P2pSignal.decodeBase64(hostOffer.pub) ?: run {
            PermaLan.LOG.info("P2P: failed to decode host offer public key")
            return null
        }
        val hostStaticPub = try {
            Crypto.decodePublicKey(hostPubBytes)
        } catch (e: Exception) {
            PermaLan.LOG.info("P2P: failed to parse host public key: {}", e.message)
            return null
        }

        val peerCandidates = hostOffer.cands.map { it.toCandidate() }
        PermaLan.LOG.info(
            "P2P host offer: {} candidate(s) ({})",
            peerCandidates.size,
            Candidates.formatKindCounts(peerCandidates),
        )
        if (peerCandidates.isEmpty()) {
            PermaLan.LOG.info("P2P: host offer contains no candidates")
            return null
        }

        val rng = SecureRandom()
        val clientId = UUID.randomUUID().toString()
        reportHostPubB64 = hostOffer.pub
        reportClientId = clientId
        val token = ByteArray(Crypto.TOKEN_SIZE).also { rng.nextBytes(it) }
        var sessionId = rng.nextInt()
        if (sessionId == 0) sessionId = 1

        val hello = Handshake.clientHello(sessionId)
        val ephPubRaw = Crypto.encodePublicKey(hello.ephemeralKeyPair.public)

        val eng = try {
            P2pEngine()
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to open P2P client UDP socket: {}", e.message)
            return null
        }
        engine = eng

        val localCandidates = try {
            var gathered = Candidates.gather(eng.channel, eng.localPort, null, stunServers)
            if (!eng.supportsIpv6) {
                gathered = gathered.filterNot { it.kind == "local6" || it.endpoint.host.contains(':') }
            }
            if (includeLoopback) {
                gathered = (gathered + Candidate("local4", Endpoint("127.0.0.1", eng.localPort)))
                    .distinctBy { it.endpoint }
            }
            if (candidateTransform != null) {
                gathered = candidateTransform.invoke(gathered)
            }
            P2pSignal.orderIpv6First(gathered)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to gather P2P client candidates: {}", e.message)
            close()
            return null
        }

        val localKindCounts = Candidates.formatKindCounts(localCandidates)
        P2pDiagnostics.localCandidates = localKindCounts
        PermaLan.LOG.info(
            "P2P candidates: {} total ({})",
            localCandidates.size,
            localKindCounts,
        )

        if (closed.get()) {
            close()
            return null
        }

        val ready = CompletableFuture<Boolean>()
        connectFuture = ready

        eng.start()
        eng.addClientSession(
            sessionId = sessionId,
            peerName = peerName ?: clientId,
            token = token,
            hostStaticPublic = hostStaticPub,
            clientHello = hello,
            peerCandidates = peerCandidates,
            onConnected = { ok -> ready.complete(ok) },
            localCandidates = localCandidates,
        )

        val path = P2pSignal.requestPath(cloudId, clientId)
        signalPath = path
        val req = ClientRequest(
            v = P2pSignal.VERSION,
            id = clientId,
            eph = P2pSignal.encodeBase64(ephPubRaw),
            token = P2pSignal.encodeBase64(token),
            sid = sessionId,
            cands = localCandidates.map { SignalCandidate.from(it) },
            t = backend.serverTimeMillis(),
            name = peerName,
        )

        val hostPubB64 = hostOffer.pub
        // Both channels (ntfy and the cloud p2p/<clientId>.json file) carry the request encrypted
        // with the same AES-GCM key, so the cloud copy never exposes candidate IP:ports in plaintext.
        val cloudRequestBytes = try {
            P2pSignal.encodeCloudRequest(NtfySignal.key(cloudId, hostPubB64), req)
        } catch (e: Exception) {
            PermaLan.LOG.warn("P2P: failed to encrypt signaling request: {}", e.message)
            close()
            return null
        }

        if (NtfySignal.enabled()) {
            val requestBytes = P2pSignal.encodeRequest(req)
            Thread({
                val status = try {
                    val text = NtfySignal.seal(NtfySignal.key(cloudId, hostPubB64), requestBytes)
                    when {
                        text.length >= NTFY_MAX_MESSAGE_CHARS -> "too large"
                        NtfySignal.publish(NtfySignal.topic(cloudId, hostPubB64), text) -> "ok"
                        else -> "failed"
                    }
                } catch (_: Exception) {
                    "failed"
                }
                PermaLan.LOG.info("P2P: join request also sent via ntfy ({})", status)
            }, "PermaLAN-P2P-Ntfy-Send").apply { isDaemon = true }.start()
        }

        val waitMs = if (backend.id == "gscript") {
            timeoutMs.coerceAtLeast(GSCRIPT_CONNECT_TIMEOUT_MS)
        } else {
            timeoutMs
        }
        var connected = false
        var timedOut = false
        try {
            if (NtfySignal.enabled()) {
                // The request already went out through ntfy (fast). The cloud copy is only a fallback,
                // and on Google Apps Script its locked write takes seconds: do it without waiting.
                Thread({
                    try {
                        if (backend.writeIfMatch(path, cloudRequestBytes, null) is CasResult.Conflict) {
                            PermaLan.LOG.warn("P2P signaling request path conflict for {}", path)
                        }
                    } catch (e: Exception) {
                        PermaLan.LOG.info("P2P: signaling write failed (ntfy still used): {}", e.message)
                    }
                }, "PermaLAN-P2P-Cloud-Signal").apply { isDaemon = true }.start()
            } else {
                val writeRes = try {
                    backend.writeIfMatch(path, cloudRequestBytes, null)
                } catch (e: Exception) {
                    PermaLan.LOG.info("P2P: signaling write failed: {}", e.message)
                    return null
                }
                if (writeRes is CasResult.Conflict) {
                    PermaLan.LOG.warn("P2P signaling request path conflict for {}", path)
                    close()
                    return null
                }
            }

            PermaLan.LOG.info("P2P: signaling request written, waiting for host (up to {} s)", waitMs / 1000)
            connected = try {
                ready.get(waitMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                timedOut = true
                PermaLan.LOG.info(
                    "P2P: no answer from host within {} s ({} candidate(s) sent)",
                    waitMs / 1000,
                    localCandidates.size,
                )
                P2pDiagnostics.lastResult = "no_answer"
                val punch = eng.punchStats(sessionId) ?: P2pPunchStats(0, 0, emptyMap())
                P2pDiagnostics.lastPunch = punch.describe()
                P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
                reportFailure()
                false
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                PermaLan.LOG.info("P2P: wait for host answer interrupted")
                false
            } catch (e: Exception) {
                PermaLan.LOG.info("P2P: wait for host answer failed: {}", e.message)
                false
            }
        } finally {
            deleteSignalQuietly(path)
        }

        if (!connected && !timedOut) {
            PermaLan.LOG.info("P2P: handshake failed: host answered but the connection was not established")
            val punch = eng.punchStats(sessionId) ?: P2pPunchStats(0, 0, emptyMap())
            val punchText = punch.describe()
            PermaLan.LOG.info("P2P punch result: {}", punchText)
            P2pDiagnostics.lastPunch = punchText
            P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
            P2pDiagnostics.lastResult = "failed"
        }

        if (!connected || closed.get()) {
            close()
            return null
        }

        val ss = try {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to bind P2P local TCP proxy: {}", e.message)
            close()
            return null
        }
        serverSocket = ss

        val thread = Thread({
            runAcceptLoop(ss, eng, sessionId)
        }, "PermaLAN-P2P-Accept").apply { isDaemon = true }
        acceptThread = thread
        thread.start()

        val st = stats()
        PermaLan.LOG.info(
            "P2P client connected via {} ({} ms), local TCP 127.0.0.1:{}",
            st?.pathKind ?: "direct",
            st?.rttMs ?: -1,
            ss.localPort,
        )
        P2pDiagnostics.lastResult = "connected"
        val connectedPunch = eng.punchStats(sessionId) ?: P2pPunchStats(0, 0, emptyMap())
        P2pDiagnostics.lastPunch = connectedPunch.describe()
        P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
        return ss.localPort
    }

    fun stats(): P2pSessionStats? = engine?.stats()?.firstOrNull()

    /**
     * Tells the host over ntfy (same topic/key as the join request) that this guest could not
     * establish P2P, so the host can suggest e4mc. Publishes on a daemon thread; never throws.
     */
    fun reportFailure(name: String? = null, t: Long = backend.serverTimeMillis()) {
        val id = reportClientId ?: return
        val hostPubB64 = reportHostPubB64 ?: return
        if (!NtfySignal.enabled()) return
        val guestName = name ?: peerName ?: id
        val reportBytes = try {
            P2pSignal.encodeFailReport(P2pFailReport(id = id, name = guestName, t = t))
        } catch (_: Exception) {
            return
        }
        val thread = Thread({
            val status = try {
                val text = NtfySignal.seal(NtfySignal.key(cloudId, hostPubB64), reportBytes)
                when {
                    text.length >= NTFY_MAX_MESSAGE_CHARS -> "too large"
                    NtfySignal.publish(NtfySignal.topic(cloudId, hostPubB64), text) -> "ok"
                    else -> "failed"
                }
            } catch (_: Exception) {
                "failed"
            }
            PermaLan.LOG.info("P2P: failure report sent via ntfy ({})", status)
        }, "PermaLAN-P2P-Ntfy-Fail").apply { isDaemon = true }
        try {
            thread.start()
        } catch (_: Exception) {
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        connectFuture?.complete(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        engine?.close()
        engine = null
        signalPath?.let { deleteSignalQuietly(it) }
        signalPath = null
    }

    private fun runAcceptLoop(ss: ServerSocket, eng: P2pEngine, sessionId: Int) {
        while (!closed.get() && !ss.isClosed && !Thread.currentThread().isInterrupted) {
            val socket = try {
                // No Nagle: game packets are small and must not wait for an ACK (40-200 ms stalls).
                ss.accept().apply { tcpNoDelay = true }
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                break
            }
            if (closed.get()) {
                try {
                    socket.close()
                } catch (_: Exception) {
                }
                break
            }
            val conv = nextConv.getAndAdd(2L)
            eng.openClientStream(sessionId, conv, socket)
        }
    }

    private fun deleteSignalQuietly(path: String) {
        try {
            backend.delete(path)
        } catch (_: Exception) {
        }
    }

    private companion object {
        private const val GSCRIPT_CONNECT_TIMEOUT_MS = 60_000L
        private const val NTFY_MAX_MESSAGE_CHARS = 4096
    }
}
