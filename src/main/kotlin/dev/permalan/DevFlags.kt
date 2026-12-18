package dev.permalan

/**
 * Java system properties (`-Dname=value` in the launcher's JVM arguments) for testing and for
 * unusual networks. None is needed for normal play; each one is logged when it takes effect.
 *
 * - `permalan.transports=upnp,p2p`: a joining guest only tries these transport types.
 * - `permalan.host.transports=p2p`: a host only publishes these transport types.
 * - `permalan.uploadIntervalSeconds=60`: periodic world upload every N seconds (min 30),
 *   instead of the world setting (5, 10 or 15 minutes).
 * - `permalan.ntfy.base=https://ntfy.example.org`: own ntfy server for P2P signaling.
 * - `permalan.compressLooseFiles=true`: store compressible loose world files deflate-compressed
 *   (manifest formatVersion 2). Off by default: readers support it, writers only with this flag.
 */
object DevFlags {
    const val GUEST_TRANSPORTS = "permalan.transports"
    const val HOST_TRANSPORTS = "permalan.host.transports"
    const val UPLOAD_INTERVAL_SECONDS = "permalan.uploadIntervalSeconds"
    const val COMPRESS_LOOSE = "permalan.compressLooseFiles"

    /** The comma list in [property], or null when it is not set (= no restriction). */
    fun typeList(property: String): Set<String>? =
        System.getProperty(property)
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }

    /** The upload interval forced by [UPLOAD_INTERVAL_SECONDS], or null. */
    fun uploadIntervalMillis(): Long? =
        System.getProperty(UPLOAD_INTERVAL_SECONDS)?.trim()?.toLongOrNull()
            ?.coerceAtLeast(30L)
            ?.times(1000L)

    /** Loose-file compression is on by default; -Dpermalan.compressLooseFiles=false turns it off. */
    fun compressLooseFiles(): Boolean = System.getProperty(COMPRESS_LOOSE) != "false"
}
