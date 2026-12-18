package dev.permalan.auth

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.EdECPublicKey
import java.security.spec.EdECPoint
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.EdECPublicKeySpec
import java.security.spec.NamedParameterSpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object AuthCore {
    const val ITERATIONS = 200_000

    private const val SEED_LEN = 32
    private const val PUB_LEN = 32
    private const val SIG_LEN = 64

    @JvmStatic
    fun deriveSeed(password: CharArray, cloudId: String, name: String): ByteArray =
        deriveSeed(password, cloudId, name, ITERATIONS)

    internal fun deriveSeed(password: CharArray, cloudId: String, name: String, iterations: Int): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        val salt = ("permalan|" + cloudId + "|" + name.lowercase()).toByteArray(Charsets.UTF_8)
        val spec = PBEKeySpec(password, salt, iterations, SEED_LEN * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    @JvmStatic
    fun publicKey(seed: ByteArray): ByteArray {
        require(seed.size == SEED_LEN) { "seed must be 32 bytes" }
        val generator = KeyPairGenerator.getInstance("Ed25519")
        generator.initialize(NamedParameterSpec.ED25519, FixedSecureRandom(seed))
        val raw = encodeRawPublicKey(generator.generateKeyPair().public)
        val probe = ByteArray(0)
        if (!verify(raw, probe, sign(seed, probe))) {
            throw IllegalStateException("Derived public key does not verify against seed")
        }
        return raw
    }

    @JvmStatic
    fun message(cloudId: String, name: String, nonce: ByteArray): ByteArray {
        val prefix = ("permalan-login-v1|" + cloudId + "|" + name.lowercase() + "|").toByteArray(Charsets.UTF_8)
        return prefix + nonce
    }

    @JvmStatic
    fun sign(seed: ByteArray, msg: ByteArray): ByteArray {
        require(seed.size == SEED_LEN) { "seed must be 32 bytes" }
        val signature = Signature.getInstance("Ed25519")
        signature.initSign(privateKey(seed))
        signature.update(msg)
        return signature.sign()
    }

    @JvmStatic
    fun verify(publicKey: ByteArray, msg: ByteArray, sig: ByteArray): Boolean {
        return try {
            if (publicKey.size != PUB_LEN || sig.size != SIG_LEN) {
                false
            } else {
                val signature = Signature.getInstance("Ed25519")
                signature.initVerify(decodeRawPublicKey(publicKey))
                signature.update(msg)
                signature.verify(sig)
            }
        } catch (t: Throwable) {
            false
        }
    }

    private fun privateKey(seed: ByteArray): PrivateKey =
        KeyFactory.getInstance("Ed25519")
            .generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, seed))

    // Raw RFC 8032 encoding: y little-endian 32 bytes, top bit of byte 31 set when x is odd.
    private fun encodeRawPublicKey(key: PublicKey): ByteArray {
        val ecKey = key as? EdECPublicKey
            ?: throw IllegalStateException("Not an EdEC public key")
        val point = ecKey.point
        val bigEndian = point.y.toByteArray()
        val y = ByteArray(PUB_LEN)
        when {
            bigEndian.size == PUB_LEN + 1 && bigEndian[0] == 0.toByte() ->
                System.arraycopy(bigEndian, 1, y, 0, PUB_LEN)
            bigEndian.size <= PUB_LEN ->
                System.arraycopy(bigEndian, 0, y, PUB_LEN - bigEndian.size, bigEndian.size)
            else -> throw IllegalStateException("Unexpected y size: " + bigEndian.size)
        }
        y.reverse()
        if (point.isXOdd) {
            y[PUB_LEN - 1] = (y[PUB_LEN - 1].toInt() or 0x80).toByte()
        }
        return y
    }

    private fun decodeRawPublicKey(raw: ByteArray): PublicKey {
        val copy = raw.copyOf()
        val xOdd = (copy[PUB_LEN - 1].toInt() and 0x80) != 0
        copy[PUB_LEN - 1] = (copy[PUB_LEN - 1].toInt() and 0x7F).toByte()
        copy.reverse()
        val y = BigInteger(1, copy)
        return KeyFactory.getInstance("Ed25519")
            .generatePublic(EdECPublicKeySpec(NamedParameterSpec.ED25519, EdECPoint(xOdd, y)))
    }

    private class FixedSecureRandom(private val seed: ByteArray) : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            val n = minOf(bytes.size, seed.size)
            System.arraycopy(seed, 0, bytes, 0, n)
            if (n < bytes.size) {
                java.util.Arrays.fill(bytes, n, bytes.size, 0.toByte())
            }
        }
    }
}
