package dev.permalan.p2p.relay

/*
 * Client for relays speaking the iroh relay protocol (iroh-relay v2, falling back to v1), written
 * from scratch in Kotlin. Protocol-compatible with iroh-relay
 * (https://github.com/n0-computer/iroh, MIT / Apache-2.0, © n0, inc.); keepalive timings follow
 * iroh's relay actor.
 */
import dev.permalan.PermaLan
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One connection to one relay, kept alive and reconnected in the background.
 *
 * Datagrams from other peers arrive on [onDatagram] (on the client's own thread; keep the handler
 * short). [send] never blocks: when not connected, or when too many sends are queued, it drops
 * the datagram and returns false, like a UDP socket would.
 */
class RelayClient(
    /** `https://host` or `wss://host`; the path is always `/relay`. */
    val relayUrl: String,
    private val identity: RelayIdentity,
    private val onDatagram: (source: ByteArray, data: ByteArray) -> Unit,
    private val onStateChange: (State) -> Unit = {},
    private val onPeerGone: (endpointId: ByteArray) -> Unit = {},
    private val authToken: String? = null,
    private val http: HttpClient = SHARED_HTTP,
) : AutoCloseable {

    enum class State { CONNECTING, CONNECTED, RATE_LIMITED, DISCONNECTED, CLOSED }

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "PermaLAN-relay").apply { isDaemon = true }
    }
    private val random = SecureRandom()
    private val lock = Any()

    @Volatile var state: State = State.DISCONNECTED
        private set

    /** Round-trip time of the last answered ping, in milliseconds; -1 when unknown. */
    @Volatile var rttMillis: Long = -1
        private set

    private var socket: WebSocket? = null
    private var generation = 0
    private var sendChain: CompletableFuture<*> = CompletableFuture.completedFuture(null)
    private val queued = AtomicInteger()
    private var reconnectDelayMillis = MIN_BACKOFF_MILLIS
    private var pingTask: ScheduledFuture<*>? = null
    private var pingDeadline: ScheduledFuture<*>? = null
    private var pendingPing: ByteArray? = null
    private var pingSentNanos = 0L

    /** Starts connecting; reconnects on its own until [close]. */
    fun start() {
        scheduler.execute { connect() }
    }

    /** Queues [data] for the peer [destination]; false when dropped. */
    fun send(destination: ByteArray, data: ByteArray): Boolean {
        val frame = try {
            RelayFrames.datagram(destination, data)
        } catch (e: IllegalArgumentException) {
            PermaLan.LOG.warn("Relay: not sending: {}", e.message)
            return false
        }
        return sendFrame(frame)
    }

    override fun close() {
        synchronized(lock) {
            state = State.CLOSED
            generation++
            socket?.let { ws -> runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye") } }
            socket = null
        }
        onStateChange(State.CLOSED)
        scheduler.shutdownNow()
    }

    // ------------------------------------------------------------------ connection

    private fun connect() {
        val myGeneration = synchronized(lock) {
            if (state == State.CLOSED) return
            setState(State.CONNECTING)
            ++generation
        }
        val listener = Listener(myGeneration)
        val builder = http.newWebSocketBuilder()
            .subprotocols(PROTOCOL_V2, PROTOCOL_V1)
            .connectTimeout(Duration.ofMillis(CONNECT_TIMEOUT_MILLIS))
        authToken?.let { builder.header("Authorization", "Bearer $it") }
        // The socket itself is adopted in Listener.onOpen, which runs before buildAsync completes
        // and before the relay's challenge can be handled.
        builder.buildAsync(URI.create(wsUrl(relayUrl)), listener).whenComplete { _, error ->
            if (error != null) {
                PermaLan.LOG.info("Relay {}: connection failed: {}", host(), error.cause?.message ?: error.message)
                runSoon { scheduleReconnect(myGeneration) }
            }
        }
        // The relay must challenge us (or confirm a header auth) promptly.
        scheduler.schedule({ handshakeTimeout(myGeneration) }, HANDSHAKE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    }

    private fun adopt(myGeneration: Int, ws: WebSocket): Boolean = synchronized(lock) {
        if (generation != myGeneration || state == State.CLOSED) {
            runCatching { ws.abort() }
            return false
        }
        socket = ws
        sendChain = CompletableFuture.completedFuture(null)
        queued.set(0)
        true
    }

    private fun handshakeTimeout(myGeneration: Int) {
        synchronized(lock) {
            if (generation != myGeneration || state != State.CONNECTING) return
        }
        PermaLan.LOG.info("Relay {}: no handshake answer", host())
        dropConnection(myGeneration)
    }

    private fun onFrame(myGeneration: Int, bytes: ByteArray) {
        synchronized(lock) { if (generation != myGeneration) return }
        val frame = try {
            RelayFrames.parse(bytes)
        } catch (e: IllegalArgumentException) {
            PermaLan.LOG.warn("Relay {}: malformed frame: {}", host(), e.message)
            return
        }
        // Any frame proves the connection alive.
        pingDeadline?.cancel(false)
        when (frame) {
            is RelayFrame.Challenge -> {
                val signature = identity.signChallenge(frame.challenge)
                sendFrame(RelayFrames.clientAuth(identity.endpointId, signature), handshake = true)
            }
            RelayFrame.AuthConfirmed -> {
                reconnectDelayMillis = MIN_BACKOFF_MILLIS
                synchronized(lock) { setState(State.CONNECTED) }
                PermaLan.LOG.info("Relay {}: connected as {}", host(), RelayIdentity.shortId(identity.endpointId))
                schedulePings(myGeneration)
            }
            is RelayFrame.AuthDenied -> {
                PermaLan.LOG.warn("Relay {}: authentication denied: {}", host(), frame.reason)
                dropConnection(myGeneration, backoffMillis = MAX_BACKOFF_MILLIS)
            }
            is RelayFrame.Datagrams -> for (d in frame.datagrams) {
                try {
                    onDatagram(frame.source, d)
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Relay datagram handler failed: {}", e.toString())
                }
            }
            is RelayFrame.Ping -> sendFrame(RelayFrames.pong(frame.payload))
            is RelayFrame.Pong -> if (pendingPing?.contentEquals(frame.payload) == true) {
                rttMillis = (System.nanoTime() - pingSentNanos) / 1_000_000
                pendingPing = null
            }
            is RelayFrame.PeerGone -> onPeerGone(frame.endpointId)
            is RelayFrame.Restarting -> {
                PermaLan.LOG.info("Relay {}: restarting, reconnecting in {} ms", host(), frame.reconnectInMillis)
                dropConnection(myGeneration, backoffMillis = frame.reconnectInMillis.coerceIn(0, MAX_BACKOFF_MILLIS))
            }
            is RelayFrame.Status -> synchronized(lock) {
                if (frame.rateLimited) {
                    if (state != State.RATE_LIMITED) PermaLan.LOG.warn("Relay {}: rate limited", host())
                    rateLimitedAtNanos = System.nanoTime()
                    setState(State.RATE_LIMITED)
                } else if (state == State.RATE_LIMITED) {
                    setState(State.CONNECTED)
                }
            }
            is RelayFrame.Unknown -> Unit // Health (v1) and future frames
        }
    }

    @Volatile
    private var rateLimitedAtNanos = 0L

    private fun schedulePings(myGeneration: Int) {
        pingTask?.cancel(false)
        pingTask = scheduler.scheduleWithFixedDelay({
            synchronized(lock) {
                if (generation != myGeneration) return@scheduleWithFixedDelay
                // Relays say when they start throttling but not always when they stop.
                if (state == State.RATE_LIMITED &&
                    System.nanoTime() - rateLimitedAtNanos > RATE_LIMIT_CLEAR_MILLIS * 1_000_000L
                ) {
                    setState(State.CONNECTED)
                }
            }
            val payload = ByteArray(RelayFrames.PING_SIZE).also(random::nextBytes)
            pendingPing = payload
            pingSentNanos = System.nanoTime()
            sendFrame(RelayFrames.ping(payload))
            pingDeadline = scheduler.schedule({
                PermaLan.LOG.info("Relay {}: ping timed out", host())
                dropConnection(myGeneration)
            }, PING_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }, PING_INTERVAL_MILLIS, PING_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)
    }

    /** Closes the current connection (if still [myGeneration]) and reconnects later. */
    private fun dropConnection(myGeneration: Int, backoffMillis: Long? = null) {
        synchronized(lock) {
            if (generation != myGeneration || state == State.CLOSED) return
            socket?.let { runCatching { it.abort() } }
            socket = null
            if (backoffMillis != null) reconnectDelayMillis = backoffMillis
        }
        scheduleReconnect(myGeneration)
    }

    private fun scheduleReconnect(myGeneration: Int) {
        val delay = synchronized(lock) {
            if (generation != myGeneration || state == State.CLOSED) return
            setState(State.DISCONNECTED)
            generation++
            pingTask?.cancel(false)
            pingDeadline?.cancel(false)
            val d = reconnectDelayMillis
            reconnectDelayMillis = minOf(reconnectDelayMillis * 2, MAX_BACKOFF_MILLIS)
            d
        }
        if (!scheduler.isShutdown) scheduler.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
    }

    // ------------------------------------------------------------------ sending

    private fun sendFrame(frame: ByteArray, handshake: Boolean = false): Boolean {
        synchronized(lock) {
            val ws = socket ?: return false
            if (!handshake && state != State.CONNECTED && state != State.RATE_LIMITED) return false
            if (queued.get() >= MAX_QUEUED_SENDS) return false
            queued.incrementAndGet()
            // java.net.http.WebSocket allows one outstanding send: chain them.
            sendChain = sendChain
                .handle { _, _ -> null }
                .thenCompose { ws.sendBinary(ByteBuffer.wrap(frame), true) }
                .whenComplete { _, _ -> queued.decrementAndGet() }
            return true
        }
    }

    /** Runs [task] on the client's thread, unless the client is already closed. */
    private fun runSoon(task: () -> Unit) {
        if (scheduler.isShutdown) return
        try {
            scheduler.execute(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Closed meanwhile.
        }
    }

    private fun setState(next: State) {
        if (state == next) return
        state = next
        try {
            onStateChange(next)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Relay state handler failed: {}", e.toString())
        }
    }

    private fun host(): String = URI.create(wsUrl(relayUrl)).host ?: relayUrl

    private inner class Listener(private val myGeneration: Int) : WebSocket.Listener {
        private var buffer = ByteBuffer.allocate(4096)

        override fun onOpen(webSocket: WebSocket) {
            if (adopt(myGeneration, webSocket)) webSocket.request(1)
        }

        override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            if (buffer.remaining() < data.remaining()) {
                val needed = buffer.position() + data.remaining()
                if (needed > RelayFrames.MAX_FRAME_SIZE + 1024) {
                    PermaLan.LOG.warn("Relay {}: frame too large", host())
                    runSoon { dropConnection(myGeneration) }
                    return null
                }
                buffer = ByteBuffer.allocate(maxOf(needed, buffer.capacity() * 2)).put(buffer.flip())
            }
            buffer.put(data)
            if (last) {
                buffer.flip()
                val frame = ByteArray(buffer.remaining()).also { buffer.get(it) }
                buffer.clear()
                runSoon { onFrame(myGeneration, frame) }
            }
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            runSoon { dropConnection(myGeneration) }
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            if (state == State.CLOSED) return
            PermaLan.LOG.info("Relay {}: {}", host(), error.toString())
            runSoon { dropConnection(myGeneration) }
        }
    }

    companion object {
        const val PROTOCOL_V2 = "iroh-relay-v2"
        const val PROTOCOL_V1 = "iroh-relay-v1"
        const val PING_INTERVAL_MILLIS = 15_000L
        /** A throttled relay counts as healthy again after this long without a new RateLimited status. */
        const val RATE_LIMIT_CLEAR_MILLIS = 20_000L
        const val PING_TIMEOUT_MILLIS = 5_000L
        const val CONNECT_TIMEOUT_MILLIS = 10_000L
        const val HANDSHAKE_TIMEOUT_MILLIS = 10_000L
        const val MIN_BACKOFF_MILLIS = 500L
        const val MAX_BACKOFF_MILLIS = 30_000L
        const val MAX_QUEUED_SENDS = 512

        private val SHARED_HTTP: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build() }

        /** `https://host[:port][/…]` or `wss://…` → `wss://host[:port]/relay` (`http` → `ws` for tests). */
        fun wsUrl(relayUrl: String): String {
            val uri = URI.create(relayUrl.trim())
            val scheme = when (uri.scheme?.lowercase()) {
                "https", "wss", null -> "wss"
                "http", "ws" -> "ws"
                else -> throw IllegalArgumentException("Unsupported relay URL scheme: ${uri.scheme}")
            }
            val host = uri.host ?: throw IllegalArgumentException("Relay URL without a host")
            val port = if (uri.port > 0) ":${uri.port}" else ""
            return "$scheme://$host$port/relay"
        }
    }
}
