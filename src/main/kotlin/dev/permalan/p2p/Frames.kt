package dev.permalan.p2p

import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class FrameType(val code: Byte) {
    HELLO(0x01),
    WELCOME(0x02),
    DATA(0x03),
    PROBE(0x04),
    PROBE_ACK(0x05),
    KEEPALIVE(0x06),
    CLOSE(0x07);

    companion object {
        fun fromCode(code: Byte): FrameType? = entries.firstOrNull { it.code == code }
    }
}

sealed interface Frame {
    val type: FrameType
    val sessionId: Int

    data class Hello(
        override val sessionId: Int,
        val ephClient: ByteArray
    ) : Frame {
        override val type: FrameType = FrameType.HELLO

        init {
            require(ephClient.size == Frames.PUBLIC_KEY_SIZE) {
                "ephClient must be ${Frames.PUBLIC_KEY_SIZE} bytes, got ${ephClient.size}"
            }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is Hello && sessionId == other.sessionId && ephClient.contentEquals(other.ephClient))

        override fun hashCode(): Int = 31 * sessionId + ephClient.contentHashCode()

        override fun toString(): String = "Hello(sessionId=$sessionId, ephClient=${ephClient.size}B)"
    }

    data class Welcome(
        override val sessionId: Int,
        val ephHost: ByteArray,
        val sealedAck: ByteArray
    ) : Frame {
        override val type: FrameType = FrameType.WELCOME

        init {
            require(ephHost.size == Frames.PUBLIC_KEY_SIZE) {
                "ephHost must be ${Frames.PUBLIC_KEY_SIZE} bytes, got ${ephHost.size}"
            }
            require(sealedAck.size in Frames.AEAD_TAG_SIZE..65535) {
                "sealedAck length must be in ${Frames.AEAD_TAG_SIZE}..65535, got ${sealedAck.size}"
            }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is Welcome &&
                sessionId == other.sessionId &&
                ephHost.contentEquals(other.ephHost) &&
                sealedAck.contentEquals(other.sealedAck))

        override fun hashCode(): Int {
            var result = sessionId
            result = 31 * result + ephHost.contentHashCode()
            result = 31 * result + sealedAck.contentHashCode()
            return result
        }

        override fun toString(): String =
            "Welcome(sessionId=$sessionId, ephHost=${ephHost.size}B, sealedAck=${sealedAck.size}B)"
    }

    data class Data(
        override val sessionId: Int,
        val counter: Long,
        val payload: ByteArray
    ) : Frame {
        override val type: FrameType = FrameType.DATA

        init {
            require(counter >= 0L) { "counter must be non-negative, got $counter" }
            require(payload.size >= Frames.AEAD_TAG_SIZE) {
                "DATA payload must include ${Frames.AEAD_TAG_SIZE}-byte AEAD tag, got ${payload.size}"
            }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is Data &&
                sessionId == other.sessionId &&
                counter == other.counter &&
                payload.contentEquals(other.payload))

        override fun hashCode(): Int {
            var result = sessionId
            result = 31 * result + counter.hashCode()
            result = 31 * result + payload.contentHashCode()
            return result
        }

        override fun toString(): String =
            "Data(sessionId=$sessionId, counter=$counter, payload=${payload.size}B)"
    }

    data class Probe(
        override val sessionId: Int,
        val counter: Long,
        val mac: ByteArray
    ) : Frame {
        override val type: FrameType = FrameType.PROBE

        init {
            require(mac.size == Frames.PROBE_MAC_SIZE) {
                "mac must be ${Frames.PROBE_MAC_SIZE} bytes, got ${mac.size}"
            }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is Probe &&
                sessionId == other.sessionId &&
                counter == other.counter &&
                mac.contentEquals(other.mac))

        override fun hashCode(): Int {
            var result = sessionId
            result = 31 * result + counter.hashCode()
            result = 31 * result + mac.contentHashCode()
            return result
        }

        override fun toString(): String =
            "Probe(sessionId=$sessionId, counter=$counter, mac=${mac.size}B)"
    }

    data class ProbeAck(
        override val sessionId: Int,
        val counter: Long,
        val mac: ByteArray
    ) : Frame {
        override val type: FrameType = FrameType.PROBE_ACK

        init {
            require(mac.size == Frames.PROBE_MAC_SIZE) {
                "mac must be ${Frames.PROBE_MAC_SIZE} bytes, got ${mac.size}"
            }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is ProbeAck &&
                sessionId == other.sessionId &&
                counter == other.counter &&
                mac.contentEquals(other.mac))

        override fun hashCode(): Int {
            var result = sessionId
            result = 31 * result + counter.hashCode()
            result = 31 * result + mac.contentHashCode()
            return result
        }

        override fun toString(): String =
            "ProbeAck(sessionId=$sessionId, counter=$counter, mac=${mac.size}B)"
    }

    data class Keepalive(override val sessionId: Int) : Frame {
        override val type: FrameType = FrameType.KEEPALIVE
    }

