package dev.permalan.sync

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

interface BlobSource {
    fun read(ref: ItemRef): ByteArray
}

/** A blob read from a pack did not match its recorded SHA-256; [pack] names the offending pack file. */
class BlobHashMismatchException(val pack: String, message: String) : IllegalStateException(message)

class LocalPackStore(private val dir: Path) : BlobSource {
    override fun read(ref: ItemRef): ByteArray {
        val path = dir.resolve(ref.pack)
        if (ref.length == 0 && !Files.exists(path)) {
            val hash = sha256Hex(ByteArray(0))
            if (hash != ref.hash) {
                throw BlobHashMismatchException(
                    ref.pack,
                    "Blob hash mismatch for ${ref.pack}@${ref.offset}+${ref.length}: expected ${ref.hash}, got $hash",
                )
            }
            return ByteArray(0)
        }
        val bytes = ByteArray(ref.length)
        if (ref.length > 0) {
            RandomAccessFile(path.toFile(), "r").use { raf ->
                raf.seek(ref.offset)
                raf.readFully(bytes)
            }
        }
        val actual = sha256Hex(bytes)
        if (actual != ref.hash) {
            throw BlobHashMismatchException(
                ref.pack,
                "Blob hash mismatch for ${ref.pack}@${ref.offset}+${ref.length}: expected ${ref.hash}, got $actual",
            )
        }
        return bytes
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
