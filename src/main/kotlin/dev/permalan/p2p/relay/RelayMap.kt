package dev.permalan.p2p.relay

import dev.permalan.PermaLan
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The relays PermaLAN may use and the choice of a "home" relay (the closest one).
 *
 * By default these are the public relays run by n0 for iroh (https://www.iroh.computer). n0 offers
 * them free, without an account, for development and hobby use, rate limited and without an
 * uptime guarantee. PermaLAN uses them mainly to exchange connection details, and for game traffic
 * only when no direct path works. The list can be replaced (system property
 * `permalan.relays`, comma-separated URLs) with a self-hosted iroh-relay or a paid one; an
 * optional token (`permalan.relay.token`) is sent as `Authorization: Bearer`.
 */
object RelayMap {
    val N0_PUBLIC_RELAYS: List<String> = listOf(
        "https://euc1-1.relay.n0.iroh.link",
        "https://use1-1.relay.n0.iroh.link",
        "https://usw1-1.relay.n0.iroh.link",
        "https://aps1-1.relay.n0.iroh.link",
    )

    private const val RELAYS_PROPERTY = "permalan.relays"
    private const val TOKEN_PROPERTY = "permalan.relay.token"
    private const val PROBE_TIMEOUT_MILLIS = 3_000L

    /** A short region code for n0's relays ("euc1"), or the relay's host name for any other relay. */
    fun regionOf(relayUrl: String): String {
        val host = runCatching { URI.create(relayUrl.trim()).host }.getOrNull() ?: relayUrl
        return if (host.endsWith(".relay.n0.iroh.link")) host.substringBefore('-') else host
    }

    /** The relays to use: the configured list, or n0's public relays. Empty means "relay off". */
    fun relays(): List<String> {
        val configured = System.getProperty(RELAYS_PROPERTY) ?: return N0_PUBLIC_RELAYS
        return configured.split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "off" }
    }

    fun authToken(): String? = System.getProperty(TOKEN_PROPERTY)?.trim()?.ifEmpty { null }

    /**
     * The relay with the lowest latency to `GET <relay>/ping` (all probed at once); the first relay
     * of the list when none answers. Null when the relay is turned off.
     */
    fun pickHome(relays: List<String> = relays(), http: HttpClient = probeClient): String? {
        if (relays.isEmpty()) return null
        val probes = relays.map { url ->
            val started = System.nanoTime()
            val request = HttpRequest.newBuilder(URI.create(pingUrl(url)))
                .timeout(Duration.ofMillis(PROBE_TIMEOUT_MILLIS))
                .GET()
                .build()
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .thenApply { response -> if (response.statusCode() in 200..299) url to (System.nanoTime() - started) else null }
                .exceptionally { null }
        }
        CompletableFuture.allOf(*probes.toTypedArray()).completeOnTimeout(null, PROBE_TIMEOUT_MILLIS + 500, TimeUnit.MILLISECONDS).join()
        val best = probes.mapNotNull { it.getNow(null) }.minByOrNull { it.second }
        if (best == null) {
            PermaLan.LOG.info("No relay answered the latency probe; using {}", relays.first())
            return relays.first()
        }
        PermaLan.LOG.info("Home relay: {} ({} ms)", best.first, best.second / 1_000_000)
        return best.first
    }

    private fun pingUrl(relayUrl: String): String {
        val uri = URI.create(relayUrl.trim())
        val scheme = if (uri.scheme == "http" || uri.scheme == "ws") "http" else "https"
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://${uri.host}$port/ping"
    }

    private val probeClient: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofMillis(PROBE_TIMEOUT_MILLIS)).build()
    }
}
