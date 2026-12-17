package dev.permalan.p2p

import com.google.gson.JsonParser
import dev.permalan.PermaLan
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.stream.Stream
import kotlin.math.min

private const val NTFY_BASE_PROPERTY = "permalan.ntfy.base"
private const val NTFY_DEFAULT_BASE = "https://ntfy.sh"
private const val CONNECT_TIMEOUT_SECONDS = 5L
private const val PUBLISH_TIMEOUT_SECONDS = 5L
private const val THREAD_NAME = "PermaLAN-Ntfy"
private val RECONNECT_BACKOFF_SECONDS = intArrayOf(2, 5, 10, 30)
private const val STABLE_CONNECTION_NANOS = 60_000_000_000L

private val httpClient: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
    .build()

private fun sha256(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)

private fun hex(bytes: ByteArray): String {
    val chars = "0123456789abcdef"
    val out = StringBuilder(bytes.size * 2)
    for (b in bytes) {
        val v = b.toInt() and 0xff
        out.append(chars[v ushr 4])
        out.append(chars[v and 0x0f])
    }
    return out.toString()
}

private fun ntfyBase(): String =
    System.getProperty(NTFY_BASE_PROPERTY, NTFY_DEFAULT_BASE).trimEnd('/')

private fun closeQuietly(stream: Stream<String>) {
    try {
        stream.close()
    } catch (_: Exception) {
    }
}

object NtfySignal {

    fun enabled(): Boolean = ntfyBase().isNotEmpty()

    fun topic(cloudId: String, hostPubB64: String): String {
        val input = "permalan-ntfy-topic-v1|$cloudId|$hostPubB64".toByteArray(Charsets.UTF_8)
        return "pl" + hex(sha256(input)).substring(0, 40)
    }

    fun key(cloudId: String, hostPubB64: String): ByteArray =
        sha256("permalan-ntfy-key-v1|$cloudId|$hostPubB64".toByteArray(Charsets.UTF_8))

    fun seal(key: ByteArray, plain: ByteArray): String = SignalCrypto.seal(key, plain)

    fun open(key: ByteArray, text: String): ByteArray? = SignalCrypto.open(key, text)

    fun publish(topic: String, text: String): Boolean {
        return try {
            val base = ntfyBase()
            if (base.isEmpty()) return false
            val request = HttpRequest.newBuilder(URI.create("$base/$topic"))
                .timeout(Duration.ofSeconds(PUBLISH_TIMEOUT_SECONDS))
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(text, Charsets.UTF_8))
                .build()
            val response = httpClient.send(request, HttpResponse.BodyHandlers.discarding())
            response.statusCode() in 200..299
        } catch (_: Exception) {
            false
        }
    }

    class Subscriber(
        private val topic: String,
        private val onMessage: (String) -> Unit,
    ) {
        @Volatile
        private var stateValue: String = "connecting"

        val state: String
            get() = stateValue

        @Volatile
        private var stopped = false

        @Volatile
        private var future: CompletableFuture<HttpResponse<Stream<String>>>? = null

        @Volatile
        private var activeBody: Stream<String>? = null

        @Volatile
        private var worker: Thread? = null

        @Synchronized
        fun start() {
            if (worker?.isAlive == true) return
            stopped = false
            stateValue = "connecting"
            val thread = Thread(::runLoop, THREAD_NAME)
            thread.isDaemon = true
            worker = thread
            thread.start()
        }

        @Synchronized
        fun stop() {
            stopped = true
            stateValue = "stopped"
            future?.cancel(true)
            future = null
            activeBody?.let { closeQuietly(it) }
            worker?.interrupt()
        }

        private fun runLoop() {
            var backoffIndex = 0
            while (!stopped) {
                var connected = false
                var connectedAt = 0L
                var body: Stream<String>? = null
                try {
                    if (ntfyBase().isEmpty()) throw IOException("ntfy disabled")
                    val uri = URI.create("${ntfyBase()}/${topic}/json?since=60s")
                    val request = HttpRequest.newBuilder(uri)
                        .header("Accept", "application/x-ndjson")
                        .GET()
                        .build()
                    val pending = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
                    future = pending
                    if (stopped) {
                        pending.cancel(true)
                        break
                    }
                    val response = pending.get()
                    val responseBody = response.body()
                    body = responseBody
                    activeBody = responseBody
                    if (response.statusCode() !in 200..299) {
                        throw IOException("ntfy subscription failed")
                    }
                    if (stopped) break
                    connected = true
                    connectedAt = System.nanoTime()
                    stateValue = "connected"
                    PermaLan.LOG.info("P2P ntfy: subscribed")
                    val iterator = responseBody.iterator()
                    while (!stopped && iterator.hasNext()) {
                        val line = iterator.next()
                        if (stopped) break
                        deliver(line)
                    }
                } catch (_: Exception) {
                } finally {
                    activeBody = null
                    future = null
                    body?.let { closeQuietly(it) }
                }
                if (stopped) break
                val lastedNanos = if (connected) System.nanoTime() - connectedAt else 0L
                if (lastedNanos > STABLE_CONNECTION_NANOS) backoffIndex = 0
                val waitSeconds = RECONNECT_BACKOFF_SECONDS[min(backoffIndex, RECONNECT_BACKOFF_SECONDS.size - 1)]
                backoffIndex = min(backoffIndex + 1, RECONNECT_BACKOFF_SECONDS.size - 1)
                stateValue = "retrying"
                PermaLan.LOG.info("P2P ntfy: connection lost, retrying in {} s", waitSeconds)
                try {
                    Thread.sleep(waitSeconds * 1000L)
                } catch (_: InterruptedException) {
                }
            }
        }

        private fun deliver(line: String) {
            try {
                val parsed = JsonParser.parseString(line)
                if (!parsed.isJsonObject) return
                val obj = parsed.asJsonObject
                val event = obj.get("event")
                if (event == null || !event.isJsonPrimitive || !event.asJsonPrimitive.isString || event.asString != "message") return
                val message = obj.get("message")
                if (message == null || !message.isJsonPrimitive || !message.asJsonPrimitive.isString) return
                onMessage(message.asString)
            } catch (_: Exception) {
            }
        }
    }
}
