package dev.permalan.p2p

import com.google.gson.Gson
import com.google.gson.JsonParser
import dev.permalan.lease.Transport
import dev.permalan.util.Json
import java.util.Base64

data class SignalCandidate(
    val kind: String,
    val host: String,
    val port: Int,
) {
    fun toCandidate(): Candidate = Candidate(kind, Endpoint(host, port))

    companion object {
        fun from(candidate: Candidate): SignalCandidate =
            SignalCandidate(candidate.kind, candidate.endpoint.host, candidate.endpoint.port)
    }
}

data class HostOffer(
    val v: Int = 1,
    val pub: String,
    val cands: List<SignalCandidate>,
    /** The host's home relay (iroh relay protocol), when it listens on one; older hosts omit it. */
    val relay: String? = null,
    /** The host's endpoint id on that relay (base64 of 32 bytes). */
    val rid: String? = null,
    /** UDP port of the host's Simple Voice Chat server, carried over the P2P session; null without it. */
    val voice: Int? = null,
)

data class ClientRequest(
    val v: Int = 1,
    val id: String,
    val eph: String,
    val token: String,
    val sid: Int,
    val cands: List<SignalCandidate>,
    val t: Long,
    val name: String? = null,
    /** The guest's endpoint id on the host's relay (base64), so the host can answer there; older guests omit it. */
    val rid: String? = null,
)

data class P2pFailReport(
    val kind: String = "p2pfail",
    val id: String,
    val name: String,
    val t: Long,
)

/** Cloud signaling file envelope: {"v":2,"enc":"<base64 of nonce||AES-GCM ciphertext of ClientRequest JSON>"}. */
data class EncryptedSignal(
    val v: Int = 2,
    val enc: String,
)

object P2pSignal {
    const val VERSION = 1
    const val ENCRYPTED_VERSION = 2
    const val TRANSPORT_TYPE = "p2p"
    const val MAX_SIGNAL_AGE_MS = 120_000L
    const val MAX_FAIL_REPORT_AGE_MS = 300_000L
    const val FAIL_REPORT_KIND = "p2pfail"

    private val gson: Gson = Json.compact
    private val b64Encoder = Base64.getEncoder()
    private val b64Decoder = Base64.getDecoder()

    fun encodeBase64(bytes: ByteArray): String = b64Encoder.encodeToString(bytes)

