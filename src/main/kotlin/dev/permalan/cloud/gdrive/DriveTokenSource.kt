package dev.permalan.cloud.gdrive

/** Cached access token for one refresh token; refreshes 60 s before expiry; thread-safe. */
class DriveTokenSource(
    private val refreshToken: String,
    private val broker: DriveBroker = DriveBroker(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val lock = Any()
    private var cachedToken: String? = null
    private var refreshAtMillis: Long = Long.MIN_VALUE

    /** Last broker failure kind seen by accessToken(), or null after a success. */
    @Volatile
    var lastFailure: DriveFailure? = null
        private set

    /**
     * Returns a valid access token, refreshing through the broker when the cached one is missing or
     * within 60 s of expiry, or when [forceRefresh] is set.
     *
     * @throws DriveAuthException when the broker cannot provide a token (failure kind in [lastFailure]).
     */
    fun accessToken(forceRefresh: Boolean = false): String {
        synchronized(lock) {
            val now = clock()
            val cached = cachedToken
            if (!forceRefresh && cached != null && now < refreshAtMillis) return cached
            return try {
                val fresh = broker.refresh(refreshToken)
                cachedToken = fresh.accessToken
                refreshAtMillis = refreshAt(now, fresh.expiresInSeconds)
                lastFailure = null
                fresh.accessToken
            } catch (e: DriveAuthException) {
                lastFailure = e.failure
                throw e
            }
        }
    }

    private fun refreshAt(now: Long, expiresInSeconds: Long): Long {
        val seconds = expiresInSeconds.coerceAtLeast(0L)
        if (seconds > (Long.MAX_VALUE - now) / 1000L) return Long.MAX_VALUE
        return now + seconds * 1000L - REFRESH_MARGIN_MILLIS
    }

    /** Never prints the refresh token. */
    override fun toString(): String =
        "DriveTokenSource(refreshToken=${if (refreshToken.isEmpty()) "empty" else "***"})"

    private companion object {
        const val REFRESH_MARGIN_MILLIS = 60_000L
    }
}
