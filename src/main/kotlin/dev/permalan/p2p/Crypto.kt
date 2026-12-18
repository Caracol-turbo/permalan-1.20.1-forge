package dev.permalan.p2p

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.XECPrivateKey
import java.security.interfaces.XECPublicKey
import java.security.spec.NamedParameterSpec
import java.security.spec.XECPrivateKeySpec
import java.security.spec.XECPublicKeySpec
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min

class SessionKeys(send: ByteArray, recv: ByteArray) {
    val send: ByteArray = send.copyOf()
    val recv: ByteArray = recv.copyOf()

    init {
        require(this.send.size == Crypto.KEY_SIZE) {
            "send key must be ${Crypto.KEY_SIZE} bytes, got ${this.send.size}"
        }
        require(this.recv.size == Crypto.KEY_SIZE) {
            "recv key must be ${Crypto.KEY_SIZE} bytes, got ${this.recv.size}"
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is SessionKeys &&
            MessageDigest.isEqual(send, other.send) &&
            MessageDigest.isEqual(recv, other.recv))

    override fun hashCode(): Int = 31 * send.contentHashCode() + recv.contentHashCode()

    override fun toString(): String = "SessionKeys(send=***, recv=***)"
}

object Crypto {
    const val PUBLIC_KEY_SIZE = 32
    const val PRIVATE_KEY_SIZE = 32
    const val TOKEN_SIZE = 16
    const val KEY_SIZE = 32
    const val NONCE_SIZE = 12
    const val TAG_SIZE = 16
    const val PROBE_MAC_SIZE = 16
    const val REPLAY_WINDOW_SIZE = 1024

    val HANDSHAKE_SALT: ByteArray = "permalan-p2p-v1".toByteArray(Charsets.UTF_8)
    internal val WELCOME_ACK_PLAINTEXT: ByteArray = "ok".toByteArray(Charsets.UTF_8)

    fun generateX25519KeyPair(): KeyPair =
        KeyPairGenerator.getInstance("X25519").generateKeyPair()

    fun encodePublicKey(key: PublicKey): ByteArray {
        val xec = key as? XECPublicKey
            ?: throw IllegalArgumentException("Expected XECPublicKey, got ${key.javaClass.name}")
        val u = xec.u
        require(u.signum() >= 0) { "X25519 public key coordinate cannot be negative" }
        val bigEndian = u.toByteArray()
        val out = ByteArray(PUBLIC_KEY_SIZE)
        // Strip optional leading sign byte from BigInteger and write little-endian 32 bytes.
        val start = if (bigEndian.size > PUBLIC_KEY_SIZE && bigEndian[0].toInt() == 0) 1 else 0
        val count = bigEndian.size - start
        require(count <= PUBLIC_KEY_SIZE) { "X25519 public key exceeds $PUBLIC_KEY_SIZE bytes" }
        for (i in 0 until count) {
            out[i] = bigEndian[bigEndian.size - 1 - i]
        }
        return out
    }

    fun decodePublicKey(raw: ByteArray): PublicKey {
        require(raw.size == PUBLIC_KEY_SIZE) {
            "X25519 public key must be $PUBLIC_KEY_SIZE bytes, got ${raw.size}"
        }
        val bigEndian = ByteArray(PUBLIC_KEY_SIZE) { i -> raw[PUBLIC_KEY_SIZE - 1 - i] }
        val u = BigInteger(1, bigEndian)
        return KeyFactory.getInstance("X25519")
            .generatePublic(XECPublicKeySpec(NamedParameterSpec.X25519, u))
    }

    fun encodePrivateKey(key: PrivateKey): ByteArray {
        val xec = key as? XECPrivateKey
            ?: throw IllegalArgumentException("Expected XECPrivateKey, got ${key.javaClass.name}")
        val scalar = xec.scalar.orElseThrow {
            IllegalArgumentException("XECPrivateKey does not expose raw scalar")
        }
        require(scalar.size == PRIVATE_KEY_SIZE) {
            "X25519 private key must be $PRIVATE_KEY_SIZE bytes, got ${scalar.size}"
        }
        return scalar
    }

    fun decodePrivateKey(raw: ByteArray): PrivateKey {
        require(raw.size == PRIVATE_KEY_SIZE) {
            "X25519 private key must be $PRIVATE_KEY_SIZE bytes, got ${raw.size}"
        }
        return KeyFactory.getInstance("X25519")
            .generatePrivate(XECPrivateKeySpec(NamedParameterSpec.X25519, raw))
    }

