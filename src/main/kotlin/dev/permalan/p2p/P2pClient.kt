package dev.permalan.p2p

import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Transport
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.PublicKey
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

    /** Our connection to the host's relay, used to deliver the join request instantly. */
    @Volatile
    private var relayClient: dev.permalan.p2p.relay.RelayClient? = null

    fun connect(timeoutMs: Long = 15_000L): Int? {
        if (closed.get()) return null
        val host = decodeHostOffer() ?: return null
        val session = openSession(host) ?: return null
        val ready = startHandshake(session)
        val signal = publishJoinRequest(session) ?: return null
        val waitMs = hostAnswerWaitMs(timeoutMs)
        val outcome = try {
            if (!writeCloudRequest(signal)) return null
            awaitHostAnswer(session, ready, waitMs)
        } finally {
            deleteSignalQuietly(signal.path)
        }

        if (!outcome.connected && !outcome.timedOut) {
            recordHandshakeFailure(session)
        }

        if (!outcome.connected || closed.get()) {
            close()
            return null
        }

        return startLocalBridge(session)
    }

    /** Host offer fields that [connect] needs after decoding. */
    private class HostTarget(
        val offer: HostOffer,
        val staticPub: PublicKey,
        val candidates: List<Candidate>,
    )

    /** State of one connect attempt, shared by its steps. */
    private class ClientSession(
        val host: HostTarget,
        val clientId: String,
        val token: ByteArray,
        val sessionId: Int,
        val hello: Handshake.ClientHello,
        val ephPubRaw: ByteArray,
        val eng: P2pEngine,
        val localCandidates: List<Candidate>,
        val relay: RelayLink?,
    )

    /** Signaling request already built; the cloud copy is written by [writeCloudRequest]. */
    private class PendingSignal(
        val path: String,
        val cloudRequestBytes: ByteArray,
    )

    private class WaitOutcome(
        val connected: Boolean,
        val timedOut: Boolean,
    )

    private fun decodeHostOffer(): HostTarget? {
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

        // -Dpermalan.p2p.relayOnly=true: skip every direct path, to test the relay on one machine or LAN.
        val peerCandidates = if (relayOnly) emptyList() else hostOffer.cands.map { it.toCandidate() }
        PermaLan.LOG.info(
            "P2P host offer: {} candidate(s) ({})",
            peerCandidates.size,
            Candidates.formatKindCounts(peerCandidates),
        )
        // Without direct candidates the host may still be reached through its relay (an impossible
        // NAT): only give up when there is no relay either.
        val relayUsable = hostOffer.relay != null && hostOffer.rid != null &&
            dev.permalan.p2p.relay.RelayMap.relays().isNotEmpty()
        if (peerCandidates.isEmpty() && !relayUsable) {
            PermaLan.LOG.info("P2P: host offer contains no candidates")
            return null
        }
        return HostTarget(hostOffer, hostStaticPub, peerCandidates)
    }

    private val relayOnly: Boolean get() = System.getProperty("permalan.p2p.relayOnly").toBoolean()

    private fun openSession(host: HostTarget): ClientSession? {
        val rng = SecureRandom()
        val clientId = UUID.randomUUID().toString()
        reportHostPubB64 = host.offer.pub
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
        val relay = openRelay(host.offer, eng)

        val localCandidates = gatherLocalCandidates(eng) ?: return null

        if (closed.get()) {
            close()
            return null
        }
        return ClientSession(host, clientId, token, sessionId, hello, ephPubRaw, eng, localCandidates, relay)
    }

    /** Our side of the host's relay: the client, our id on it, the host's id, and when we are authenticated. */
    private class RelayLink(
        val client: dev.permalan.p2p.relay.RelayClient,
        val selfId: ByteArray,
        val hostId: ByteArray,
        val connected: CompletableFuture<Boolean>,
    )

    /**
     * Connects to the relay the host's offer names (when it names one and the relay is not turned
     * off). The relay then carries the join request instantly and serves as a session path: the
     * session starts on whichever path answers first and moves to a direct one when punching works.
     */
    private fun openRelay(offer: HostOffer, eng: P2pEngine): RelayLink? {
        val relayUrl = offer.relay ?: return null
        val hostRelayId = offer.rid?.let { P2pSignal.decodeBase64(it) } ?: return null
        if (dev.permalan.p2p.relay.RelayMap.relays().isEmpty()) return null
        val identity = dev.permalan.p2p.relay.RelayIdentity.generate()
        val connected = CompletableFuture<Boolean>()
        val client = dev.permalan.p2p.relay.RelayClient(
            relayUrl = relayUrl,
            identity = identity,
            onDatagram = { source, data ->
                // Only the host talks to us here; signaling messages are not for the client.
                if (source.contentEquals(hostRelayId) && dev.permalan.p2p.relay.RelaySignal.decode(data) == null) {
                    eng.onRelayDatagram(source, data)
                }
            },
            onStateChange = { state ->
                if (state == dev.permalan.p2p.relay.RelayClient.State.CONNECTED) connected.complete(true)
            },
            authToken = dev.permalan.p2p.relay.RelayMap.authToken(),
        )
        eng.relayOnly = relayOnly
        eng.attachRelay { peer, bytes -> client.send(peer, bytes) }
        relayClient = client
        client.start()
        return RelayLink(client, identity.endpointId, hostRelayId, connected)
    }

    private fun gatherLocalCandidates(eng: P2pEngine): List<Candidate>? {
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
            if (relayOnly) gathered = emptyList()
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
        return localCandidates
    }

    /** Starts the engine and registers the client session; the future completes when the probe/handshake ends. */
    private fun startHandshake(session: ClientSession): CompletableFuture<Boolean> {
        val ready = CompletableFuture<Boolean>()
        connectFuture = ready

        session.eng.start()
        session.eng.addClientSession(
            sessionId = session.sessionId,
            peerName = peerName ?: session.clientId,
            token = session.token,
            hostStaticPublic = session.host.staticPub,
            clientHello = session.hello,
            peerCandidates = session.host.candidates,
            onConnected = { ok -> ready.complete(ok) },
            localCandidates = session.localCandidates,
            relayPeer = session.relay?.hostId,
        )
        return ready
    }

    /** Builds the join request, encrypts the cloud copy and sends the ntfy copy (cloud write comes later). */
    private fun publishJoinRequest(session: ClientSession): PendingSignal? {
        val path = P2pSignal.requestPath(cloudId, session.clientId)
        signalPath = path
        val req = ClientRequest(
            v = P2pSignal.VERSION,
            id = session.clientId,
            eph = P2pSignal.encodeBase64(session.ephPubRaw),
            token = P2pSignal.encodeBase64(session.token),
            sid = session.sessionId,
            cands = session.localCandidates.map { SignalCandidate.from(it) },
            t = backend.serverTimeMillis(),
            name = peerName,
            rid = session.relay?.let { P2pSignal.encodeBase64(it.selfId) },
        )

        val hostPubB64 = session.host.offer.pub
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
        session.relay?.let { sendViaRelay(it, P2pSignal.encodeRequest(req), hostPubB64) }
        return PendingSignal(path, cloudRequestBytes)
    }

    /**
     * Sends the join request through the host's relay as soon as we are authenticated there: it
     * arrives in milliseconds instead of waiting for the host's next cloud poll. The ntfy and cloud
     * copies go out regardless.
     */
    private fun sendViaRelay(link: RelayLink, requestBytes: ByteArray, hostPubB64: String) {
        val sealed = try {
            NtfySignal.seal(NtfySignal.key(cloudId, hostPubB64), requestBytes)
        } catch (e: Exception) {
            PermaLan.LOG.info("P2P: could not seal the relay request: {}", e.message)
            return
        }
        link.connected.orTimeout(RELAY_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS).whenComplete { ok, _ ->
            if (ok == true && !closed.get()) {
                val message = dev.permalan.p2p.relay.RelaySignal.encode(dev.permalan.p2p.relay.RelaySignal.KIND_SIGNAL, sealed)
                val sent = link.client.send(link.hostId, message)
                PermaLan.LOG.info("P2P: join request also sent via relay ({})", if (sent) "ok" else "dropped")
            } else {
                PermaLan.LOG.info("P2P: relay not reachable; using ntfy and the cloud only")
            }
        }
    }

    private fun hostAnswerWaitMs(timeoutMs: Long): Long =
        if (backend.id == "gscript") {
            timeoutMs.coerceAtLeast(GSCRIPT_CONNECT_TIMEOUT_MS)
        } else {
            timeoutMs
        }

    /** Writes the cloud copy of the request. Returns false when [connect] must give up (returns null). */
    private fun writeCloudRequest(signal: PendingSignal): Boolean {
        val path = signal.path
        if (NtfySignal.enabled()) {
            // The request already went out through ntfy (fast). The cloud copy is only a fallback,
            // and on Google Apps Script its locked write takes seconds: do it without waiting.
            Thread({
                try {
                    if (backend.writeIfMatch(path, signal.cloudRequestBytes, null) is CasResult.Conflict) {
                        PermaLan.LOG.warn("P2P signaling request path conflict for {}", path)
                    }
                } catch (e: Exception) {
                    PermaLan.LOG.info("P2P: signaling write failed (ntfy still used): {}", e.message)
                }
            }, "PermaLAN-P2P-Cloud-Signal").apply { isDaemon = true }.start()
        } else {
            val writeRes = try {
                backend.writeIfMatch(path, signal.cloudRequestBytes, null)
            } catch (e: Exception) {
                PermaLan.LOG.info("P2P: signaling write failed: {}", e.message)
                return false
            }
            if (writeRes is CasResult.Conflict) {
                PermaLan.LOG.warn("P2P signaling request path conflict for {}", path)
                close()
                return false
            }
        }
        return true
    }

    private fun awaitHostAnswer(
        session: ClientSession,
        ready: CompletableFuture<Boolean>,
        waitMs: Long,
    ): WaitOutcome {
        var timedOut = false
        PermaLan.LOG.info("P2P: signaling request written, waiting for host (up to {} s)", waitMs / 1000)
        val connected = try {
            ready.get(waitMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            timedOut = true
            PermaLan.LOG.info(
                "P2P: no answer from host within {} s ({} candidate(s) sent)",
                waitMs / 1000,
                session.localCandidates.size,
            )
            P2pDiagnostics.lastResult = "no_answer"
            val punch = session.eng.punchStats(session.sessionId) ?: P2pPunchStats(0, 0, emptyMap())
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
        return WaitOutcome(connected, timedOut)
    }

    private fun recordHandshakeFailure(session: ClientSession) {
        PermaLan.LOG.info("P2P: handshake failed: host answered but the connection was not established")
        val punch = session.eng.punchStats(session.sessionId) ?: P2pPunchStats(0, 0, emptyMap())
        val punchText = punch.describe()
        PermaLan.LOG.info("P2P punch result: {}", punchText)
        P2pDiagnostics.lastPunch = punchText
        P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
        P2pDiagnostics.lastResult = "failed"
    }

    /** Binds the loopback TCP proxy and starts its accept thread; returns the local port. */
    private fun startLocalBridge(session: ClientSession): Int? {
        val eng = session.eng
        val sessionId = session.sessionId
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
        val voicePort = session.host.offer.voice
        if (voicePort != null && VoiceChat.installed()) {
            voiceBridge = GuestVoiceBridge.start(eng, sessionId, voicePort)
        }
        val connectedPunch = eng.punchStats(sessionId) ?: P2pPunchStats(0, 0, emptyMap())
        P2pDiagnostics.lastPunch = connectedPunch.describe()
        P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
        return ss.localPort
    }

    fun stats(): P2pSessionStats? = engine?.stats()?.firstOrNull()

    /**
     * Tells the host over ntfy (same topic/key as the join request) that this guest could not
     * establish P2P, so the host knows. Publishes on a daemon thread; never throws.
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

    @Volatile
    private var voiceBridge: GuestVoiceBridge? = null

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
        relayClient?.let { runCatching { it.close() } }
        relayClient = null
        voiceBridge?.close()
        voiceBridge = null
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
        private const val RELAY_CONNECT_TIMEOUT_MS = 5_000L
        private const val NTFY_MAX_MESSAGE_CHARS = 4096
    }
}
