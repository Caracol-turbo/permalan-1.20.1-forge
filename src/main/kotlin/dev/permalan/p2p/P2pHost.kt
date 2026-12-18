package dev.permalan.p2p

import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Transport
import dev.permalan.transport.UpnpClient
import dev.permalan.transport.UpnpMapping
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPair
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

class P2pHost(
    private val backend: StorageBackend,
    private val cloudId: String,
    private val lanPort: Int,
    private val keyFile: Path,
    private val stunServers: List<Endpoint> = Candidates.DEFAULT_STUN_SERVERS,
    private val upnpUdp: Endpoint? = null,
    private val includeLoopback: Boolean = false,
    private val candidateTransform: ((List<Candidate>) -> List<Candidate>)? = null,
    private val useUpnp: Boolean = false,
) {
    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val handledSignals = HashSet<String>()
    private val readAttempts = HashMap<String, Int>()
    private val handledRequestIds = HashSet<String>()
    private val handledFailReportIds = HashSet<String>()

    /** Called with the guest name when a guest reports (via ntfy) that its P2P connection failed. */
    @Volatile
    var onGuestP2pFailed: ((String) -> Unit)? = null

    @Volatile
    private var engine: P2pEngine? = null

    @Volatile
    private var voiceBridge: HostVoiceBridge? = null

    @Volatile
    private var pollThread: Thread? = null
    private var keepaliveThread: Thread? = null

    @Volatile
    private var ntfySubscriber: NtfySignal.Subscriber? = null

    /** Connection to our home relay, where guests send their join requests instantly. */
    @Volatile
    private var relayClient: dev.permalan.p2p.relay.RelayClient? = null

    @Volatile
    private var upnpMapping: UpnpMapping? = null

    fun start(): Transport? {
        if (stopped.get() || !started.compareAndSet(false, true)) return null
        P2pDiagnostics.reset()

        val keyPair = loadOrCreateKeyPair(keyFile)
        val pubRaw = Crypto.encodePublicKey(keyPair.public)

        val eng = try {
            P2pEngine()
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to open P2P UDP socket: {}", e.message)
            return null
        }

        val effectiveUpnp = if (useUpnp && upnpUdp == null) {
            try {
                setUpnpMapping(eng.localPort)
            } catch (e: Exception) {
                PermaLan.LOG.warn("P2P UPnP setup failed: {}", e.message)
                null
            }
        } else {
            upnpUdp
        }

        val candidates = try {
            var gathered = Candidates.gather(eng.channel, eng.localPort, effectiveUpnp, stunServers)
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
            PermaLan.LOG.warn("Failed to gather P2P candidates: {}", e.message)
            eng.close()
            return null
        }

        val kindCounts = Candidates.formatKindCounts(candidates)
        P2pDiagnostics.localCandidates = kindCounts
        PermaLan.LOG.info(
            "P2P candidates: {} total ({})",
            candidates.size,
            kindCounts,
        )

        if (stopped.get()) {
            eng.close()
            return null
        }

        eng.start()
        engine = eng

        val thread = Thread({
            runPollLoop(eng, keyPair, candidates)
        }, "PermaLAN-P2P-Signal").apply { isDaemon = true }
        pollThread = thread
        thread.start()

        // Carrier-grade NATs drop idle UDP mappings in as little as ~30 s. The public address we
        // publish in the offer must stay valid until a guest joins, so keep the mapping warm by
        // sending a STUN binding request from the same socket every KEEPALIVE_INTERVAL_MS.
        val keepalive = Thread({ runKeepalive(eng) }, "PermaLAN-P2P-Keepalive").apply { isDaemon = true }
        keepaliveThread = keepalive
        keepalive.start()

        if (NtfySignal.enabled() && !stopped.get()) {
            try {
                val pubB64 = P2pSignal.encodeBase64(pubRaw)
                val ntfyKey = NtfySignal.key(cloudId, pubB64)
                val sub = NtfySignal.Subscriber(NtfySignal.topic(cloudId, pubB64)) { text ->
                    handleSealedSignal(ntfyKey, text, "ntfy", keyPair, candidates)
                }
                ntfySubscriber = sub
                P2pDiagnostics.ntfyStateProvider = { sub.state }
                sub.start()
            } catch (e: Exception) {
                PermaLan.LOG.warn("P2P ntfy subscriber failed to start: {}", e.message)
                P2pDiagnostics.ntfyStateProvider = null
                ntfySubscriber = null
            }
        }

        val relay = if (stopped.get()) null else startRelay(pubRaw, keyPair, candidates)

        PermaLan.LOG.info("P2P host listening on UDP port {} with {} candidate(s)", eng.localPort, candidates.size)
        P2pDiagnostics.listening = true
        val voicePort = VoiceChat.hostPort(lanPort)
        if (voicePort != null) voiceBridge = HostVoiceBridge(eng, voicePort)
        return P2pSignal.encodeOffer(pubRaw, candidates, relay?.relayUrl, relay?.let { relayIdentity?.endpointId }, voicePort)
    }

    @Volatile
    private var relayIdentity: dev.permalan.p2p.relay.RelayIdentity? = null

    /**
     * Connects to the closest relay so guests can reach us there in milliseconds (the cloud file
     * and ntfy stay as fallbacks). Returns null when the relay is turned off or fails to start.
     */
    private fun startRelay(
        pubRaw: ByteArray,
        keyPair: KeyPair,
        candidates: List<Candidate>,
    ): dev.permalan.p2p.relay.RelayClient? = try {
        val home = dev.permalan.p2p.relay.RelayMap.pickHome()
        if (home == null) {
            null
        } else {
            val identity = dev.permalan.p2p.relay.RelayIdentity.loadOrCreate(keyFile.resolveSibling("relay-key"))
            relayIdentity = identity
            val signalKey = NtfySignal.key(cloudId, P2pSignal.encodeBase64(pubRaw))
            val client = dev.permalan.p2p.relay.RelayClient(
                relayUrl = home,
                identity = identity,
                onDatagram = { source, data ->
                    val sealed = dev.permalan.p2p.relay.RelaySignal.decode(data)
                    if (sealed != null) {
                        handleSealedSignal(signalKey, sealed, "relay", keyPair, candidates)
                    } else {
                        // Session traffic of a guest using the relay path.
                        engine?.onRelayDatagram(source, data)
                    }
                },
                authToken = dev.permalan.p2p.relay.RelayMap.authToken(),
            )
            engine?.attachRelay { peer, bytes -> client.send(peer, bytes) }
            relayClient = client
            P2pDiagnostics.relayProvider = { client.relayUrl to client.state.name.lowercase() }
            client.start()
            client
        }
    } catch (e: Exception) {
        PermaLan.LOG.warn("P2P relay failed to start: {}", e.message)
        null
    }

    /** A join request or failure report sealed with the world's signaling key (ntfy or relay). */
    private fun handleSealedSignal(
        key: ByteArray,
        sealedText: String,
        via: String,
        keyPair: KeyPair,
        candidates: List<Candidate>,
    ) {
        val bytes = NtfySignal.open(key, sealedText) ?: return
        val failReport = P2pSignal.decodeFailReport(bytes)
        if (failReport != null) {
            handleFailReport(failReport)
        } else {
            P2pSignal.decodeRequest(bytes)?.let { handleRequest(it, via, keyPair, candidates) }
        }
    }

    private fun runKeepalive(eng: P2pEngine) {
        val targets = stunServers.take(2)
        var failures = 0
        while (!stopped.get() && !Thread.currentThread().isInterrupted) {
            try {
                Thread.sleep(KEEPALIVE_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
            if (stopped.get()) return
            for (server in targets) {
                try {
                    val txId = ByteArray(12).also { keepaliveRng.nextBytes(it) }
                    val target = java.net.InetSocketAddress(java.net.InetAddress.getByName(server.host), server.port)
                    eng.channel.send(java.nio.ByteBuffer.wrap(Stun.encodeBindingRequest(txId)), target)
                    failures = 0
                } catch (e: Exception) {
                    if (++failures == 3) PermaLan.LOG.info("P2P keepalive failing: {}", e.message)
                }
            }
        }
    }

    fun stats(): List<P2pSessionStats> = engine?.stats() ?: emptyList()

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        P2pDiagnostics.listening = false
        val sub = ntfySubscriber
        ntfySubscriber = null
        P2pDiagnostics.ntfyStateProvider = null
        if (sub != null) {
            try {
                sub.stop()
            } catch (_: Exception) {
            }
        }
        relayClient?.let { runCatching { it.close() } }
        relayClient = null
        P2pDiagnostics.relayProvider = null
        pollThread?.interrupt()
        pollThread = null
        keepaliveThread?.interrupt()
        keepaliveThread = null
        voiceBridge?.close()
        voiceBridge = null
        engine?.close()
        engine = null
        val mapping = upnpMapping
        upnpMapping = null
        if (mapping != null) {
            try {
                UpnpClient.unmap(mapping)
            } catch (_: Exception) {
            }
        }
    }

    private fun setUpnpMapping(port: Int): Endpoint? {
        val lock = ReentrantLock()
        val changed = lock.newCondition()
        var result: UpnpMapping? = null
        var abandoned = false
        val worker = Thread({
            try {
                val gateway = UpnpClient.discover()
                if (gateway == null) {
                    P2pDiagnostics.upnp = "no_router"
                    PermaLan.LOG.info("P2P UPnP: no UPnP router found")
                    return@Thread
                }
                val mapping = UpnpClient.map(gateway, port, "PermaLAN P2P", protocol = "UDP")
                if (mapping == null) {
                    P2pDiagnostics.upnp = "refused"
                    PermaLan.LOG.info("P2P UPnP: router refused the UDP mapping")
                    return@Thread
                }
                if (!UpnpClient.isPublicIpv4(mapping.externalIp)) {
                    P2pDiagnostics.upnp = "cgnat"
                    PermaLan.LOG.info("P2P UPnP: router mapped the port but its WAN address is not public (double NAT/CGNAT)")
                    try {
                        UpnpClient.unmap(mapping)
                    } catch (_: Exception) {
                    }
                    return@Thread
                }
                var discard = false
                lock.lock()
                try {
                    if (abandoned || stopped.get()) {
                        discard = true
                    } else {
                        result = mapping
                    }
                } finally {
                    lock.unlock()
                }
                if (discard) {
                    try {
                        UpnpClient.unmap(mapping)
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("P2P UPnP setup failed: {}", e.message)
            } finally {
                lock.lock()
                try {
                    changed.signalAll()
                } finally {
                    lock.unlock()
                }
            }
        }, "PermaLAN-P2P-UPnP").apply {
            isDaemon = true
            start()
        }

        val mapping: UpnpMapping?
        lock.lock()
        try {
            val deadlineNs = System.nanoTime() + UPNP_SETUP_TIMEOUT_MS * 1_000_000L
            while (result == null && worker.isAlive) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0) break
                changed.awaitNanos(remainingNs)
            }
            if (result == null) abandoned = true
            mapping = result
        } finally {
            lock.unlock()
        }
        if (mapping == null) return null
        upnpMapping = mapping
        if (stopped.get()) {
            upnpMapping = null
            try {
                UpnpClient.unmap(mapping)
            } catch (_: Exception) {
            }
            return null
        }
        P2pDiagnostics.upnp = "mapped"
        PermaLan.LOG.info("P2P UPnP: UDP port mapped (public)")
        return Endpoint(mapping.externalIp, mapping.externalPort)
    }

    private fun runPollLoop(eng: P2pEngine, keyPair: KeyPair, localCandidates: List<Candidate>) {
        val prefix = P2pSignal.requestPrefix(cloudId)
        while (!stopped.get() && !Thread.currentThread().isInterrupted) {
            try {
                pollOnce(eng, keyPair, prefix, localCandidates)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (e: Exception) {
                PermaLan.LOG.warn("P2P signaling poll failed: {}", e.message)
            }
            try {
                Thread.sleep(SIGNAL_POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }

    private fun pollOnce(
        eng: P2pEngine,
        keyPair: KeyPair,
        prefix: String,
        localCandidates: List<Candidate>,
    ) {
        val files = backend.listQuick(prefix)
        PermaLan.LOG.debug("P2P signaling poll: {} file(s) listed", files.size)
        for (file in files) {
            if (stopped.get()) return
            if (!file.path.endsWith(".json")) continue
            val listKey = "${file.path}#${file.etag}"
            if (listKey in handledSignals) continue

            val versioned = backend.readSmall(file.path)
            if (versioned == null) {
                // Not readable yet (slow backend: listed but not visible for reads) -> retry next poll.
                val attempts = (readAttempts[file.path] ?: 0) + 1
                readAttempts[file.path] = attempts
                if (attempts >= MAX_READ_ATTEMPTS) {
                    PermaLan.LOG.info(
                        "P2P: signaling request file unreadable after {} attempt(s), giving up (age at listing unknown)",
                        attempts,
                    )
                    handledSignals.add(listKey)
                    readAttempts.remove(file.path)
                } else {
                    PermaLan.LOG.info(
                        "P2P: signaling request file not readable yet (attempt {}/{}), will retry next poll",
                        attempts,
                        MAX_READ_ATTEMPTS,
                    )
                }
                continue
            }
            readAttempts.remove(file.path)
            val readKey = "${file.path}#${versioned.etag}"
            handledSignals.add(listKey)
            handledSignals.add(readKey)

            val hostPubB64 = P2pSignal.encodeBase64(Crypto.encodePublicKey(keyPair.public))
            val req = P2pSignal.decodeCloudRequest(NtfySignal.key(cloudId, hostPubB64), versioned.bytes)
            if (req == null) {
                PermaLan.LOG.debug("P2P: could not decode signaling request file (encrypted with a wrong key or bad format), ignoring it")
                continue
            }
            handleRequest(req, "drive", keyPair, localCandidates)
        }
    }

    @Synchronized
    private fun handleFailReport(report: P2pFailReport) {
        if (stopped.get()) return
        val ageMs = backend.serverTimeMillis() - report.t
        if (ageMs > P2pSignal.MAX_FAIL_REPORT_AGE_MS) {
            PermaLan.LOG.info(
                "P2P: skipping stale failure report (age={} s, limit={} s)",
                ageMs / 1000,
                P2pSignal.MAX_FAIL_REPORT_AGE_MS / 1000,
            )
            return
        }
        if (!handledFailReportIds.add(report.id)) {
            PermaLan.LOG.debug("P2P: failure report {} already handled, skipping", report.id)
            return
        }
        val guestName = report.name.takeIf { it.isNotBlank() } ?: report.id
        PermaLan.LOG.info("P2P: guest '{}' reported that its P2P connection failed", guestName)
        try {
            onGuestP2pFailed?.invoke(guestName)
        } catch (e: Exception) {
            PermaLan.LOG.warn("P2P: failure report callback failed: {}", e.message)
        }
    }

    @Synchronized
    private fun handleRequest(
        req: ClientRequest,
        via: String,
        keyPair: KeyPair,
        localCandidates: List<Candidate>,
    ) {
        if (stopped.get()) return
        val eng = engine ?: return
        if (req.id in handledRequestIds) {
            PermaLan.LOG.debug("P2P: signaling request {} already handled, skipping ({})", req.id, via)
            return
        }
        val ageMs = backend.serverTimeMillis() - req.t
        if (ageMs > P2pSignal.MAX_SIGNAL_AGE_MS) {
            PermaLan.LOG.info(
                "P2P: skipping stale signaling request (age={} s, limit={} s)",
                ageMs / 1000,
                P2pSignal.MAX_SIGNAL_AGE_MS / 1000,
            )
            return
        }

        val token = P2pSignal.decodeBase64(req.token)
        if (token == null) {
            PermaLan.LOG.info("P2P: signaling request has undecodable token, skipping")
            return
        }
        val eph = P2pSignal.decodeBase64(req.eph)
        if (eph == null) {
            PermaLan.LOG.info("P2P: signaling request has undecodable ephemeral key, skipping")
            return
        }
        handledRequestIds.add(req.id)
        val peerName = req.name?.takeIf { it.isNotBlank() } ?: req.id
        val peerCandidates = req.cands.map { it.toCandidate() }

        PermaLan.LOG.info(
            "Accepted P2P signaling request from '{}' via {} ({} candidate(s))",
            peerName,
            via,
            peerCandidates.size,
        )
        P2pDiagnostics.lastRequestPeer = peerName
        P2pDiagnostics.lastRequestVia = via
        P2pDiagnostics.lastRequestAtMillis = System.currentTimeMillis()
        P2pDiagnostics.lastSignalDelayMs = ageMs.coerceAtLeast(0L)
        eng.addHostSession(
            sessionId = req.sid,
            peerName = peerName,
            token = token,
            hostStaticPrivate = keyPair.private,
            expectedClientPub = eph,
            peerCandidates = peerCandidates,
            lanPort = lanPort,
            localCandidates = localCandidates,
            // The guest's id on our relay: the session may start there and move to a direct path.
            relayPeer = if (relayClient != null) {
                req.rid?.let { P2pSignal.decodeBase64(it) }?.takeIf { it.size == dev.permalan.p2p.relay.RelayFrames.KEY_SIZE }
            } else {
                null
            },
        )
    }

    private fun loadOrCreateKeyPair(path: Path): KeyPair {
        try {
            if (Files.isRegularFile(path) && Files.size(path) == KEY_FILE_SIZE.toLong()) {
                val raw = Files.readAllBytes(path)
                if (raw.size == KEY_FILE_SIZE) {
                    val priv = Crypto.decodePrivateKey(raw.copyOfRange(0, Crypto.PRIVATE_KEY_SIZE))
                    val pub = Crypto.decodePublicKey(raw.copyOfRange(Crypto.PRIVATE_KEY_SIZE, KEY_FILE_SIZE))
                    return KeyPair(pub, priv)
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Invalid P2P host key file, regenerating: {}", e.message)
        }

        val generated = Crypto.generateX25519KeyPair()
        val privBytes = Crypto.encodePrivateKey(generated.private)
        val pubBytes = Crypto.encodePublicKey(generated.public)
        val combined = ByteArray(KEY_FILE_SIZE)
        System.arraycopy(privBytes, 0, combined, 0, Crypto.PRIVATE_KEY_SIZE)
        System.arraycopy(pubBytes, 0, combined, Crypto.PRIVATE_KEY_SIZE, Crypto.PUBLIC_KEY_SIZE)

        path.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        Files.write(path, combined)
        applyBestEffortPrivatePermissions(path)
        return generated
    }

    private fun applyBestEffortPrivatePermissions(path: Path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
            return
        } catch (_: UnsupportedOperationException) {
        } catch (_: Exception) {
        }
        try {
            val f = path.toFile()
            f.setReadable(false, false)
            f.setReadable(true, true)
            f.setWritable(false, false)
            f.setWritable(true, true)
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val KEEPALIVE_INTERVAL_MS = 15_000L
        val keepaliveRng = java.security.SecureRandom()
        private const val KEY_FILE_SIZE = Crypto.PRIVATE_KEY_SIZE + Crypto.PUBLIC_KEY_SIZE
        private const val SIGNAL_POLL_INTERVAL_MS = 2_000L
        private const val MAX_READ_ATTEMPTS = 15
        private const val UPNP_SETUP_TIMEOUT_MS = 6000L
    }
}