    fun x25519(privateKey: PrivateKey, publicKey: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("X25519")
        agreement.init(privateKey)
        agreement.doPhase(publicKey, true)
        return agreement.generateSecret()
    }

    fun isAllZero(bytes: ByteArray): Boolean {
        var acc = 0
        for (b in bytes) {
            acc = acc or (b.toInt() and 0xFF)
        }
        return acc == 0
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val effectiveKey = if (key.isEmpty()) ByteArray(32) else key
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(effectiveKey, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..(255 * 32)) { "HKDF length out of range: $length" }
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        if (length == 0) return ByteArray(0)

        val mac = Mac.getInstance("HmacSHA256")
        val prkSpec = SecretKeySpec(prk, "HmacSHA256")
        val okm = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var blockIndex = 1
        while (offset < length) {
            mac.init(prkSpec)
            mac.update(t)
            mac.update(info)
            mac.update(blockIndex.toByte())
            t = mac.doFinal()
            val toCopy = min(t.size, length - offset)
            System.arraycopy(t, 0, okm, offset, toCopy)
            offset += toCopy
            blockIndex++
        }
        return okm
    }

    fun probeMac(token: ByteArray, type: FrameType, sessionId: Int, counter: Long): ByteArray {
        val input = ByteBuffer.allocate(1 + 4 + 8).order(ByteOrder.BIG_ENDIAN).apply {
            put(type.code)
            putInt(sessionId)
            putLong(counter)
        }.array()
        return hmacSha256(token, input).copyOfRange(0, PROBE_MAC_SIZE)
    }

    fun verifyProbeMac(
        token: ByteArray,
        type: FrameType,
        sessionId: Int,
        counter: Long,
        mac: ByteArray
    ): Boolean {
        if (mac.size != PROBE_MAC_SIZE) return false
        val expected = probeMac(token, type, sessionId, counter)
        return MessageDigest.isEqual(expected, mac)
    }

