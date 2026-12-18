package dev.permalan.util

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** SHA-256 and lowercase hex, shared by the sync, cloud, skin and world code. */
object Hashing {
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Lowercase hex SHA-256, 64 characters. */
    fun sha256Hex(bytes: ByteArray): String = sha256(bytes).toHex()

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

/** Lowercase hex, two digits per byte (same output as `"%02x".format(b)` per byte, without the formatter). */
fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = HEX_DIGITS[v ushr 4]
        out[i * 2 + 1] = HEX_DIGITS[v and 0xF]
    }
    return String(out)
}
