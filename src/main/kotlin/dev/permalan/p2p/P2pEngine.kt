package dev.permalan.p2p

import dev.permalan.PermaLan
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class P2pSessionStats(
    val sessionId: Int,
    val peerName: String,
    val peerAddress: InetSocketAddress?,
    val pathKind: String?,
    val rttMs: Int?,
    val bytesIn: Long,
    val bytesOut: Long,
    val connected: Boolean,
)

data class P2pPunchStats(
    val sent: Int,
    val received: Int,
    val pairsByKind: Map<String, Int>,
) {
    val pairsTried: Int get() = pairsByKind.values.sum()

    fun describe(): String {
        val detail = if (pairsByKind.isEmpty()) {
            "none"
        } else {
            pairsByKind.entries.joinToString(", ") { "${it.key} ${it.value}" }
        }
        return "sent=$sent, received=$received, pairs tried=$pairsTried ($detail)"
    }
}

class P2pEngine {
    val channel: DatagramChannel
    val localPort: Int
    val supportsIpv6: Boolean

    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val commands = ConcurrentLinkedQueue<() -> Unit>()
    private val sessions = HashMap<Int, SessionState>()

    @Volatile
    private var selector: Selector? = null

    @Volatile
    private var ioThread: Thread? = null

    @Volatile
    private var statsSnapshot: List<P2pSessionStats> = emptyList()

    private val punchAccumulators = ConcurrentHashMap<Int, PunchAccumulator>()