    fun sealAead(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        require(key.size == KEY_SIZE) { "key must be $KEY_SIZE bytes, got ${key.size}" }
        require(nonce.size == NONCE_SIZE) { "nonce must be $NONCE_SIZE bytes, got ${nonce.size}" }
        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun openAead(
        key: ByteArray,
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray? {
        if (key.size != KEY_SIZE || nonce.size != NONCE_SIZE || ciphertextAndTag.size < TAG_SIZE) {
            return null
        }
        return try {
            val cipher = Cipher.getInstance("ChaCha20-Poly1305")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
            if (aad.isNotEmpty()) cipher.updateAAD(aad)
            cipher.doFinal(ciphertextAndTag)
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    internal fun dataNonce(counter: Long): ByteArray =
        ByteBuffer.allocate(NONCE_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0)
            putLong(counter)
        }.array()

    internal fun dataHeader(sessionId: Int, counter: Long): ByteArray =
        ByteBuffer.allocate(Frames.DATA_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
            put(FrameType.DATA.code)
            putInt(sessionId)
            putLong(counter)
        }.array()

    // Disjoint nonce space from SecureChannel (which always starts with 4 zero bytes)
    // so sealing WELCOME("ok") with key_h2c never reuses nonce 0 of the data channel.
    internal fun welcomeAckNonce(): ByteArray =
        ByteArray(NONCE_SIZE).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xFF.toByte()
            this[2] = 0xFF.toByte()
            this[3] = 0xFF.toByte()
        }

    internal fun welcomeAckAad(sessionId: Int, ephHost: ByteArray): ByteArray =
        ByteBuffer.allocate(1 + 4 + PUBLIC_KEY_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
            put(FrameType.WELCOME.code)
            putInt(sessionId)
            put(ephHost)
        }.array()
}

object Handshake {
    data class ClientHello(
        val sessionId: Int,
        val ephemeralKeyPair: KeyPair,
        val frame: Frame.Hello,
        val packet: ByteArray
    )

    data class HostResponse(
        val sessionId: Int,
        val keys: SessionKeys,
        val frame: Frame.Welcome,
        val packet: ByteArray
    )

    fun clientHello(
        sessionId: Int,
        ephemeralKeyPair: KeyPair = Crypto.generateX25519KeyPair()
    ): ClientHello {
        val ephBytes = Crypto.encodePublicKey(ephemeralKeyPair.public)
        val frame = Frame.Hello(sessionId, ephBytes)
        return ClientHello(
            sessionId = sessionId,
            ephemeralKeyPair = ephemeralKeyPair,
            frame = frame,
            packet = Frames.encode(frame)
        )
    }

    fun hostRespond(
        helloPacket: ByteArray,
        hostStaticPrivate: PrivateKey,
        token: ByteArray,
        expectedClientPub: ByteArray? = null,
        hostEphemeral: KeyPair = Crypto.generateX25519KeyPair()
    ): HostResponse? {
        val frame = Frames.decode(helloPacket) as? Frame.Hello ?: return null
        return hostRespond(frame, hostStaticPrivate, token, expectedClientPub, hostEphemeral)
    }

    fun hostRespond(
        hello: Frame.Hello,
        hostStaticPrivate: PrivateKey,
        token: ByteArray,
        expectedClientPub: ByteArray? = null,
        hostEphemeral: KeyPair = Crypto.generateX25519KeyPair()
    ): HostResponse? {
        if (expectedClientPub != null && !MessageDigest.isEqual(hello.ephClient, expectedClientPub)) {
            return null
        }
        val clientPub = try {
            Crypto.decodePublicKey(hello.ephClient)
        } catch (_: Exception) {
            return null
        }
        val s1 = try {
            Crypto.x25519(hostStaticPrivate, clientPub)
        } catch (_: GeneralSecurityException) {
            return null
        }
        val s2 = try {
            Crypto.x25519(hostEphemeral.private, clientPub)
        } catch (_: GeneralSecurityException) {
            return null
        }
        if (Crypto.isAllZero(s1) || Crypto.isAllZero(s2)) return null

        val ikm = s1 + s2
        val okm = Crypto.hkdfSha256(Crypto.HANDSHAKE_SALT, ikm, token, 64)
        val keyC2H = okm.copyOfRange(0, 32)
        val keyH2C = okm.copyOfRange(32, 64)

        val ephHostBytes = Crypto.encodePublicKey(hostEphemeral.public)
        val sealedAck = Crypto.sealAead(
            key = keyH2C,
            nonce = Crypto.welcomeAckNonce(),
            plaintext = Crypto.WELCOME_ACK_PLAINTEXT,
            aad = Crypto.welcomeAckAad(hello.sessionId, ephHostBytes)
        )
        val welcome = Frame.Welcome(hello.sessionId, ephHostBytes, sealedAck)
        val keys = SessionKeys(send = keyH2C, recv = keyC2H)
        return HostResponse(
            sessionId = hello.sessionId,
            keys = keys,
            frame = welcome,
            packet = Frames.encode(welcome)
        )
    }

    fun clientFinish(
        welcomePacket: ByteArray,
        expectedSessionId: Int,
        clientEphemeralPrivate: PrivateKey,
        hostStaticPublic: PublicKey,
        token: ByteArray
    ): SessionKeys? {
        val frame = Frames.decode(welcomePacket) as? Frame.Welcome ?: return null
        return clientFinish(frame, expectedSessionId, clientEphemeralPrivate, hostStaticPublic, token)
    }

    fun clientFinish(
        welcome: Frame.Welcome,
        expectedSessionId: Int,
        clientEphemeralPrivate: PrivateKey,
        hostStaticPublic: PublicKey,
        token: ByteArray
    ): SessionKeys? {
        if (welcome.sessionId != expectedSessionId) return null
        val hostEphPub = try {
            Crypto.decodePublicKey(welcome.ephHost)
        } catch (_: Exception) {
            return null
        }
        val s1 = try {
            Crypto.x25519(clientEphemeralPrivate, hostStaticPublic)
        } catch (_: GeneralSecurityException) {
            return null
        }
        val s2 = try {
            Crypto.x25519(clientEphemeralPrivate, hostEphPub)
        } catch (_: GeneralSecurityException) {
            return null
        }
        if (Crypto.isAllZero(s1) || Crypto.isAllZero(s2)) return null

        val ikm = s1 + s2
        val okm = Crypto.hkdfSha256(Crypto.HANDSHAKE_SALT, ikm, token, 64)
        val keyC2H = okm.copyOfRange(0, 32)
        val keyH2C = okm.copyOfRange(32, 64)

        val ack = Crypto.openAead(
            key = keyH2C,
            nonce = Crypto.welcomeAckNonce(),
            ciphertextAndTag = welcome.sealedAck,
            aad = Crypto.welcomeAckAad(welcome.sessionId, welcome.ephHost)
        ) ?: return null
        if (!MessageDigest.isEqual(ack, Crypto.WELCOME_ACK_PLAINTEXT)) return null

        return SessionKeys(send = keyC2H, recv = keyH2C)
    }

    fun clientFinish(
        welcome: Frame.Welcome,
        expectedSessionId: Int,
        clientEphemeralPrivate: PrivateKey,
        hostStaticPublicRaw: ByteArray,
        token: ByteArray
    ): SessionKeys? {
        val hostStaticPub = try {
            Crypto.decodePublicKey(hostStaticPublicRaw)
        } catch (_: Exception) {
            return null
        }
        return clientFinish(welcome, expectedSessionId, clientEphemeralPrivate, hostStaticPub, token)
    }
}

class SecureChannel(
    private val keys: SessionKeys,
    val sessionId: Int = 0
) {
    private val sendCounter = AtomicLong(0L)
    private val recvLock = Any()
    private var initialized = false
    private var highestCounter = -1L
    private val replayBitmap = LongArray(Crypto.REPLAY_WINDOW_SIZE / 64)

    fun seal(plain: ByteArray): ByteArray {
        val counter = nextSendCounter()
        val header = Crypto.dataHeader(sessionId, counter)
        val nonce = Crypto.dataNonce(counter)
        val ciphertextAndTag = Crypto.sealAead(keys.send, nonce, plain, header)
        return ByteArray(header.size + ciphertextAndTag.size).also { out ->
            System.arraycopy(header, 0, out, 0, header.size)
            System.arraycopy(ciphertextAndTag, 0, out, header.size, ciphertextAndTag.size)
        }
    }

    fun open(frame: ByteArray): ByteArray? = (Frames.decode(frame) as? Frame.Data)?.let(::open)

    /** Opens a data frame the caller already decoded, so the hot receive path decodes each packet once. */
    fun open(decoded: Frame.Data): ByteArray? {
        if (decoded.sessionId != sessionId) return null
        val counter = decoded.counter
        if (counter < 0L) return null

        synchronized(recvLock) {
            if (isReplayLocked(counter)) return null
            val header = Crypto.dataHeader(sessionId, counter)
            val nonce = Crypto.dataNonce(counter)
            val plain = Crypto.openAead(keys.recv, nonce, decoded.payload, header) ?: return null
            markSeenLocked(counter)
            return plain
        }
    }

    private fun nextSendCounter(): Long {
        while (true) {
            val current = sendCounter.get()
            check(current in 0L until Long.MAX_VALUE) { "SecureChannel send counter exhausted" }
            if (sendCounter.compareAndSet(current, current + 1L)) {
                return current
            }
        }
    }

    private fun isReplayLocked(counter: Long): Boolean {
        if (!initialized) return false
        if (counter > highestCounter) return false
        val diff = highestCounter - counter
        if (diff >= Crypto.REPLAY_WINDOW_SIZE.toLong()) return true
        val diffInt = diff.toInt()
        val wordIdx = diffInt ushr 6
        val bitMask = 1L shl (diffInt and 63)
        return (replayBitmap[wordIdx] and bitMask) != 0L
    }

    private fun markSeenLocked(counter: Long) {
        if (!initialized) {
            initialized = true
            highestCounter = counter
            replayBitmap.fill(0L)
            replayBitmap[0] = 1L
            return
        }
        if (counter > highestCounter) {
            val shift = counter - highestCounter
            if (shift >= Crypto.REPLAY_WINDOW_SIZE.toLong()) {
                replayBitmap.fill(0L)
            } else {
                shiftWindowLeft(shift.toInt())
            }
            highestCounter = counter
            replayBitmap[0] = replayBitmap[0] or 1L
        } else {
            val diff = (highestCounter - counter).toInt()
            val wordIdx = diff ushr 6
            replayBitmap[wordIdx] = replayBitmap[wordIdx] or (1L shl (diff and 63))
        }
    }

    private fun shiftWindowLeft(shift: Int) {
        val wordShift = shift ushr 6
        val bitShift = shift and 63
        for (i in replayBitmap.lastIndex downTo 0) {
            val srcIdx = i - wordShift
            replayBitmap[i] = when {
                srcIdx < 0 -> 0L
                bitShift == 0 -> replayBitmap[srcIdx]
                else -> {
                    val low = replayBitmap[srcIdx] shl bitShift
                    val high = if (srcIdx - 1 >= 0) replayBitmap[srcIdx - 1] ushr (64 - bitShift) else 0L
                    low or high
                }
            }
        }
    }
}
