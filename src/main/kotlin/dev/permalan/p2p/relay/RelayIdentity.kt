package dev.permalan.p2p.relay

import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * This install's Ed25519 identity on the relays: [endpointId] is the raw 32-byte public key that
 * other peers address packets to. It only names us on the relay; PermaLAN's own end-to-end
 * encryption keys stay separate.
 */
class RelayIdentity(private val keyPair: KeyPair) {
    val endpointId: ByteArray = run {
        val encoded = keyPair.public.encoded
        encoded.copyOfRange(encoded.size - RelayFrames.KEY_SIZE, encoded.size)
    }

    /** Signs the relay challenge exactly as iroh-relay expects. */
    fun signChallenge(challenge: ByteArray): ByteArray {
        val message = dev.permalan.util.Blake3.deriveKey(RelayFrames.CHALLENGE_CONTEXT, challenge)
        return Signature.getInstance("Ed25519").run {
            initSign(keyPair.private)
            update(message)
            sign()
        }
    }

    override fun toString(): String = "RelayIdentity(${shortId(endpointId)})"

    companion object {
        fun generate(): RelayIdentity = RelayIdentity(KeyPairGenerator.getInstance("Ed25519").generateKeyPair())

        /** Loads the identity from [file], or creates and saves a new one there. */
        fun loadOrCreate(file: Path): RelayIdentity {
            try {
                if (Files.isRegularFile(file)) {
                    val lines = Files.readAllLines(file)
                    val decoder = java.util.Base64.getDecoder()
                    val factory = KeyFactory.getInstance("Ed25519")
                    val private = factory.generatePrivate(PKCS8EncodedKeySpec(decoder.decode(lines[0].trim())))
                    val public = factory.generatePublic(X509EncodedKeySpec(decoder.decode(lines[1].trim())))
                    return RelayIdentity(KeyPair(public, private))
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Relay identity in {} is unreadable ({}); creating a new one", file, e.javaClass.simpleName)
            }
            val fresh = generate()
            val encoder = java.util.Base64.getEncoder()
            val text = encoder.encodeToString(fresh.keyPair.private.encoded) + "\n" +
                encoder.encodeToString(fresh.keyPair.public.encoded) + "\n"
            AtomicFiles.writeAtomic(file, text.toByteArray(Charsets.US_ASCII))
            restrictToOwner(file)
            return fresh
        }

        /** First 8 hex digits of an endpoint id, for logs. */
        fun shortId(id: ByteArray): String = id.take(4).joinToString("") { "%02x".format(it) }

        private fun restrictToOwner(file: Path) {
            try {
                val view = Files.getFileAttributeView(file, java.nio.file.attribute.PosixFileAttributeView::class.java)
                view?.setPermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
            } catch (_: Exception) {
                // Windows: the config folder is already per-user.
            }
        }
    }
}
