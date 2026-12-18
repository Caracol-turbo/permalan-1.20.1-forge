package dev.permalan.util

import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class Blake3Test {
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `hash of empty input matches the BLAKE3 vector`() {
        assertEquals(
            "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
            hex(Blake3.hash(ByteArray(0))),
        )
    }

    @Test
    fun `hash of abc matches the BLAKE3 vector`() {
        assertEquals(
            "6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85",
            hex(Blake3.hash("abc".toByteArray())),
        )
    }

    private fun officialInput(len: Int): ByteArray = ByteArray(len) { i -> (i % 251).toByte() }

    @Test
    fun `official BLAKE3 vectors for 1, 64 and 1024 byte inputs`() {
        assertEquals(
            "2d3adedff11b61f14c886e35afa036736dcd87a74d27b5c1510225d0f592e213",
            hex(Blake3.hash(officialInput(1))),
        )
        assertEquals(
            "4eed7141ea4a5cd4b788606bd23f46e212af9cacebacdc7d1f4c6dc7f2511b98",
            hex(Blake3.hash(officialInput(64))),
        )
        assertEquals(
            "42214739f095a406f3fc83deb889744ac00df831c10daa55189b5d121c855af7",
            hex(Blake3.hash(officialInput(1024))),
        )
    }

    @Test
    fun `deriveKey is deterministic, 32 bytes and domain separated`() {
        val material = "material".toByteArray()
        val first = Blake3.deriveKey("context one", material)
        val second = Blake3.deriveKey("context one", material)
        assertEquals(32, first.size)
        assertArrayEquals(first, second)
        assertFalse(first.contentEquals(Blake3.deriveKey("context two", material)))
        assertFalse(first.contentEquals(Blake3.deriveKey("context one", "other material".toByteArray())))
    }

    @Test
    fun `hash rejects input larger than one chunk`() {
        assertFailsWith<IllegalArgumentException> {
            Blake3.hash(ByteArray(Blake3.MAX_INPUT + 1))
        }
    }
}
