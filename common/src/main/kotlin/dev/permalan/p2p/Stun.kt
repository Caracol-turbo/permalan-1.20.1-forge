package dev.permalan.p2p

import dev.permalan.PermaLan
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.security.SecureRandom

data class Endpoint(val host: String, val port: Int)            // IPv6 hosts without brackets
data class Candidate(val kind: String, val endpoint: Endpoint)  // "local4" | "local6" | "stun" | "upnp"
data class NatInfo(val mapped: List<Endpoint>, val hardNat: Boolean)

object Stun {
    private const val HEADER_SIZE = 20
    private const val TX_ID_SIZE = 12
    private const val BINDING_REQUEST = 0x0001
    private const val BINDING_SUCCESS_RESPONSE = 0x0101
    private const val MAGIC_COOKIE = 0x2112A442
    private const val ATTR_MAPPED_ADDRESS = 0x0001
    private const val ATTR_XOR_MAPPED_ADDRESS = 0x0020
    private const val FAMILY_IPV4 = 0x01
    private const val FAMILY_IPV6 = 0x02
    private const val MAX_PACKET_SIZE = 2048

    private val MAGIC_COOKIE_BYTES = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)
    private val rng = SecureRandom()

    fun encodeBindingRequest(txId: ByteArray): ByteArray {
        require(txId.size == TX_ID_SIZE) { "STUN transaction ID must be $TX_ID_SIZE bytes" }
        val packet = ByteArray(HEADER_SIZE)
        packet[0] = (BINDING_REQUEST ushr 8).toByte()
        packet[1] = BINDING_REQUEST.toByte()
        // Message length = 0 (bytes 2..3 already 0)
        System.arraycopy(MAGIC_COOKIE_BYTES, 0, packet, 4, 4)
        System.arraycopy(txId, 0, packet, 8, TX_ID_SIZE)
        return packet
    }

    fun decodeBindingResponse(packet: ByteArray, txId: ByteArray): Endpoint? {
        if (txId.size != TX_ID_SIZE || packet.size < HEADER_SIZE) return null

        val msgType = u16(packet, 0)
        if (msgType != BINDING_SUCCESS_RESPONSE) return null

        val msgLen = u16(packet, 2)
        val end = HEADER_SIZE + msgLen
        if (end > packet.size) return null

        for (i in 0 until 4) {
            if (packet[4 + i] != MAGIC_COOKIE_BYTES[i]) return null
        }
        for (i in 0 until TX_ID_SIZE) {
            if (packet[8 + i] != txId[i]) return null
        }

        var xorMapped: Endpoint? = null
        var mapped: Endpoint? = null
        var offset = HEADER_SIZE

        while (offset + 4 <= end) {
            val attrType = u16(packet, offset)
            val attrLen = u16(packet, offset + 2)
            val valueStart = offset + 4
            if (valueStart + attrLen > end) break

            when (attrType) {
                ATTR_XOR_MAPPED_ADDRESS -> {
                    if (xorMapped == null) {
                        xorMapped = parseAddressAttr(packet, valueStart, attrLen, xor = true, txId = txId)
                    }
                }
                ATTR_MAPPED_ADDRESS -> {
                    if (mapped == null) {
                        mapped = parseAddressAttr(packet, valueStart, attrLen, xor = false, txId = txId)
                    }
                }
            }

            val paddedLen = (attrLen + 3) and 3.inv()
            offset = valueStart + paddedLen
        }

        return xorMapped ?: mapped
    }

    fun query(channel: DatagramChannel, servers: List<Endpoint>, timeoutMillis: Long = 1500): NatInfo {
        if (servers.isEmpty() || timeoutMillis <= 0) {
            return NatInfo(emptyList(), hardNat = false)
        }

        val pending = LinkedHashMap<TxKey, Endpoint>()
        for (server in servers) {
            val txId = ByteArray(TX_ID_SIZE).also { rng.nextBytes(it) }
            val req = encodeBindingRequest(txId)
            try {
                val target = InetSocketAddress(InetAddress.getByName(server.host), server.port)
                channel.send(ByteBuffer.wrap(req), target)
                pending[TxKey(txId)] = server
            } catch (e: Exception) {
                PermaLan.LOG.warn("STUN send to {}:{} failed: {}", server.host, server.port, e.message)
            }
        }

        if (pending.isEmpty()) {
            return NatInfo(emptyList(), hardNat = false)
        }

        val results = mutableListOf<Endpoint>()
        val wasBlocking = channel.isBlocking
        var selector: Selector? = null
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val buf = ByteBuffer.allocate(MAX_PACKET_SIZE)

        try {
            channel.configureBlocking(false)
            selector = Selector.open()
            channel.register(selector, SelectionKey.OP_READ)

            while (pending.isNotEmpty()) {
                val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0) break

                selector.select(remainingMs)
                selector.selectedKeys().clear()

                while (pending.isNotEmpty()) {
                    buf.clear()
                    val sender = channel.receive(buf) ?: break
                    buf.flip()
                    val packet = ByteArray(buf.remaining())
                    buf.get(packet)

                    var matchedKey: TxKey? = null
                    var endpoint: Endpoint? = null
                    for (key in pending.keys) {
                        val decoded = decodeBindingResponse(packet, key.bytes)
                        if (decoded != null) {
                            matchedKey = key
                            endpoint = decoded
                            break
                        }
                    }

                    if (matchedKey != null && endpoint != null) {
                        val server = pending.remove(matchedKey)
                        PermaLan.LOG.debug("STUN response from {}:{} -> {}:{}", server?.host, server?.port, endpoint.host, endpoint.port)
                        results.add(endpoint)
                    } else {
                        PermaLan.LOG.debug("Ignoring non-matching UDP packet from {} during STUN query ({} bytes)", sender, packet.size)
                    }
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("STUN query failed: {}", e.message)
        } finally {
            try {
                selector?.close()
            } catch (_: Exception) {
            }
            try {
                if (channel.isOpen) {
                    channel.configureBlocking(wasBlocking)
                }
            } catch (_: Exception) {
            }
        }

        return summarizeNat(results)
    }

    internal fun summarizeNat(results: List<Endpoint>): NatInfo {
        val deduped = results.distinct()
        val hardNat = deduped.map { it.port }.distinct().size > 1
        return NatInfo(mapped = deduped, hardNat = hardNat)
    }

    private fun parseAddressAttr(
        packet: ByteArray,
        valueStart: Int,
        attrLen: Int,
        xor: Boolean,
        txId: ByteArray
    ): Endpoint? {
        if (attrLen < 8) return null
        val family = packet[valueStart + 1].toInt() and 0xFF
        val rawPort = u16(packet, valueStart + 2)
        val port = if (xor) rawPort xor (MAGIC_COOKIE ushr 16) else rawPort

        val addrLen = when (family) {
            FAMILY_IPV4 -> 4
            FAMILY_IPV6 -> 16
            else -> return null
        }
        if (attrLen < 4 + addrLen) return null

        val addrBytes = ByteArray(addrLen)
        for (i in 0 until addrLen) {
            val b = packet[valueStart + 4 + i].toInt() and 0xFF
            val mask = if (!xor) {
                0
            } else if (i < 4) {
                MAGIC_COOKIE_BYTES[i].toInt() and 0xFF
            } else {
                txId[i - 4].toInt() and 0xFF
            }
            addrBytes[i] = (b xor mask).toByte()
        }

        val host = InetAddress.getByAddress(addrBytes).hostAddress
        return Endpoint(host, port)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    private class TxKey(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun equals(other: Any?): Boolean = other is TxKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = hash
    }
}
