package dev.permalan.client.setup

import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DropboxConnectorTest {

    @Test
    fun isPlausibleAppKeyValidation() {
        assertTrue(DropboxConnector.isPlausibleAppKey("abcdefghij"))
        assertTrue(DropboxConnector.isPlausibleAppKey("  abc1234567890xy  "))
        assertTrue(DropboxConnector.isPlausibleAppKey("01234567890123456789"))

        assertFalse(DropboxConnector.isPlausibleAppKey(""))
        assertFalse(DropboxConnector.isPlausibleAppKey("short9"))
        assertFalse(DropboxConnector.isPlausibleAppKey("UPPERCASE123456"))
        assertFalse(DropboxConnector.isPlausibleAppKey("bad-key-with-dash"))
        assertFalse(DropboxConnector.isPlausibleAppKey("bad key spaces12"))
        assertFalse(DropboxConnector.isPlausibleAppKey("a".repeat(21)))
    }

    @Test
    fun connectWithBadKeyFailsImmediately() {
        var browserOpened = false
        val connector = DropboxConnector(openBrowser = { browserOpened = true })
        val result = connector.connect("BAD KEY!").get(5, TimeUnit.SECONDS)
        val failed = assertIs<ConnectResult.Failed>(result)
        assertEquals("permalan.setup.error.bad_key", failed.reasonKey)
        assertFalse(browserOpened)
    }

    @Test
    fun connectAndCancelCompletesWithCancelled() {
        val freePort = ServerSocket(0).use { it.localPort }
        val browserOpened = CountDownLatch(1)
        val connector = DropboxConnector(
            openBrowser = { browserOpened.countDown() },
            port = freePort,
            timeoutMillis = 30_000,
        )

        val future = connector.connect("abcdefghij12345")
        assertTrue(browserOpened.await(3, TimeUnit.SECONDS), "openBrowser should be called")
        connector.cancel()

        val result = future.get(5, TimeUnit.SECONDS)
        val failed = assertIs<ConnectResult.Failed>(result)
        assertEquals("permalan.setup.error.cancelled", failed.reasonKey)
    }
}
