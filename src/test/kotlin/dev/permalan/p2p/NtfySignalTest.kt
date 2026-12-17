package dev.permalan.p2p

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NtfySignalTest {

    @AfterEach
    fun clearBaseProperty() {
        System.clearProperty("permalan.ntfy.base")
    }

    @Test
    fun `seal and open round trip`() {
        val key = ByteArray(32) { (it * 7).toByte() }
        val plain = "{\"v\":1,\"hello\":\"world\"}".toByteArray(Charsets.UTF_8)
        val sealed = NtfySignal.seal(key, plain)
        assertTrue(sealed.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        val opened = NtfySignal.open(key, sealed)
        assertNotNull(opened)
        assertContentEquals(plain, opened)
    }

    @Test
    fun `open returns null with wrong key`() {
        val key = ByteArray(32) { 1 }
        val other = ByteArray(32) { 2 }
        val sealed = NtfySignal.seal(key, "secret".toByteArray())
        assertNull(NtfySignal.open(other, sealed))
    }

    @Test
    fun `open returns null when text is tampered`() {
        val key = ByteArray(32) { 3 }
        val sealed = NtfySignal.seal(key, "secret message".toByteArray())
        val raw = Base64.getUrlDecoder().decode(sealed)
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 0x01).toByte()
        val tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        assertNull(NtfySignal.open(key, tampered))
    }

    @Test
    fun `topic is deterministic length 42 and alnum only`() {
        val key = NtfySignal.key("cloud-1", "pub-key")
        assertEquals(32, key.size)
        val first = NtfySignal.topic("cloud-1", "pub-key")
        val second = NtfySignal.topic("cloud-1", "pub-key")
        assertEquals(first, second)
        assertEquals(42, first.length)
        assertTrue(first.startsWith("pl"))
        assertTrue(first.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' })
        assertFalse(first == NtfySignal.topic("cloud-9", "pub-key"))
        assertFalse(first == NtfySignal.topic("cloud-1", "other-pub-key"))
    }

    @Test
    fun `publish and subscriber work against fake ntfy server`() {
        val stored = AtomicReference<String?>(null)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange: HttpExchange ->
            try {
                val path = exchange.requestURI.path
                when {
                    exchange.requestMethod == "POST" && path.count { it == '/' } == 1 -> {
                        stored.set(String(exchange.requestBody.readBytes(), Charsets.UTF_8))
                        exchange.sendResponseHeaders(200, -1)
                        exchange.close()
                    }
                    exchange.requestMethod == "GET" && path.endsWith("/json") -> {
                        exchange.responseHeaders.set("Content-Type", "application/x-ndjson")
                        exchange.sendResponseHeaders(200, 0)
                        val out = exchange.responseBody
                        out.write("{\"event\":\"open\"}\n".toByteArray(Charsets.UTF_8))
                        val message = stored.get() ?: "fallback-message"
                        val escaped = message.replace("\\", "\\\\").replace("\"", "\\\"")
                        out.write("{\"event\":\"message\",\"message\":\"$escaped\"}\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                        try {
                            Thread.sleep(800)
                        } catch (_: InterruptedException) {
                        }
                        exchange.close()
                    }
                    else -> {
                        exchange.sendResponseHeaders(404, -1)
                        exchange.close()
                    }
                }
            } catch (_: Exception) {
                try {
                    exchange.close()
                } catch (_: Exception) {
                }
            }
        }
        server.start()
        try {
            val port = server.address.port
            System.setProperty("permalan.ntfy.base", "http://127.0.0.1:$port")

            val topic = NtfySignal.topic("cloud-test", "host-pub-key")
            val key = NtfySignal.key("cloud-test", "host-pub-key")
            val sealed = NtfySignal.seal(key, "hello world".toByteArray(Charsets.UTF_8))
            assertTrue(NtfySignal.publish(topic, sealed))
            val received = AtomicReference<String?>(null)
            val latch = CountDownLatch(1)
            val subscriber = NtfySignal.Subscriber(topic) { text ->
                received.set(text)
                latch.countDown()
            }
            subscriber.start()
            assertTrue(latch.await(5, TimeUnit.SECONDS), "message must arrive within 5 s")
            assertEquals(sealed, received.get())
            val worker = Thread.getAllStackTraces().keys.firstOrNull { it.name == "PermaLAN-Ntfy" }
            assertNotNull(worker, "subscriber thread must be named PermaLAN-Ntfy")
            subscriber.stop()
            assertEquals("stopped", subscriber.state)
            worker.join(3000)
            assertFalse(worker.isAlive, "subscriber thread must end within 3 s of stop")
        } finally {
            server.stop(0)
            System.clearProperty("permalan.ntfy.base")
        }
    }
}
