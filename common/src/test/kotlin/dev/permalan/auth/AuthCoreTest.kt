package dev.permalan.auth

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AuthCoreTest {
    private val iterations = 1000
    private val cloudId = "cloud-123"
    private val name = "Alex"
    private val defaultPw = "correct horse battery staple"

    private fun seed(pw: String = defaultPw, n: String = name): ByteArray =
        AuthCore.deriveSeed(pw.toCharArray(), cloudId, n, iterations)

    @Test
    fun sameInputsGiveSameSeedAndPublicKey() {
        val s1 = seed()
        val s2 = seed()
        assertArrayEquals(s1, s2)
        assertEquals(32, s1.size)
        val p1 = AuthCore.publicKey(s1)
        val p2 = AuthCore.publicKey(s2)
        assertArrayEquals(p1, p2)
        assertEquals(32, p1.size)
    }

    @Test
    fun nameIsCaseInsensitive() {
        assertArrayEquals(seed(n = "Alex"), seed(n = "alex"))
        assertArrayEquals(seed(n = "ALEX"), seed(n = "aLex"))
        assertArrayEquals(
            AuthCore.publicKey(seed(n = "Alex")),
            AuthCore.publicKey(seed(n = "alex"))
        )
    }

    @Test
    fun differentPasswordGivesDifferentKey() {
        assertFalse(seed(pw = "password one").contentEquals(seed(pw = "password two")))
        assertFalse(
            AuthCore.publicKey(seed(pw = "password one"))
                .contentEquals(AuthCore.publicKey(seed(pw = "password two")))
        )
    }

    @Test
    fun signVerifyRoundTrip() {
        val s = seed()
        val pub = AuthCore.publicKey(s)
        val msg = AuthCore.message(cloudId, name, ByteArray(32) { it.toByte() })
        val sig = AuthCore.sign(s, msg)
        assertEquals(64, sig.size)
        assertTrue(AuthCore.verify(pub, msg, sig))
    }

    @Test
    fun tamperedMessageFails() {
        val s = seed()
        val pub = AuthCore.publicKey(s)
        val msg = AuthCore.message(cloudId, name, ByteArray(32) { it.toByte() })
        val sig = AuthCore.sign(s, msg)
        val tampered = msg.copyOf()
        tampered[0] = (tampered[0].toInt() xor 1).toByte()
        assertFalse(AuthCore.verify(pub, tampered, sig))
    }

    @Test
    fun wrongKeyFails() {
        val s1 = seed()
        val s2 = seed(pw = "other password")
        val msg = "hello".toByteArray()
        val sig = AuthCore.sign(s1, msg)
        assertFalse(AuthCore.verify(AuthCore.publicKey(s2), msg, sig))
    }

    @Test
    fun garbageKeyBytesReturnFalseWithoutThrowing() {
        val s = seed()
        val msg = "hello".toByteArray()
        val sig = AuthCore.sign(s, msg)
        val keys = listOf(
            ByteArray(0),
            ByteArray(31),
            ByteArray(33),
            ByteArray(32),
            ByteArray(32) { (-1).toByte() },
            ByteArray(32) { (it * 37 + 11).toByte() }
        )
        for (key in keys) {
            assertFalse(AuthCore.verify(key, msg, sig))
        }
        assertFalse(AuthCore.verify(AuthCore.publicKey(s), msg, ByteArray(64)))
        assertFalse(AuthCore.verify(AuthCore.publicKey(s), msg, ByteArray(0)))
    }

    @Test
    fun messageFormatIsExact() {
        val nonce = byteArrayOf(1, 2, 3)
        val expected = "permalan-login-v1|cloud-123|alex|".toByteArray(Charsets.UTF_8) + nonce
        assertArrayEquals(expected, AuthCore.message(cloudId, name, nonce))
    }

    @Test
    fun rfc8032VectorOneAndConstants() {
        val s = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val expected = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        assertArrayEquals(expected, AuthCore.publicKey(s))
        assertEquals(200_000, AuthCore.ITERATIONS)
    }

    private fun hex(text: String): ByteArray =
        text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
