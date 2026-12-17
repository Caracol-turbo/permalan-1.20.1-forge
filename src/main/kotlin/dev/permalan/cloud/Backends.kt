package dev.permalan.cloud

import dev.permalan.cloud.dropbox.DropboxBackend
import dev.permalan.cloud.gscript.GoogleScriptBackend
import dev.permalan.cloud.s3.S3Backend
import dev.permalan.cloud.s3.S3Config
import dev.permalan.config.CloudAccount

object Backends {
    /**
     * One backend per account for the whole game session: joining again (or hosting after joining)
     * reuses its open HTTP connections and its caches (server time, access token, file ids), which
     * saves several slow round trips on Google Apps Script.
     */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, StorageBackend>()

    fun create(account: CloudAccount): StorageBackend =
        cache.computeIfAbsent("${account.provider}\u0000${account.appKey}\u0000${account.refreshToken}") {
            when (account.provider) {
                "dropbox" -> DropboxBackend(account.appKey, account.refreshToken)
                "gscript" -> GoogleScriptBackend(account.appKey)
                "s3" -> S3Backend(S3Config.parse(account.appKey, account.refreshToken))
                else -> throw IllegalArgumentException("Unknown cloud provider: ${account.provider}")
            }
        }
}
