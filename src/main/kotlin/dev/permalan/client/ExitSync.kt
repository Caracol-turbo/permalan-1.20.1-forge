package dev.permalan.client

import dev.permalan.PermaLan

object ExitSync {
    const val TIMEOUT_MILLIS = 180_000L

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var doneBytes: Long = 0L
        private set

    @Volatile
    var totalBytes: Long = 0L
        private set

    @Volatile
    var finished: Boolean = false
        private set

    @Volatile
    var timedOut: Boolean = false
        private set

    @Volatile
    var quitAfterSync: Boolean = false

    @Volatile
    var startedAtMillis: Long = 0L
        private set

    @Volatile
    var lastExitError: String? = null

    fun begin() {
        doneBytes = 0L
        totalBytes = 0L
        finished = false
        timedOut = false
        startedAtMillis = System.currentTimeMillis()
        running = true
    }

    fun updateProgress(done: Long, total: Long) {
        if (running) {
            doneBytes = done
            totalBytes = total
        }
    }

    fun complete() {
        running = false
        finished = true
    }

    fun checkTimeout(now: Long = System.currentTimeMillis()): Boolean {
        if (!running) return timedOut
        if (now - startedAtMillis >= TIMEOUT_MILLIS) {
            if (!timedOut) {
                PermaLan.LOG.warn("Final cloud sync timed out after {} ms; continuing exit", TIMEOUT_MILLIS)
            }
            timedOut = true
            running = false
            finished = true
            return true
        }
        return false
    }

    fun consumeFinished() {
        finished = false
        timedOut = false
        doneBytes = 0L
        totalBytes = 0L
    }
}