    init {
        val ch = try {
            DatagramChannel.open().apply {
                bind(InetSocketAddress(0))
            }
        } catch (_: Exception) {
            DatagramChannel.open(StandardProtocolFamily.INET).apply {
                bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0))
            }
        }
        ch.configureBlocking(false)
        channel = ch
        val localAddr = ch.localAddress as InetSocketAddress
        localPort = localAddr.port
        supportsIpv6 = localAddr.address is Inet6Address
    }

    fun start() {
        check(!closed.get()) { "P2pEngine is already closed" }
        if (!running.compareAndSet(false, true)) return

        val sel = Selector.open()
        channel.configureBlocking(false)
        channel.register(sel, SelectionKey.OP_READ)
        selector = sel

        val thread = Thread({
            runIoLoop(sel)
        }, "PermaLAN-P2P-IO").apply { isDaemon = true }
        ioThread = thread
        thread.start()
    }

    fun wakeup() {
        selector?.wakeup()
    }

    fun stats(): List<P2pSessionStats> = statsSnapshot

    fun punchStats(sessionId: Int): P2pPunchStats? = punchAccumulators[sessionId]?.snapshot()

    // ---------------------------------------------------------------- relay path
    //
    // A relay (iroh relay protocol, see p2p/relay) is one more candidate path to a peer. Each relay
    // peer gets a placeholder unresolved address, so the probe/handshake/data code treats it like
    // any UDP path. A working direct path is always preferred; while on the relay, hole punching
    // is retried now and then, and a direct path that goes silent falls back to the relay.

    /** Sends a datagram to a peer through the relay; set by the P2P host or client owning the relay connection. */
    @Volatile
    private var relaySender: ((peerId: ByteArray, bytes: ByteArray) -> Boolean)? = null
    private val relayAddrByPeer = ConcurrentHashMap<String, InetSocketAddress>()
    private val relayPeerByAddr = ConcurrentHashMap<InetSocketAddress, ByteArray>()
    private val nextRelayPort = AtomicInteger(1)

    /** Testing switch: ignore every direct UDP packet and send only through the relay. */
    @Volatile
    var relayOnly: Boolean = false

    fun attachRelay(sender: (peerId: ByteArray, bytes: ByteArray) -> Boolean) {
        relaySender = sender
    }

    /** A datagram that arrived from [peerId] through the relay. */
    fun onRelayDatagram(peerId: ByteArray, bytes: ByteArray) {
        val addr = relayAddress(peerId)
        enqueueCommand {
            val nowNs = System.nanoTime()
            handleDatagram(bytes, addr, nowNs, nowNs / 1_000_000L)
        }
    }

    private fun relayAddress(peerId: ByteArray): InetSocketAddress =
        relayAddrByPeer.computeIfAbsent(peerId.joinToString("") { "%02x".format(it) }) {
            InetSocketAddress.createUnresolved(RELAY_HOST, nextRelayPort.getAndIncrement() and 0xffff)
                .also { relayPeerByAddr[it] = peerId.copyOf() }
        }

    private fun isRelay(addr: InetSocketAddress?): Boolean =
        addr != null && addr.isUnresolved && addr.hostString == RELAY_HOST

    private fun withRelay(resolved: List<ResolvedCandidate>, relayPeer: ByteArray?): List<ResolvedCandidate> =
        if (relayPeer == null) resolved else resolved + ResolvedCandidate(RELAY_KIND, relayAddress(relayPeer))

    /** Makes [path] the session's path (logging moves between direct and relay). */
    private fun switchPath(session: SessionState, path: InetSocketAddress, kind: String, nowMs: Long) {
        val wasRelay = isRelay(session.peerAddress)
        session.peerAddress = path
        session.pathKind = kind
        session.lastFromPeerMs = nowMs
        if (wasRelay && !isRelay(path)) {
            PermaLan.LOG.info("P2P session {}: moved from the relay to a direct path ({})", session.sessionId, kind)
        } else if (!wasRelay && isRelay(path)) {
            PermaLan.LOG.info("P2P session {}: direct path silent, using the relay", session.sessionId)
        }
        refreshStats()
    }

    fun addHostSession(
        sessionId: Int,
        peerName: String,
        token: ByteArray,
        hostStaticPrivate: PrivateKey,
        expectedClientPub: ByteArray,
        peerCandidates: List<Candidate>,
        lanPort: Int,
        localCandidates: List<Candidate> = emptyList(),
        relayPeer: ByteArray? = null,
    ) {
        val resolved = withRelay(resolveCandidates(peerCandidates), relayPeer)
        val localKinds = localCandidates.map { it.kind }.distinct()
        val tokenCopy = token.copyOf()
        val pubCopy = expectedClientPub.copyOf()
        val punch = PunchAccumulator()
        enqueueCommand {
            if (sessions.containsKey(sessionId)) return@enqueueCommand
            val nowMs = monotonicMs()
            sessions[sessionId] = SessionState(
                sessionId = sessionId,
                peerName = peerName,
                isClient = false,
                token = tokenCopy,
                candidates = resolved,
                hostStaticPrivate = hostStaticPrivate,
                expectedClientPub = pubCopy,
                lanPort = lanPort,
                localCandidateKinds = localKinds,
                punch = punch,
                createdAtMs = nowMs,
                lastValidPacketMs = nowMs,
            )
            punchAccumulators[sessionId] = punch
            refreshStats()
        }
    }

    fun addClientSession(
        sessionId: Int,
        peerName: String,
        token: ByteArray,
        hostStaticPublic: PublicKey,
        clientHello: Handshake.ClientHello,
        peerCandidates: List<Candidate>,
        onConnected: (Boolean) -> Unit,
        localCandidates: List<Candidate> = emptyList(),
        relayPeer: ByteArray? = null,
    ) {
        val resolved = withRelay(resolveCandidates(peerCandidates), relayPeer)
        val localKinds = localCandidates.map { it.kind }.distinct()
        val tokenCopy = token.copyOf()
        val punch = PunchAccumulator()
        enqueueCommand {
            if (sessions.containsKey(sessionId)) {
                onConnected(false)
                return@enqueueCommand
            }
            val nowMs = monotonicMs()
            sessions[sessionId] = SessionState(
                sessionId = sessionId,
                peerName = peerName,
                isClient = true,
                token = tokenCopy,
                candidates = resolved,
                hostStaticPublic = hostStaticPublic,
                clientHello = clientHello,
                onConnected = onConnected,
                localCandidateKinds = localKinds,
                punch = punch,
                createdAtMs = nowMs,
                lastValidPacketMs = nowMs,
            )
            punchAccumulators[sessionId] = punch
            refreshStats()
        }
    }

    fun openClientStream(sessionId: Int, conv: Long, socket: Socket) {
        enqueueCommand {
            val session = sessions[sessionId]
            if (session == null || !session.handshakeDone || session.streams.containsKey(conv)) {
                closeQuietly(socket)
                return@enqueueCommand
            }
            val nowMs = monotonicMs()
            val stream = createStreamState(session, conv, opened = true, nowMs = nowMs)
            stream.socket = socket
            session.streams[conv] = stream

            startTcpReader(stream, socket)
            startTcpWriter(session, stream, socket, connectPort = null)

            stream.kcp.send(OPEN_MARKER)
            stream.kcp.flush()
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        selector?.wakeup()
        val thread = ioThread
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(2_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        try {
            selector?.close()
        } catch (_: Exception) {
        }
        try {
            channel.close()
        } catch (_: Exception) {
        }
        punchAccumulators.clear()
    }

    // ---------------------------------------------------------------- unreliable datagrams (voice chat)

    /** Receives datagrams the peer sent with [sendDatagram] (called on the engine thread). */
    @Volatile
    var datagramHandler: ((sessionId: Int, data: ByteArray) -> Unit)? = null

    /**
     * Sends [data] once, unreliably and encrypted, over the session's current path (direct or relay).
     * Only for peers that announced support (a host with a voice port in its offer, or a guest that sent
     * one first): older versions would take it for a stream.
     */
    fun sendDatagram(sessionId: Int, data: ByteArray) {
        if (data.isEmpty() || data.size > MAX_DATAGRAM_PAYLOAD) return
        enqueueCommand {
            val session = sessions[sessionId] ?: return@enqueueCommand
            val chan = session.secureChannel ?: return@enqueueCommand
            val peer = session.peerAddress ?: return@enqueueCommand
            val plain = ByteArray(4 + data.size)
            plain[0] = 0xFF.toByte(); plain[1] = 0xFF.toByte(); plain[2] = 0xFF.toByte(); plain[3] = 0xFF.toByte()
            System.arraycopy(data, 0, plain, 4, data.size)
            sendUdp(session, chan.seal(plain), peer)
        }
    }

    private fun enqueueCommand(cmd: () -> Unit) {
        if (closed.get()) return
        commands.offer(cmd)
        selector?.wakeup()
    }

    private fun runIoLoop(sel: Selector) {
        val recvBuf = ByteBuffer.allocate(MAX_UDP_PACKET)
        var lastStatsRefreshMs = 0L

        try {
            while (running.get() && !closed.get()) {
                drainCommands()
                drainUdpPackets(recvBuf)

                val nowNs = System.nanoTime()
                val nowMs = nowNs / 1_000_000L

                tickSessions(nowNs, nowMs)

                if (nowMs - lastStatsRefreshMs >= STATS_REFRESH_MS) {
                    lastStatsRefreshMs = nowMs
                    refreshStats()
                }

                if (!running.get() || closed.get()) break
                if (!commands.isEmpty()) continue

                sel.select(IO_LOOP_MS)
                sel.selectedKeys().clear()
            }
        } catch (e: Exception) {
            if (running.get() && !closed.get()) {
                PermaLan.LOG.warn("P2P IO loop stopped unexpectedly: {}", e.message)
            }
        } finally {
            teardownAllSessions()
            refreshStats()
        }
    }

    private fun drainCommands() {
        while (true) {
            val cmd = commands.poll() ?: break
            try {
                cmd()
            } catch (e: Exception) {
                PermaLan.LOG.warn("P2P command error: {}", e.message)
            }
        }
    }

    private fun drainUdpPackets(recvBuf: ByteBuffer) {
        while (true) {
            recvBuf.clear()
            val sender = try {
                channel.receive(recvBuf)
            } catch (_: IOException) {
                break
            } ?: break

            val senderAddr = sender as? InetSocketAddress ?: continue
            recvBuf.flip()
            val len = recvBuf.remaining()
            if (len <= 0) continue
            val packet = ByteArray(len)
            recvBuf.get(packet)

            if (relayOnly) continue
            val nowNs = System.nanoTime()
            val nowMs = nowNs / 1_000_000L
            handleDatagram(packet, senderAddr, nowNs, nowMs)
        }
    }

    private fun handleDatagram(
        rawBytes: ByteArray,
        sender: InetSocketAddress,
        nowNs: Long,
        nowMs: Long,
    ) {
        val frame = Frames.decode(rawBytes) ?: return
        val session = sessions[frame.sessionId] ?: return

        when (frame) {
            is Frame.Probe -> handleProbe(session, frame, rawBytes.size, sender, nowMs)
            is Frame.ProbeAck -> handleProbeAck(session, frame, rawBytes.size, sender, nowNs, nowMs)
            is Frame.Hello -> handleHello(session, frame, rawBytes.size, sender, nowMs)
            is Frame.Welcome -> handleWelcome(session, frame, rawBytes.size, sender, nowMs)
            is Frame.Data -> handleData(session, frame, rawBytes, sender, nowMs)
            is Frame.Keepalive -> {
                if (session.peerAddress != null && sender == session.peerAddress) {
                    session.lastValidPacketMs = nowMs
                    session.bytesIn += rawBytes.size
                }
            }
            is Frame.Close -> {
                if (session.peerAddress != null && sender == session.peerAddress) {
                    session.bytesIn += rawBytes.size
                    closeSession(session, notifyFailedClient = true)
                    sessions.remove(session.sessionId)
                    refreshStats()
                }
            }
        }
        // A valid packet over the path in use keeps it alive (see the direct-path silence check).
        if (session.lastValidPacketMs == nowMs && sender == session.peerAddress) session.lastFromPeerMs = nowMs
    }

    private fun handleProbe(
        session: SessionState,
        frame: Frame.Probe,
        rawSize: Int,
        sender: InetSocketAddress,
        nowMs: Long,
    ) {
        if (!Crypto.verifyProbeMac(session.token, FrameType.PROBE, frame.sessionId, frame.counter, frame.mac)) {
            return
        }
        session.punch.received.incrementAndGet()
        session.lastValidPacketMs = nowMs
        session.bytesIn += rawSize

        val ackMac = Crypto.probeMac(session.token, FrameType.PROBE_ACK, frame.sessionId, frame.counter)
        val ackBytes = Frames.encode(Frame.ProbeAck(frame.sessionId, frame.counter, ackMac))
        sendUdp(session, ackBytes, sender)

        if (session.peerAddress == null) {
            session.peerAddress = sender
            session.pathConfirmed = true
            session.pathKind = matchCandidateKind(session.candidates, sender)
            refreshStats()
        } else if (isRelay(session.peerAddress) && !isRelay(sender)) {
            // The peer reached us directly: its NAT lets our answers back on that path.
            switchPath(session, sender, matchCandidateKind(session.candidates, sender), nowMs)
        }
    }

    private fun handleProbeAck(
        session: SessionState,
        frame: Frame.ProbeAck,
        rawSize: Int,
        sender: InetSocketAddress,
        nowNs: Long,
        nowMs: Long,
    ) {
        if (!Crypto.verifyProbeMac(session.token, FrameType.PROBE_ACK, frame.sessionId, frame.counter, frame.mac)) {
            return
        }
        session.punch.received.incrementAndGet()
        session.lastValidPacketMs = nowMs
        session.bytesIn += rawSize

        val sentNs = session.probeSentNanos.remove(frame.counter)
        val rttNs = if (sentNs != null) (nowNs - sentNs).coerceAtLeast(0L) else Long.MAX_VALUE
        val candKind = session.probeCandidateKinds.remove(frame.counter)
            ?: matchCandidateKind(session.candidates, sender)

        if (session.peerAddress == null) {
            session.peerAddress = sender
            session.pathConfirmed = true
            session.pathKind = candKind
            if (rttNs != Long.MAX_VALUE) {
                session.bestRttNs = rttNs
            }
            refreshStats()
        } else if (isRelay(session.peerAddress) && !isRelay(sender)) {
            if (rttNs != Long.MAX_VALUE) session.bestRttNs = rttNs
            switchPath(session, sender, candKind, nowMs)
        } else if (isRelay(sender) && !isRelay(session.peerAddress)) {
            // A direct path is in use: the relay only stays as the fallback.
        } else if (rttNs != Long.MAX_VALUE) {
            if (sender == session.peerAddress) {
                if (session.bestRttNs == Long.MAX_VALUE || rttNs < session.bestRttNs) {
                    session.bestRttNs = rttNs
                    refreshStats()
                }
            } else if (rttNs < session.bestRttNs) {
                session.peerAddress = sender
                session.bestRttNs = rttNs
                session.pathKind = candKind
                refreshStats()
            }
        }
    }

    private fun handleHello(
        session: SessionState,
        frame: Frame.Hello,
        rawSize: Int,
        sender: InetSocketAddress,
        nowMs: Long,
    ) {
        if (session.isClient) return
        val expectedPub = session.expectedClientPub ?: return
        val cachedWelcome = session.cachedWelcomePacket
        if (cachedWelcome != null) {
            if (!MessageDigest.isEqual(frame.ephClient, expectedPub)) return
            session.lastValidPacketMs = nowMs
            session.bytesIn += rawSize
            sendUdp(session, cachedWelcome, sender)
            return
        }

        val resp = Handshake.hostRespond(
            hello = frame,
            hostStaticPrivate = session.hostStaticPrivate ?: return,
            token = session.token,
            expectedClientPub = expectedPub,
        ) ?: return

        session.lastValidPacketMs = nowMs
        session.bytesIn += rawSize
        if (session.peerAddress == null) {
            session.peerAddress = sender
            session.pathConfirmed = true
            session.pathKind = matchCandidateKind(session.candidates, sender)
        }
        session.secureChannel = SecureChannel(resp.keys, frame.sessionId)
        session.cachedWelcomePacket = resp.packet
        session.handshakeDone = true
        P2pDiagnostics.lastResult = "connected"
        P2pDiagnostics.lastPunch = session.punch.snapshot().describe()
        P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
        sendUdp(session, resp.packet, sender)
        refreshStats()
    }

    private fun handleWelcome(
        session: SessionState,
        frame: Frame.Welcome,
        rawSize: Int,
        sender: InetSocketAddress,
        nowMs: Long,
    ) {
        if (!session.isClient || session.handshakeDone) return
        val hello = session.clientHello ?: return
        val hostStaticPub = session.hostStaticPublic ?: return
        val keys = Handshake.clientFinish(
            welcome = frame,
            expectedSessionId = frame.sessionId,
            clientEphemeralPrivate = hello.ephemeralKeyPair.private,
            hostStaticPublic = hostStaticPub,
            token = session.token,
        ) ?: return

        session.lastValidPacketMs = nowMs
        session.bytesIn += rawSize
        if (session.peerAddress == null) {
            session.peerAddress = sender
            session.pathConfirmed = true
            session.pathKind = matchCandidateKind(session.candidates, sender)
        }
        session.secureChannel = SecureChannel(keys, frame.sessionId)
        session.handshakeDone = true
        session.notifyConnected(true)
        refreshStats()
    }

    private fun handleData(
        session: SessionState,
        frame: Frame.Data,
        rawBytes: ByteArray,
        sender: InetSocketAddress,
        nowMs: Long,
    ) {
        val chan = session.secureChannel ?: return
        val plain = chan.open(frame) ?: return

        session.lastValidPacketMs = nowMs
        session.bytesIn += rawBytes.size
        if (session.peerAddress == null) {
            session.peerAddress = sender
            session.pathConfirmed = true
            session.pathKind = matchCandidateKind(session.candidates, sender)
        }

        if (plain.size > 4 && readU32LE(plain, 0) == DATAGRAM_CONV) {
            datagramHandler?.invoke(session.sessionId, plain.copyOfRange(4, plain.size))
            return
        }
        if (plain.size < Kcp.IKCP_OVERHEAD) return
        val conv = readU32LE(plain, 0)

        var stream = session.streams[conv]
        if (stream == null) {
            if (!session.isClient && (conv and 1L) == 1L) {
                stream = createStreamState(session, conv, opened = false, nowMs = nowMs)
                session.streams[conv] = stream
            } else {
                return
            }
        }

        if (stream.kcp.input(plain, plain.size) != 0) return

        while (true) {
            val msg = stream.kcp.recv() ?: break
            if (stream.closing) continue

            if (!session.isClient && !stream.opened) {
                if (msg.isEmpty()) {
                    closeStream(stream, nowMs)
                    break
                }
                stream.opened = true
                val socket = Socket().apply { tcpNoDelay = true } // no Nagle on the bridge (latency)
                stream.socket = socket
                startTcpWriter(session, stream, socket, connectPort = session.lanPort)
                continue
            }

            if (msg.isEmpty()) {
                stream.remoteEofReceived = true
                stream.signalOutboundEof()
                if (stream.localEofSent || stream.socketClosed) {
                    closeStream(stream, nowMs)
                }
            } else {
                stream.outboundToTcp.offer(msg)
            }
        }

        stream.kcp.flush()
    }

    private fun tickSessions(nowNs: Long, nowMs: Long) {
        val iter = sessions.entries.iterator()
        while (iter.hasNext()) {
            val session = iter.next().value
            // Before the handshake the peer may still be waiting for slow signaling (cloud bridge):
            // keep the session (and its NAT holes) alive longer than for an established one.
            val deadAfter = if (session.handshakeDone) DEAD_SESSION_TIMEOUT_MS else PRE_HANDSHAKE_TIMEOUT_MS
            if (nowMs - session.lastValidPacketMs >= deadAfter) {
                if (!session.isClient && !session.handshakeDone) {
                    val punchText = session.punch.snapshot().describe()
                    PermaLan.LOG.info("P2P punch result: {}", punchText)
                    P2pDiagnostics.lastPunch = punchText
                    P2pDiagnostics.lastPunchAtMillis = System.currentTimeMillis()
                    P2pDiagnostics.lastResult = "failed"
                }
                closeSession(session, notifyFailedClient = true)
                iter.remove()
                refreshStats()
                continue
            }

            // Hole punching only works while BOTH sides send at the same time. Signaling through the
            // cloud can take 5-40 s, so the client keeps punching for its whole wait and the host for
            // 20 s after accepting; fast for the first seconds, then slower to keep the NAT holes open.
            val punchAge = nowMs - session.createdAtMs
            val punchFor = if (session.isClient) CLIENT_PUNCH_DURATION_MS else HOST_PUNCH_DURATION_MS
            val punchEvery = if (punchAge < PUNCH_FAST_PHASE_MS) PUNCH_INTERVAL_MS else PUNCH_SLOW_INTERVAL_MS
            val onRelay = isRelay(session.peerAddress)
            if (onRelay && punchAge >= punchFor && nowMs >= session.nextRepunchMs) {
                // On the relay: try the direct candidates again for a few seconds now and then.
                session.repunchUntilMs = nowMs + REPUNCH_WINDOW_MS
                session.nextRepunchMs = nowMs + REPUNCH_INTERVAL_MS
            }
            if ((!session.pathConfirmed || onRelay) &&
                (punchAge < punchFor || nowMs < session.repunchUntilMs) &&
                nowMs - session.lastPunchSentMs >= punchEvery
            ) {
                session.lastPunchSentMs = nowMs
                for (cand in session.candidates) {
                    // Once on the relay there is no need to probe it; only the direct candidates.
                    if (session.pathConfirmed && isRelay(cand.address)) continue
                    val counter = session.nextProbeCounter++
                    val mac = Crypto.probeMac(session.token, FrameType.PROBE, session.sessionId, counter)
                    val probe = Frames.encode(Frame.Probe(session.sessionId, counter, mac))
                    session.recordProbeSent(counter, nowNs, cand.kind)
                    sendUdp(session, probe, cand.address)
                    session.punch.recordSent(session.localCandidateKinds, cand.kind)
                }
            }

            if (session.isClient && !session.handshakeDone) {
                val peer = session.peerAddress
                if (peer != null && nowMs - session.lastHelloSentMs >= HELLO_RETRY_MS) {
                    session.lastHelloSentMs = nowMs
                    session.clientHello?.let { sendUdp(session, it.packet, peer) }
                }
            }

            val peer = session.peerAddress
            val relayCandidate = session.candidates.firstOrNull { isRelay(it.address) }
            if (relayCandidate != null && peer != null && !isRelay(peer) && session.handshakeDone &&
                nowMs - session.lastFromPeerMs >= DIRECT_SILENCE_MS
            ) {
                // The direct path went quiet (both sides send keepalives every 2 s on it): fall back
                // to the relay at once, and punch again soon.
                switchPath(session, relayCandidate.address, RELAY_KIND, nowMs)
                session.nextRepunchMs = nowMs + REPUNCH_AFTER_FALLBACK_MS
            }
            val keepaliveEvery =
                if (relayCandidate != null && peer != null && !isRelay(peer)) DIRECT_KEEPALIVE_WITH_RELAY_MS else KEEPALIVE_INTERVAL_MS
            if (peer != null && session.handshakeDone && nowMs - session.lastKeepaliveSentMs >= keepaliveEvery) {
                session.lastKeepaliveSentMs = nowMs
                sendUdp(session, Frames.encode(Frame.Keepalive(session.sessionId)), peer)
            }

            flushRelay(session, nowNs)
            tickStreams(session, nowMs)
        }
    }

    private fun tickStreams(session: SessionState, nowMs: Long) {
        // A smaller send window over the relay keeps KCP from queueing far more than it can carry.
        val sendWindow = if (isRelay(session.peerAddress)) RELAY_SEND_WINDOW else DEFAULT_SEND_WINDOW
        for (stream in session.streams.values) {
            if (stream.sendWindow != sendWindow) {
                stream.kcp.wndsize(sendWindow, DEFAULT_SEND_WINDOW)
                stream.sendWindow = sendWindow
                stream.inboundLimit = if (sendWindow == RELAY_SEND_WINDOW) RELAY_INBOUND_BYTES else Long.MAX_VALUE
            }
        }
        val streamIter = session.streams.entries.iterator()
        while (streamIter.hasNext()) {
            val stream = streamIter.next().value
            if (stream.closing) {
                stream.kcp.update(nowMs)
                if (nowMs - stream.closedAtMs >= CONV_DROP_DELAY_MS) {
                    forceCloseSocket(stream)
                    streamIter.remove()
                }
                continue
            }

            var newlyQueued = false
            val maxWaitSnd = if (stream.sendWindow == RELAY_SEND_WINDOW) RELAY_SEND_WINDOW else MAX_KCP_WAIT_SND
            while (!stream.localEofSent && stream.kcp.waitSnd() < maxWaitSnd) {
                val chunk = stream.inboundFromTcp.poll() ?: break
                stream.inboundBytes.addAndGet(-chunk.size.toLong())
                if (chunk.isEmpty()) {
                    stream.kcp.send(EMPTY_BYTES)
                    stream.localEofSent = true
                    newlyQueued = true
                    if (stream.remoteEofReceived || stream.socketClosed) {
                        closeStream(stream, nowMs)
                    }
                    break
                } else {
                    if (stream.kcp.send(chunk) < 0) {
                        closeStream(stream, nowMs)
                        break
                    }
                    newlyQueued = true
                }
            }

            stream.kcp.update(nowMs)
            if (newlyQueued && !stream.closing) {
                stream.kcp.flush()
            }

            if (stream.kcp.state == -1) {
                closeStream(stream, nowMs)
            } else if (stream.localEofSent && stream.remoteEofReceived) {
                closeStream(stream, nowMs)
            } else if (stream.socketClosed && !stream.localEofSent && stream.inboundFromTcp.isEmpty()) {
                stream.kcp.send(EMPTY_BYTES)
                stream.localEofSent = true
                stream.kcp.flush()
                closeStream(stream, nowMs)
            }
        }
    }

    private fun createStreamState(
        session: SessionState,
        conv: Long,
        opened: Boolean,
        nowMs: Long,
    ): StreamState {
        val kcp = Kcp.gameProfile(conv) { bytes, len ->
            val chan = session.secureChannel ?: return@gameProfile
            val peer = session.peerAddress ?: return@gameProfile
            val payload = if (len == bytes.size) bytes else bytes.copyOf(len)
            val sealed = chan.seal(payload)
            sendUdp(session, sealed, peer)
        }
        kcp.update(nowMs)
        return StreamState(conv = conv, kcp = kcp, opened = opened)
    }

    private fun startTcpReader(stream: StreamState, socket: Socket) {
        val t = Thread({
            val buf = ByteArray(TCP_CHUNK_SIZE)
            try {
                val input = socket.getInputStream()
                while (!stream.socketClosed && !Thread.currentThread().isInterrupted) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        // Over the relay, hold back the game's data while a little is still waiting:
                        // whatever we buffer here delays every later packet (keepalives too).
                        while (stream.inboundBytes.get() >= stream.inboundLimit && !stream.socketClosed) {
                            Thread.sleep(2)
                        }
                        stream.inboundBytes.addAndGet(n.toLong())
                        stream.inboundFromTcp.put(buf.copyOf(n))
                        wakeup()
                    }
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                if (stream.inboundEofPushed.compareAndSet(false, true)) {
                    while (!stream.inboundFromTcp.offer(EMPTY_BYTES)) {
                        if (stream.socketClosed) break
                        try {
                            Thread.sleep(5L)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                    }
                    wakeup()
                }
            }
        }, "PermaLAN-P2P-TcpRead-${stream.conv}").apply { isDaemon = true }
        stream.readerThread = t
        t.start()
    }

    private fun startTcpWriter(
        session: SessionState,
        stream: StreamState,
        socket: Socket,
        connectPort: Int?,
    ) {
        val t = Thread({
            try {
                if (connectPort != null) {
                    socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), connectPort), TCP_CONNECT_TIMEOUT_MS)
                    P2pBridgePorts.add(socket.localPort)
                    if (stream.socketClosed || stream.closing) {
                        closeQuietly(socket)
                        return@Thread
                    }
                    startTcpReader(stream, socket)
                }
                val out = socket.getOutputStream()
                while (!stream.socketClosed) {
                    val chunk = stream.outboundToTcp.take()
                    if (chunk.isEmpty()) {
                        try {
                            if (!socket.isClosed && !socket.isOutputShutdown) {
                                socket.shutdownOutput()
                            }
                        } catch (_: IOException) {
                        }
                        break
                    }
                    out.write(chunk)
                    if (stream.outboundToTcp.isEmpty()) {
                        out.flush()
                    }
                }
            } catch (_: IOException) {
                stream.socketClosed = true
                closeQuietly(socket)
                if (stream.inboundEofPushed.compareAndSet(false, true)) {
                    stream.inboundFromTcp.offer(EMPTY_BYTES)
                    wakeup()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                if (stream.closing || (stream.localEofSent && stream.remoteEofReceived)) {
                    stream.socketClosed = true
                    closeQuietly(socket)
                }
                if (session.handshakeDone) {
                    wakeup()
                }
            }
        }, "PermaLAN-P2P-TcpWrite-${stream.conv}").apply { isDaemon = true }
        stream.writerThread = t
        t.start()
    }

    private fun closeStream(stream: StreamState, nowMs: Long) {
        if (stream.closing) return
        stream.closing = true
        stream.closedAtMs = nowMs
        stream.signalOutboundEof()
        if (stream.localEofSent || stream.kcp.state == -1) {
            stream.readerThread?.interrupt()
        }
        if (stream.kcp.state == -1) {
            forceCloseSocket(stream)
        }
    }

    private fun forceCloseSocket(stream: StreamState) {
        stream.socketClosed = true
        stream.signalOutboundEof()
        stream.readerThread?.interrupt()
        stream.writerThread?.interrupt()
        stream.socket?.let { closeQuietly(it) }
        stream.socket = null
    }

    private fun closeSession(session: SessionState, notifyFailedClient: Boolean) {
        if (notifyFailedClient) {
            session.notifyConnected(false)
        }
        for (stream in session.streams.values) {
            forceCloseSocket(stream)
        }
        session.streams.clear()
    }

    private fun teardownAllSessions() {
        for (session in sessions.values) {
            val peer = session.peerAddress
            if (peer != null && session.handshakeDone) {
                sendUdp(session, Frames.encode(Frame.Close(session.sessionId)), peer)
            }
            closeSession(session, notifyFailedClient = true)
        }
        sessions.clear()
    }

    private fun sendUdp(session: SessionState, bytes: ByteArray, target: InetSocketAddress) {
        if (relayOnly && !isRelay(target)) return
        if (isRelay(target)) {
            // Public relays throttle a client above ~128 KB/s by slowing down (not dropping): pace
            // our sends below that instead of overflowing the relay queue.
            // Keep the queue short: a long one delays everything behind it (game packets, acks,
            // voice) by seconds. KCP resends what is dropped here, at the pace the relay allows.
            if (bytes.size <= RELAY_PRIORITY_MAX_SIZE) {
                if (session.relayPriority.size >= RELAY_QUEUE_MAX) return
                session.relayPriority.addLast(target to bytes)
            } else {
                if (session.relayQueueBytes + bytes.size > RELAY_QUEUE_MAX_BYTES) return
                session.relayQueue.addLast(target to bytes)
                session.relayQueueBytes += bytes.size
            }
            flushRelay(session, System.nanoTime())
            return
        }
        try {
            val sent = channel.send(ByteBuffer.wrap(bytes), target)
            if (sent > 0) {
                session.bytesOut += sent
            }
        } catch (_: Exception) {
        }
    }

    /** Sends queued relay packets as the token bucket ([RELAY_RATE_BYTES_PER_SEC]) allows. */
    private fun flushRelay(session: SessionState, nowNs: Long) {
        if (session.relayQueue.isEmpty() && session.relayPriority.isEmpty()) return
        val elapsed = (nowNs - session.relayTokensAtNs).coerceAtLeast(0L)
        session.relayTokensAtNs = nowNs
        session.relayTokens = minOf(RELAY_BURST_BYTES.toDouble(), session.relayTokens + elapsed * RELAY_RATE_BYTES_PER_SEC / 1e9)
        while (true) {
            val queue = if (session.relayPriority.isNotEmpty()) session.relayPriority else session.relayQueue
            val next = queue.firstOrNull() ?: break
            if (session.relayTokens < next.second.size) break
            val (target, bytes) = queue.removeFirst()
            if (queue === session.relayQueue) session.relayQueueBytes -= bytes.size
            session.relayTokens -= bytes.size
            val peer = relayPeerByAddr[target] ?: continue
            if (relaySender?.invoke(peer, bytes) == true) session.bytesOut += bytes.size
        }
    }

    private fun refreshStats() {
        statsSnapshot = sessions.values.map { s ->
            val kcpSrtt = s.streams.values
                .asSequence()
                .filter { !it.closing && it.kcp.srtt > 0 }
                .map { it.kcp.srtt }
                .firstOrNull()
            val probeRttMs = if (s.bestRttNs != Long.MAX_VALUE) {
                (s.bestRttNs / 1_000_000L).toInt()
            } else {
                null
            }
            P2pSessionStats(
                sessionId = s.sessionId,
                peerName = s.peerName,
                peerAddress = s.peerAddress,
                pathKind = s.pathKind,
                rttMs = kcpSrtt ?: probeRttMs,
                bytesIn = s.bytesIn,
                bytesOut = s.bytesOut,
                connected = s.handshakeDone,
            )
        }
    }

    private fun resolveCandidates(candidates: List<Candidate>): List<ResolvedCandidate> {
        val ordered = P2pSignal.orderIpv6First(candidates)
        val out = ArrayList<ResolvedCandidate>(ordered.size)
        for (cand in ordered) {
            if (!supportsIpv6 && (cand.kind == "local6" || cand.endpoint.host.contains(':'))) {
                continue
            }
            try {
                val addr = InetAddress.getByName(cand.endpoint.host)
                if (!supportsIpv6 && addr is Inet6Address) continue
                out.add(ResolvedCandidate(cand.kind, InetSocketAddress(addr, cand.endpoint.port)))
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun matchCandidateKind(candidates: List<ResolvedCandidate>, sender: InetSocketAddress): String {
        if (isRelay(sender)) return RELAY_KIND
        for (c in candidates) {
            if (c.address.port == sender.port && c.address.address == sender.address) {
                return c.kind
            }
        }
        return when {
            sender.address.isLoopbackAddress || sender.address.isSiteLocalAddress ->
                if (sender.address is Inet6Address) "local6" else "local4"
            else -> "direct"
        }
    }

    private class ResolvedCandidate(
        val kind: String,
        val address: InetSocketAddress,
    )

    private class PunchAccumulator {
        val received = AtomicInteger(0)
        private val sent = AtomicInteger(0)
        private val pairs = ConcurrentHashMap<String, AtomicInteger>()

        fun recordSent(localKinds: List<String>, remoteKind: String) {
            sent.incrementAndGet()
            val kinds = localKinds.ifEmpty { listOf("unknown") }
            for (kind in kinds) {
                pairs.computeIfAbsent("$kind->$remoteKind") { AtomicInteger(0) }.incrementAndGet()
            }
        }

        fun snapshot(): P2pPunchStats {
            val ordered = pairs.entries
                .sortedBy { it.key }
                .associate { it.key to it.value.get() }
            return P2pPunchStats(sent.get(), received.get(), ordered)
        }
    }

    private class SessionState(
        val sessionId: Int,
        val peerName: String,
        val isClient: Boolean,
        val token: ByteArray,
        val candidates: List<ResolvedCandidate>,
        val localCandidateKinds: List<String>,
        val punch: PunchAccumulator,
        val hostStaticPrivate: PrivateKey? = null,
        val expectedClientPub: ByteArray? = null,
        val lanPort: Int = 0,
        val hostStaticPublic: PublicKey? = null,
        val clientHello: Handshake.ClientHello? = null,
        private val onConnected: ((Boolean) -> Unit)? = null,
        val createdAtMs: Long,
        var lastValidPacketMs: Long,
    ) {
        var peerAddress: InetSocketAddress? = null
        var pathConfirmed: Boolean = false
        var pathKind: String? = null
        var bestRttNs: Long = Long.MAX_VALUE
        var handshakeDone: Boolean = false
        var secureChannel: SecureChannel? = null
        var cachedWelcomePacket: ByteArray? = null

        var lastPunchSentMs: Long = 0L
        var lastHelloSentMs: Long = 0L
        var lastKeepaliveSentMs: Long = 0L
        /** Last valid packet over the path in use (detects a silent direct path). */
        var lastFromPeerMs: Long = 0L
        /** While on the relay: punch the direct candidates until this time, next window at [nextRepunchMs]. */
        var repunchUntilMs: Long = 0L
        var nextRepunchMs: Long = 0L
        /** Packets waiting for the relay pacer, and its token bucket. */
        val relayQueue = ArrayDeque<Pair<InetSocketAddress, ByteArray>>()
        /** Small packets (acknowledgements, keepalives, voice) that go ahead of bulk data. */
        val relayPriority = ArrayDeque<Pair<InetSocketAddress, ByteArray>>()
        var relayQueueBytes: Int = 0
        var relayTokens: Double = RELAY_BURST_BYTES.toDouble()
        var relayTokensAtNs: Long = System.nanoTime()
        var nextProbeCounter: Long = 1L

        var bytesIn: Long = 0L
        var bytesOut: Long = 0L

        val probeSentNanos = LinkedHashMap<Long, Long>()
        val probeCandidateKinds = LinkedHashMap<Long, String>()
        val streams = HashMap<Long, StreamState>()

        private val notified = AtomicBoolean(false)

        fun notifyConnected(ok: Boolean) {
            if (notified.compareAndSet(false, true)) {
                onConnected?.invoke(ok)
            }
        }

        fun recordProbeSent(counter: Long, nowNs: Long, kind: String) {
            probeSentNanos[counter] = nowNs
            probeCandidateKinds[counter] = kind
            if (probeSentNanos.size > MAX_TRACKED_PROBES) {
                val oldest = probeSentNanos.keys.firstOrNull()
                if (oldest != null) {
                    probeSentNanos.remove(oldest)
                    probeCandidateKinds.remove(oldest)
                }
            }
        }
    }

    private class StreamState(
        val conv: Long,
        val kcp: Kcp,
        var opened: Boolean,
    ) {
        val inboundFromTcp = LinkedBlockingQueue<ByteArray>(TCP_INBOUND_QUEUE_CAP)
        val outboundToTcp = LinkedBlockingQueue<ByteArray>()
        val inboundEofPushed = AtomicBoolean(false)
        val outboundEofPushed = AtomicBoolean(false)
        /** Bytes read from the game and not yet handed to KCP, and how many may wait there. */
        val inboundBytes = java.util.concurrent.atomic.AtomicLong(0)
        @Volatile var inboundLimit: Long = Long.MAX_VALUE
        /** The KCP send window in use (smaller while the session runs over the relay). */
        var sendWindow: Int = DEFAULT_SEND_WINDOW

        @Volatile
        var socket: Socket? = null

        @Volatile
        var socketClosed: Boolean = false

        @Volatile
        var readerThread: Thread? = null

        @Volatile
        var writerThread: Thread? = null

        // Read by the stream's reader/writer threads as well as the engine thread.
        @Volatile
        var localEofSent: Boolean = false

        @Volatile
        var remoteEofReceived: Boolean = false

        @Volatile
        var closing: Boolean = false

        @Volatile
        var closedAtMs: Long = 0L

        fun signalOutboundEof() {
            if (outboundEofPushed.compareAndSet(false, true)) {
                outboundToTcp.offer(EMPTY_BYTES)
            }
        }
    }

    private companion object {
        private const val MAX_UDP_PACKET = 2048
        private const val IO_LOOP_MS = 5L
        private const val STATS_REFRESH_MS = 100L
        private const val PUNCH_INTERVAL_MS = 25L
        private const val CLIENT_PUNCH_DURATION_MS = 70_000L
        private const val HOST_PUNCH_DURATION_MS = 20_000L
        private const val PUNCH_FAST_PHASE_MS = 3_000L
        private const val PUNCH_SLOW_INTERVAL_MS = 200L
        private const val PRE_HANDSHAKE_TIMEOUT_MS = 75_000L
        private const val HELLO_RETRY_MS = 50L
        private const val KEEPALIVE_INTERVAL_MS = 15_000L
        private const val RELAY_HOST = "relay.permalan.invalid"
        private const val RELAY_KIND = "relay"
        /** Hole punching retries while on the relay (iroh retries about every 60 s too). */
        private const val REPUNCH_INTERVAL_MS = 60_000L
        private const val REPUNCH_WINDOW_MS = 5_000L
        private const val REPUNCH_AFTER_FALLBACK_MS = 5_000L
        /** Keepalives on a direct path that has the relay as fallback, and the silence that triggers it. */
        private const val DIRECT_KEEPALIVE_WITH_RELAY_MS = 2_000L
        private const val DIRECT_SILENCE_MS = 6_500L
        /** Measured on n0's public relay: it signals RateLimited from ~128 KB/s and throttles above. */
        private const val RELAY_RATE_BYTES_PER_SEC = 100 * 1024
        private const val RELAY_BURST_BYTES = 24 * 1024
        private const val RELAY_QUEUE_MAX = 512
        // Over the relay (~100 KB/s) every buffered KB is ~10 ms of delay for whatever comes next:
        // keep game data waiting in the reader, KCP and the pacer to ~0.4 s in all.
        private const val RELAY_SEND_WINDOW = 16
        private const val RELAY_QUEUE_MAX_BYTES = 24 * 1024
        private const val RELAY_INBOUND_BYTES = 8L * 1024
        private const val RELAY_PRIORITY_MAX_SIZE = 320
        private const val DEFAULT_SEND_WINDOW = 256
        private const val DEAD_SESSION_TIMEOUT_MS = 45_000L
        private const val CONV_DROP_DELAY_MS = 10_000L
        private const val MAX_KCP_WAIT_SND = 512
        private const val TCP_INBOUND_QUEUE_CAP = 256
        private const val TCP_CHUNK_SIZE = 8192
        private const val TCP_CONNECT_TIMEOUT_MS = 3_000
        private const val MAX_TRACKED_PROBES = 128
        private val EMPTY_BYTES = ByteArray(0)
        private val OPEN_MARKER = byteArrayOf(0x01)

        /** Conversation id reserved for unreliable datagrams; streams never reach it. */
        private const val DATAGRAM_CONV = 0xFFFFFFFFL
        const val MAX_DATAGRAM_PAYLOAD = 1200

        private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

        private fun readU32LE(buf: ByteArray, offset: Int): Long =
            (buf[offset].toLong() and 0xFFL) or
                ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
                ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
                ((buf[offset + 3].toLong() and 0xFFL) shl 24)

        private fun closeQuietly(socket: Socket) {
            P2pBridgePorts.remove(socket.localPort)
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}

/** Local TCP ports of the host-side bridge sockets into the Minecraft server, to label those players as P2P. */
object P2pBridgePorts {
    private val ports = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    fun add(port: Int) { if (port > 0) ports.add(port) }
    fun remove(port: Int) { ports.remove(port) }
    fun contains(port: Int): Boolean = ports.contains(port)
}
