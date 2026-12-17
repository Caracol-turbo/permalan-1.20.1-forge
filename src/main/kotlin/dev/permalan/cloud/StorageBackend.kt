package dev.permalan.cloud

data class RemoteFile(val path: String, val size: Long, val etag: String)

data class Quota(val totalBytes: Long, val usedBytes: Long) {
    val freeBytes get() = totalBytes - usedBytes
}

data class Versioned(val bytes: ByteArray, val etag: String) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Versioned) return false
        return etag == other.etag && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + etag.hashCode()
}

sealed class CasResult {
    data class Ok(val etag: String) : CasResult()
    data class Conflict(val currentEtag: String?) : CasResult()   // currentEtag null = file absent
}

interface StorageBackend {
    val id: String
    fun readSmall(path: String): Versioned?                          // null if absent

    /** expectedEtag == null means "create only if the file does not exist". */
    fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult
    fun upload(path: String, file: java.nio.file.Path, progress: (Long) -> Unit = {})   // unconditional, for immutable blobs
    fun readRange(path: String, offset: Long, length: Int): ByteArray
    fun download(path: String, target: java.nio.file.Path)
    fun list(prefix: String): List<RemoteFile>
    /** Faster listing used by tight polling loops; backends with a direct API override this. */
    fun listQuick(prefix: String): List<RemoteFile> = list(prefix)
    fun delete(path: String)                                         // no error if absent
    fun quota(): Quota

    /** Best estimate of the storage server's clock (epoch ms); local backends return System.currentTimeMillis(). */
    fun serverTimeMillis(): Long

    /** Largest single blob this backend handles well; snapshot packs are cut to this size. */
    val maxBlobBytes: Long get() = 64L shl 20

    /** How many pack uploads may run at the same time. */
    val uploadParallelism: Int get() = 1
}
