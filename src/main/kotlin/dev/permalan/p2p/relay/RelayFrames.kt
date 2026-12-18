package dev.permalan.p2p.relay

/*
 * Wire format of the iroh relay protocol (iroh-relay v1/v2), written from scratch in Kotlin to be
 * compatible with relays run by iroh (https://github.com/n0-computer/iroh, iroh-relay 1.4.1,
 * MIT / Apache-2.0, © n0, inc.). Each frame is one binary WebSocket message whose first byte is
 * the frame type.
 */
import java.nio.ByteBuffer

/** A frame received from the relay. */
sealed class RelayFrame {
    data class Challenge(val challenge: ByteArray) : RelayFrame()
    object AuthConfirmed : RelayFrame()
    data class AuthDenied(val reason: String) : RelayFrame()
    /** One or more datagrams from [source] (a batch is already split into its segments). */
    data class Datagrams(val source: ByteArray, val datagrams: List<ByteArray>) : RelayFrame()
    data class PeerGone(val endpointId: ByteArray) : RelayFrame()
    data class Ping(val payload: ByteArray) : RelayFrame()
    data class Pong(val payload: ByteArray) : RelayFrame()
    data class Restarting(val reconnectInMillis: Long, val tryForMillis: Long) : RelayFrame()
    data class Status(val code: Int) : RelayFrame() {
        val rateLimited: Boolean get() = code == STATUS_RATE_LIMITED
    }
    data class Unknown(val type: Int) : RelayFrame()

    companion object {
        const val STATUS_HEALTHY = 0
        const val STATUS_SAME_ENDPOINT_CONNECTED = 1
        const val STATUS_RATE_LIMITED = 2
    }
}

object RelayFrames {
    const val SERVER_CHALLENGE = 0
    const val CLIENT_AUTH = 1
    const val SERVER_CONFIRMS_AUTH = 2
    const val SERVER_DENIES_AUTH = 3
    const val CLIENT_TO_RELAY_DATAGRAM = 4
    const val CLIENT_TO_RELAY_DATAGRAM_BATCH = 5
    const val RELAY_TO_CLIENT_DATAGRAM = 6
    const val RELAY_TO_CLIENT_DATAGRAM_BATCH = 7
    const val ENDPOINT_GONE = 8
    const val PING = 9
    const val PONG = 10
    const val HEALTH = 11
    const val RESTARTING = 12
    const val STATUS = 13

    const val KEY_SIZE = 32
    const val SIGNATURE_SIZE = 64
    const val CHALLENGE_SIZE = 16
    const val PING_SIZE = 8
    /** Largest frame a relay forwards (type byte included). */
    const val MAX_FRAME_SIZE = 65_536
    /** Largest datagram that fits in one frame: type + endpoint id + ECN byte. */
    const val MAX_DATAGRAM_SIZE = MAX_FRAME_SIZE - 1 - KEY_SIZE - 1

    /** The domain-separation context of the signed challenge. */
    const val CHALLENGE_CONTEXT = "iroh-relay handshake v1 challenge signature"

    /** `ClientAuth`: type, 32-byte public key, postcard length of the signature (64), signature. */
    fun clientAuth(publicKey: ByteArray, signature: ByteArray): ByteArray {
        require(publicKey.size == KEY_SIZE && signature.size == SIGNATURE_SIZE)
        return ByteBuffer.allocate(1 + KEY_SIZE + 1 + SIGNATURE_SIZE)
            .put(CLIENT_AUTH.toByte()).put(publicKey).put(SIGNATURE_SIZE.toByte()).put(signature)
            .array()
    }

    /** `ClientToRelayDatagram` to [destination], without ECN. */
    fun datagram(destination: ByteArray, payload: ByteArray): ByteArray {
        require(destination.size == KEY_SIZE)
        require(payload.size <= MAX_DATAGRAM_SIZE) { "datagram too large for the relay: ${payload.size}" }
        return ByteBuffer.allocate(1 + KEY_SIZE + 1 + payload.size)
            .put(CLIENT_TO_RELAY_DATAGRAM.toByte()).put(destination).put(0).put(payload)
            .array()
    }

    fun ping(payload: ByteArray): ByteArray = byteArrayOf(PING.toByte()) + payload

    fun pong(payload: ByteArray): ByteArray = byteArrayOf(PONG.toByte()) + payload

    /** Parses one frame; throws IllegalArgumentException on a malformed one. */
    fun parse(frame: ByteArray): RelayFrame {
        require(frame.isNotEmpty()) { "empty relay frame" }
        val type = frame[0].toInt() and 0xff
        require(type < 0x40) { "relay frame type needs a multi-byte varint: $type" }
        val body = ByteBuffer.wrap(frame, 1, frame.size - 1)
        return when (type) {
            SERVER_CHALLENGE -> RelayFrame.Challenge(take(body, CHALLENGE_SIZE))
            SERVER_CONFIRMS_AUTH -> RelayFrame.AuthConfirmed
            SERVER_DENIES_AUTH -> {
                val len = readVarint(body)
                require(len <= body.remaining()) { "truncated denial reason" }
                RelayFrame.AuthDenied(String(take(body, len.toInt()), Charsets.UTF_8))
            }
            RELAY_TO_CLIENT_DATAGRAM -> {
                val source = take(body, KEY_SIZE)
                take(body, 1) // ECN, unused
                RelayFrame.Datagrams(source, listOf(take(body, body.remaining())))
            }
            RELAY_TO_CLIENT_DATAGRAM_BATCH -> {
                val source = take(body, KEY_SIZE)
                take(body, 1)
                val segment = take(body, 2).let { ((it[0].toInt() and 0xff) shl 8) or (it[1].toInt() and 0xff) }
                require(segment > 0) { "zero segment size" }
                val all = take(body, body.remaining())
                RelayFrame.Datagrams(source, all.indices.step(segment).map { all.copyOfRange(it, minOf(it + segment, all.size)) })
            }
            ENDPOINT_GONE -> RelayFrame.PeerGone(take(body, KEY_SIZE))
            PING -> RelayFrame.Ping(take(body, PING_SIZE))
            PONG -> RelayFrame.Pong(take(body, PING_SIZE))
            RESTARTING -> {
                val reconnect = body.int.toLong() and 0xffffffffL
                val tryFor = body.int.toLong() and 0xffffffffL
                RelayFrame.Restarting(reconnect, tryFor)
            }
            STATUS -> RelayFrame.Status(take(body, 1)[0].toInt() and 0xff)
            else -> RelayFrame.Unknown(type)
        }
    }

    private fun take(buf: ByteBuffer, n: Int): ByteArray {
        require(n >= 0 && buf.remaining() >= n) { "truncated relay frame" }
        return ByteArray(n).also { buf.get(it) }
    }

    /** Postcard varint (LEB128, little-endian groups of 7 bits). */
    private fun readVarint(buf: ByteBuffer): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(buf.hasRemaining() && shift < 35) { "bad varint" }
            val b = buf.get().toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }
}
