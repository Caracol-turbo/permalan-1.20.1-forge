package dev.permalan.client

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExitSyncTest {

    @Test
    fun `retry publishes the reason and the wait, then clears the wait for the next attempt`() {
        try {
            ExitSync.begin()
            ExitSync.beginAttempt(1, 3)
            assertEquals(1, ExitSync.snapshot().attempt)
            assertEquals(3, ExitSync.snapshot().maxAttempts)
            assertEquals(0L, ExitSync.snapshot().retryAtMillis)

            ExitSync.awaitRetry(1, 3, "disk full", 50_000L)
            val waiting = ExitSync.snapshot()
            assertEquals(1, waiting.attempt)
            assertEquals(3, waiting.maxAttempts)
            assertEquals("disk full", waiting.attemptError)
            assertEquals(50_000L, waiting.retryAtMillis)

            ExitSync.beginAttempt(2, 3)
            val retrying = ExitSync.snapshot()
            assertEquals(2, retrying.attempt)
            assertEquals(0L, retrying.retryAtMillis)
            assertEquals("disk full", retrying.attemptError)
        } finally {
            ExitSync.complete()
            ExitSync.consumeFinished()
        }
        assertEquals(1, ExitSync.snapshot().attempt)
        assertNull(ExitSync.snapshot().attemptError)
    }

    @Test
    fun `shortReason keeps the first line and caps its length`() {
        assertEquals("first line", shortReason("  first line  \nsecond line"))
        val long = "x".repeat(100)
        val cut = shortReason(long)
        assertEquals(80, cut.length)
        assertTrue(cut.endsWith("…"))
        assertEquals(60, shortReason(long, 60).length)
        assertEquals("error", shortReason(""))
    }
}
