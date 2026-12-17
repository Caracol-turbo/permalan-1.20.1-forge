package dev.permalan.p2p

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-GCM sealing shared by the ntfy channel and the encrypted cloud signaling file.
 * Payload = nonce (12 bytes) || ciphertext+tag, encoded as URL-safe base64 without padding.
 */
internal object SignalCrypto {
    private const val NONCE_SIZE = 12
    private const val TAG_BITS = 128
    private const val TAG_BYTES = TAG_BITS / 8

    private val secureRandom = SecureRandom()
    private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
    private val b64Decoder = Base64.getUrlDecoder()

    fun seal(key: ByteArray, plain: ByteArray): String {
        require(key.size == 32) { "signal key must be 32 bytes" }
        val nonce = ByteArray(NONCE_SIZE)
        secureRandom.nextBytes(nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        val ciphertext = cipher.doFinal(plain)
        val payload = ByteArray(NONCE_SIZE + ciphertext.size)
        System.arraycopy(nonce, 0, payload, 0, NONCE_SIZE)
        System.arraycopy(ciphertext, 0, payload, NONCE_SIZE, ciphertext.size)
        return b64Encoder.encodeToString(payload)
    }

    fun open(key: ByteArray, text: String): ByteArray? {
        return try {
            if (key.size != 32) return null
            val payload = b64Decoder.decode(text)
            if (payload.size < NONCE_SIZE + TAG_BYTES) return null
            val nonce = payload.copyOfRange(0, NONCE_SIZE)
            val ciphertext = payload.copyOfRange(NONCE_SIZE, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            null
        }
    }
}
