package dev.permalan.p2p.relay

/**
 * PermaLAN's own messages sent through a relay, as opposed to session traffic. A signaling message
 * is `0x50 'P'`, a kind byte, then the text already sealed with the world's signaling key (the
 * same sealed text ntfy carries), so the relay never sees candidates or keys in the clear.
 */
object RelaySignal {
    private const val MAGIC: Byte = 0x50
    const val KIND_SIGNAL: Byte = 0x01

    fun encode(kind: Byte, sealedText: String): ByteArray =
        byteArrayOf(MAGIC, kind) + sealedText.toByteArray(Charsets.UTF_8)

    /** The sealed text of a [kind] message; null when [data] is something else. */
    fun decode(data: ByteArray, kind: Byte = KIND_SIGNAL): String? {
        if (data.size < 3 || data[0] != MAGIC || data[1] != kind) return null
        return String(data, 2, data.size - 2, Charsets.UTF_8)
    }
}
