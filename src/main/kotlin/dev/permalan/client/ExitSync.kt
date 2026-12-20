package dev.permalan.client

import dev.permalan.PermaLan
import java.util.concurrent.atomic.AtomicReference

object ExitSync {
    const val TIMEOUT_MILLIS = 180_000L

    /** One consistent view of the final-sync state; replaced as a whole, never mutated. */
    data class State(
        val running: Boolean = false,
        val doneBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val finished: Boolean = false,
        val timedOut: Boolean = false,
        val quitAfterSync: Boolean = false,
        val startedAtMillis: Long = 0L,
        val lastExitError: String? = null,
        val attempt: Int = 1,
        val maxAttempts: Int = 1,
        val retryAtMillis: Long = 0L,
        val attemptError: String? = null,
    )

    private val state = AtomicReference(State())

    /** Read once and use the fields of the returned value, so they all come from the same moment. */
    fun snapshot(): State = state.get()

    val running: Boolean get() = state.get().running
    val doneBytes: Long get() = state.get().doneBytes
    val totalBytes: Long get() = state.get().totalBytes
    val finished: Boolean get() = state.get().finished
    val timedOut: Boolean get() = state.get().timedOut
    val startedAtMillis: Long get() = state.get().startedAtMillis

    var quitAfterSync: Boolean
        get() = state.get().quitAfterSync
        set(value) {
            state.updateAndGet { it.copy(quitAfterSync = value) }
        }

    var lastExitError: String?
        get() = state.get().lastExitError
        set(value) {
            state.updateAndGet { it.copy(lastExitError = value) }
        }

    /** Clears [quitAfterSync] and returns the value it had. */
    fun takeQuitAfterSync(): Boolean = state.getAndUpdate { it.copy(quitAfterSync = false) }.quitAfterSync

    fun begin() {
        val now = System.currentTimeMillis()
        state.updateAndGet {
            it.copy(
                doneBytes = 0L,
                totalBytes = 0L,
                finished = false,
                timedOut = false,
                startedAtMillis = now,
                running = true,
                attempt = 1,
                maxAttempts = 1,
                retryAtMillis = 0L,
                attemptError = null,
            )
        }
    }

    /** An exit-sync attempt starts now: records its 1-based number and clears any pending retry wait. */
    fun beginAttempt(attempt: Int, maxAttempts: Int) {
        state.updateAndGet {
            if (it.running) it.copy(attempt = attempt, maxAttempts = maxAttempts, retryAtMillis = 0L) else it
        }
    }

    /** An attempt failed and a retry follows at [retryAtMillis]; keeps the short [error] as the reason. */
    fun awaitRetry(attempt: Int, maxAttempts: Int, error: String, retryAtMillis: Long) {
        state.updateAndGet {
            if (it.running) {
                it.copy(attempt = attempt, maxAttempts = maxAttempts, attemptError = error, retryAtMillis = retryAtMillis)
            } else {
                it
            }
        }
    }

    fun updateProgress(done: Long, total: Long) {
        state.updateAndGet { if (it.running) it.copy(doneBytes = done, totalBytes = total) else it }
    }

    fun complete() {
        state.updateAndGet { it.copy(running = false, finished = true) }
    }

    fun checkTimeout(now: Long = System.currentTimeMillis()): Boolean {
        while (true) {
            val current = state.get()
            if (!current.running) return current.timedOut
            if (now - current.startedAtMillis < TIMEOUT_MILLIS) return false
            val next = current.copy(timedOut = true, running = false, finished = true)
            if (state.compareAndSet(current, next)) {
                if (!current.timedOut) {
                    PermaLan.LOG.warn("Final cloud sync timed out after {} ms; continuing exit", TIMEOUT_MILLIS)
                }
                return true
            }
        }
    }

    fun consumeFinished() {
        state.updateAndGet {
            it.copy(
                finished = false,
                timedOut = false,
                doneBytes = 0L,
                totalBytes = 0L,
                attempt = 1,
                maxAttempts = 1,
                retryAtMillis = 0L,
                attemptError = null,
            )
        }
    }
}

/** First line of [msg], trimmed and shortened to at most [maxChars] characters with a trailing "…". */
internal fun shortReason(msg: String?, maxChars: Int = 80): String {
    val first = msg.orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "error"
    if (maxChars <= 1) return "…"
    return if (first.length <= maxChars) first else first.take(maxChars - 1).trimEnd() + "…"
}