    fun decodeBase64(text: String): ByteArray? = try {
        b64Decoder.decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun requestPrefix(cloudId: String): String = "worlds/$cloudId/p2p/"

    fun requestPath(cloudId: String, clientId: String): String = "worlds/$cloudId/p2p/$clientId.json"

    fun encodeOffer(
        pubKeyRaw: ByteArray,
        candidates: List<Candidate>,
        relayUrl: String? = null,
        relayId: ByteArray? = null,
        voicePort: Int? = null,
    ): Transport {
        require(pubKeyRaw.size == Crypto.PUBLIC_KEY_SIZE) {
            "Host public key must be ${Crypto.PUBLIC_KEY_SIZE} bytes"
        }
        val rid = if (relayUrl != null && relayId != null) encodeBase64(relayId) else null
        val offer = HostOffer(
            v = VERSION,
            pub = encodeBase64(pubKeyRaw),
            cands = candidates.map { SignalCandidate.from(it) },
            relay = if (rid != null) relayUrl else null,
            rid = rid,
            voice = voicePort?.takeIf { it in 1..65535 },
        )
        return Transport(TRANSPORT_TYPE, gson.toJson(offer))
    }

    fun decodeOffer(transport: Transport): HostOffer? {
        if (transport.type != TRANSPORT_TYPE) return null
        return decodeOfferJson(transport.addr)
    }

    fun decodeOfferJson(json: String): HostOffer? {
        val parsed = try {
            gson.fromJson(json, HostOffer::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (parsed.v != VERSION) return null
        val pubBytes = decodeBase64(parsed.pub) ?: return null
        if (pubBytes.size != Crypto.PUBLIC_KEY_SIZE) return null
        val validCands = parsed.cands.orEmpty().filter(::isValidCandidate)
        // Keep the relay only when both fields are sound; otherwise behave like an older host.
        val relayOk = parsed.relay?.let { it.startsWith("https://") || it.startsWith("http://") } == true &&
            parsed.rid?.let { decodeBase64(it)?.size == dev.permalan.p2p.relay.RelayFrames.KEY_SIZE } == true
        return parsed.copy(
            cands = validCands,
            relay = if (relayOk) parsed.relay else null,
            rid = if (relayOk) parsed.rid else null,
            voice = parsed.voice?.takeIf { it in 1..65535 },
        )
    }

    fun encodeRequest(request: ClientRequest): ByteArray =
        gson.toJson(request).toByteArray(Charsets.UTF_8)

    /**
     * Encrypts a join request for the cloud signaling file with the same AES-GCM key/scheme as ntfy
     * (`NtfySignal.key(cloudId, hostPubB64)`), so the file no longer exposes candidate IP:ports.
     */
    fun encodeCloudRequest(key: ByteArray, request: ClientRequest): ByteArray {
        val sealed = SignalCrypto.seal(key, encodeRequest(request))
        return gson.toJson(EncryptedSignal(v = ENCRYPTED_VERSION, enc = sealed)).toByteArray(Charsets.UTF_8)
    }

    /**
     * Reads a cloud signaling file: the encrypted envelope (`"enc"`) opened with [key]. Plaintext
     * requests are rejected. Returns null on a wrong key or bad format.
     */
    fun decodeCloudRequest(key: ByteArray, bytes: ByteArray): ClientRequest? {
        val parsed = try {
            JsonParser.parseString(String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            return null
        }
        if (!parsed.isJsonObject) return null
        // Only encrypted requests are accepted (PermaLAN is unreleased: no plaintext legacy format).
        val encEl = parsed.asJsonObject.get("enc") ?: return null
        if (!encEl.isJsonPrimitive || !encEl.asJsonPrimitive.isString) return null
        val plain = SignalCrypto.open(key, encEl.asString) ?: return null
        return decodeRequest(plain)
    }

    fun decodeRequest(bytes: ByteArray): ClientRequest? {
        val parsed = try {
            gson.fromJson(String(bytes, Charsets.UTF_8), ClientRequest::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (parsed.v != VERSION) return null
        if (parsed.id.isBlank() || !isSafeId(parsed.id)) return null
        val ephBytes = decodeBase64(parsed.eph) ?: return null
        if (ephBytes.size != Crypto.PUBLIC_KEY_SIZE) return null
        val tokenBytes = decodeBase64(parsed.token) ?: return null
        if (tokenBytes.size != Crypto.TOKEN_SIZE) return null
        val validCands = parsed.cands.orEmpty().filter(::isValidCandidate)
        return parsed.copy(cands = validCands)
    }

    fun encodeFailReport(report: P2pFailReport): ByteArray =
        gson.toJson(report).toByteArray(Charsets.UTF_8)

    fun decodeFailReport(bytes: ByteArray): P2pFailReport? {
        val parsed = try {
            gson.fromJson(String(bytes, Charsets.UTF_8), P2pFailReport::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (parsed.kind != FAIL_REPORT_KIND) return null
        if (parsed.id.isBlank() || !isSafeId(parsed.id)) return null
        return parsed
    }

    fun orderIpv6First(candidates: List<Candidate>): List<Candidate> =
        candidates.sortedBy { c ->
            if (c.kind == "local6" || c.endpoint.host.contains(':')) 0 else 1
        }

    private fun isValidCandidate(c: SignalCandidate?): Boolean {
        if (c == null) return false
        return c.kind.isNotBlank() && c.host.isNotBlank() && c.port in 1..65535
    }

    private fun isSafeId(id: String): Boolean =
        !id.contains('/') && !id.contains('\\') && !id.contains("..")
}