    data class Close(override val sessionId: Int) : Frame {
        override val type: FrameType = FrameType.CLOSE
    }
}

object Frames {
    const val PUBLIC_KEY_SIZE = 32
    const val PROBE_MAC_SIZE = 16
    const val AEAD_TAG_SIZE = 16
    const val HEADER_SIZE = 1 + 4
    const val DATA_HEADER_SIZE = 1 + 4 + 8
    const val HELLO_SIZE = 1 + 4 + PUBLIC_KEY_SIZE
    const val WELCOME_MIN_SIZE = 1 + 4 + PUBLIC_KEY_SIZE + 2 + AEAD_TAG_SIZE
    const val PROBE_SIZE = 1 + 4 + 8 + PROBE_MAC_SIZE
    const val CONTROL_SIZE = 1 + 4

    fun encode(frame: Frame): ByteArray {
        return when (frame) {
            is Frame.Hello -> ByteBuffer.allocate(HELLO_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
                put(frame.type.code)
                putInt(frame.sessionId)
                put(frame.ephClient)
            }.array()

            is Frame.Welcome -> ByteBuffer.allocate(1 + 4 + PUBLIC_KEY_SIZE + 2 + frame.sealedAck.size)
                .order(ByteOrder.BIG_ENDIAN).apply {
                    put(frame.type.code)
                    putInt(frame.sessionId)
                    put(frame.ephHost)
                    putShort(frame.sealedAck.size.toShort())
                    put(frame.sealedAck)
                }.array()

            is Frame.Data -> ByteBuffer.allocate(DATA_HEADER_SIZE + frame.payload.size)
                .order(ByteOrder.BIG_ENDIAN).apply {
                    put(frame.type.code)
                    putInt(frame.sessionId)
                    putLong(frame.counter)
                    put(frame.payload)
                }.array()

            is Frame.Probe -> ByteBuffer.allocate(PROBE_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
                put(frame.type.code)
                putInt(frame.sessionId)
                putLong(frame.counter)
                put(frame.mac)
            }.array()

            is Frame.ProbeAck -> ByteBuffer.allocate(PROBE_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
                put(frame.type.code)
                putInt(frame.sessionId)
                putLong(frame.counter)
                put(frame.mac)
            }.array()

            is Frame.Keepalive -> ByteBuffer.allocate(CONTROL_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
                put(frame.type.code)
                putInt(frame.sessionId)
            }.array()

            is Frame.Close -> ByteBuffer.allocate(CONTROL_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
                put(frame.type.code)
                putInt(frame.sessionId)
            }.array()
        }
    }

    fun decode(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Frame? {
        if (offset < 0 || length < CONTROL_SIZE || offset > bytes.size - length) return null
        return try {
            val buf = ByteBuffer.wrap(bytes, offset, length).order(ByteOrder.BIG_ENDIAN)
            val type = FrameType.fromCode(buf.get()) ?: return null
            val sessionId = buf.getInt()
            when (type) {
                FrameType.HELLO -> {
                    if (length != HELLO_SIZE) return null
                    val ephClient = ByteArray(PUBLIC_KEY_SIZE)
                    buf.get(ephClient)
                    Frame.Hello(sessionId, ephClient)
                }

                FrameType.WELCOME -> {
                    if (length < WELCOME_MIN_SIZE) return null
                    val ephHost = ByteArray(PUBLIC_KEY_SIZE)
                    buf.get(ephHost)
                    val ackLen = buf.getShort().toInt() and 0xFFFF
                    if (ackLen < AEAD_TAG_SIZE || length != 1 + 4 + PUBLIC_KEY_SIZE + 2 + ackLen) return null
                    val sealedAck = ByteArray(ackLen)
                    buf.get(sealedAck)
                    Frame.Welcome(sessionId, ephHost, sealedAck)
                }

                FrameType.DATA -> {
                    if (length < DATA_HEADER_SIZE + AEAD_TAG_SIZE) return null
                    val counter = buf.getLong()
                    if (counter < 0L) return null
                    val payload = ByteArray(length - DATA_HEADER_SIZE)
                    buf.get(payload)
                    Frame.Data(sessionId, counter, payload)
                }

                FrameType.PROBE -> {
                    if (length != PROBE_SIZE) return null
                    val counter = buf.getLong()
                    val mac = ByteArray(PROBE_MAC_SIZE)
                    buf.get(mac)
                    Frame.Probe(sessionId, counter, mac)
                }

                FrameType.PROBE_ACK -> {
                    if (length != PROBE_SIZE) return null
                    val counter = buf.getLong()
                    val mac = ByteArray(PROBE_MAC_SIZE)
                    buf.get(mac)
                    Frame.ProbeAck(sessionId, counter, mac)
                }

                FrameType.KEEPALIVE -> {
                    if (length != CONTROL_SIZE) return null
                    Frame.Keepalive(sessionId)
                }

                FrameType.CLOSE -> {
                    if (length != CONTROL_SIZE) return null
                    Frame.Close(sessionId)
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
