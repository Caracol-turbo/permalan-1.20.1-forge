package dev.permalan.skins

import java.security.MessageDigest

object SkinValidator {

    const val MAX_BYTES = 64 * 1024

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    /**
     * Returns null when the PNG is a valid skin (64x64 or 64x32, at most [MAX_BYTES] bytes),
     * otherwise a translation key describing the problem.
     */
    fun validate(png: ByteArray): String? {
        if (png.size > MAX_BYTES) return "permalan.skin.error.too_big"
        if (png.size < 24) return "permalan.skin.error.invalid"
        for (i in PNG_SIGNATURE.indices) {
            if (png[i] != PNG_SIGNATURE[i]) return "permalan.skin.error.invalid"
        }
        val width = readBigEndianInt(png, 16)
        val height = readBigEndianInt(png, 20)
        if (!((width == 64 && height == 64) || (width == 64 && height == 32))) {
            return "permalan.skin.error.invalid"
        }
        return null
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
