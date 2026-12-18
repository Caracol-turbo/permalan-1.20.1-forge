package dev.permalan.util

/*
 * BLAKE3 hash and derive_key for inputs of up to one chunk (1024 bytes), which is all the iroh
 * relay handshake needs (a 16-byte challenge and a short context string).
 *
 * Written from the BLAKE3 specification and its reference implementation
 * (https://github.com/BLAKE3-team/BLAKE3, CC0-1.0 / Apache-2.0, © the BLAKE3 authors).
 */
object Blake3 {
    private val IV = intArrayOf(
        0x6A09E667, 0xBB67AE85.toInt(), 0x3C6EF372, 0xA54FF53A.toInt(),
        0x510E527F, 0x9B05688C.toInt(), 0x1F83D9AB, 0x5BE0CD19,
    )
    private val PERMUTATION = intArrayOf(2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8)
    private const val CHUNK_START = 1
    private const val CHUNK_END = 2
    private const val ROOT = 8
    private const val DERIVE_KEY_CONTEXT = 32
    private const val DERIVE_KEY_MATERIAL = 64
    const val MAX_INPUT = 1024

    /** BLAKE3 hash (32 bytes) of [input]. */
    fun hash(input: ByteArray): ByteArray = hashChunk(IV, input, 0)

    /** BLAKE3 derive_key(context, material) with a 32-byte output. */
    fun deriveKey(context: String, material: ByteArray): ByteArray {
        val contextKey = hashChunk(IV, context.toByteArray(Charsets.UTF_8), DERIVE_KEY_CONTEXT)
        return hashChunk(words(contextKey, 8), material, DERIVE_KEY_MATERIAL)
    }

    private fun hashChunk(key: IntArray, input: ByteArray, baseFlags: Int): ByteArray {
        require(input.size <= MAX_INPUT) { "Blake3 here hashes at most one chunk ($MAX_INPUT bytes)" }
        val blocks = maxOf(1, (input.size + 63) / 64)
        var cv = key.copyOf()
        var out = IntArray(16)
        for (b in 0 until blocks) {
            val offset = b * 64
            val len = (input.size - offset).coerceIn(0, 64)
            val block = ByteArray(64)
            System.arraycopy(input, offset, block, 0, len)
            var flags = baseFlags
            if (b == 0) flags = flags or CHUNK_START
            if (b == blocks - 1) flags = flags or CHUNK_END or ROOT
            out = compress(cv, words(block, 16), len, flags)
            cv = out.copyOf(8)
        }
        val result = ByteArray(32)
        for (i in 0 until 8) for (j in 0 until 4) result[4 * i + j] = (out[i] ushr (8 * j)).toByte()
        return result
    }

    private fun compress(cv: IntArray, message: IntArray, blockLen: Int, flags: Int): IntArray {
        val s = intArrayOf(
            cv[0], cv[1], cv[2], cv[3], cv[4], cv[5], cv[6], cv[7],
            IV[0], IV[1], IV[2], IV[3], 0, 0, blockLen, flags,
        )
        var m = message
        repeat(7) {
            g(s, 0, 4, 8, 12, m[0], m[1]); g(s, 1, 5, 9, 13, m[2], m[3])
            g(s, 2, 6, 10, 14, m[4], m[5]); g(s, 3, 7, 11, 15, m[6], m[7])
            g(s, 0, 5, 10, 15, m[8], m[9]); g(s, 1, 6, 11, 12, m[10], m[11])
            g(s, 2, 7, 8, 13, m[12], m[13]); g(s, 3, 4, 9, 14, m[14], m[15])
            val current = m
            m = IntArray(16) { current[PERMUTATION[it]] }
        }
        for (i in 0 until 8) {
            s[i] = s[i] xor s[i + 8]
            s[i + 8] = s[i + 8] xor cv[i]
        }
        return s
    }

    private fun g(s: IntArray, a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
        s[a] = s[a] + s[b] + x; s[d] = Integer.rotateRight(s[d] xor s[a], 16)
        s[c] = s[c] + s[d]; s[b] = Integer.rotateRight(s[b] xor s[c], 12)
        s[a] = s[a] + s[b] + y; s[d] = Integer.rotateRight(s[d] xor s[a], 8)
        s[c] = s[c] + s[d]; s[b] = Integer.rotateRight(s[b] xor s[c], 7)
    }

    private fun words(bytes: ByteArray, count: Int): IntArray = IntArray(count) { i ->
        (bytes[4 * i].toInt() and 0xff) or
            ((bytes[4 * i + 1].toInt() and 0xff) shl 8) or
            ((bytes[4 * i + 2].toInt() and 0xff) shl 16) or
            ((bytes[4 * i + 3].toInt() and 0xff) shl 24)
    }
}
