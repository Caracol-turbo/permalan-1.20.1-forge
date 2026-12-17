package dev.permalan.skins

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SkinFetcherTest {

    private lateinit var server: HttpServer
    private lateinit var base: String
    private val requests = AtomicInteger(0)

    private val slimPng: ByteArray = png(64, 64)
    private val bigBody: ByteArray = ByteArray(SkinValidator.MAX_BYTES + 1) { (it % 251).toByte() }

    private var now = 1_000_000L
    private lateinit var fetcher: SkinFetcher

    private fun png(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    private fun newFetcher(): SkinFetcher = SkinFetcher(
        mojangApi = base,
        sessionApi = base,
        clock = { now },
        textureHosts = listOf("$base/textures/"),
    )

    private fun respond(exchange: HttpExchange, status: Int, body: ByteArray, contentType: String = "application/json") {
        try {
            exchange.responseHeaders.add("Content-Type", contentType)
            if (status == 204) {
                exchange.sendResponseHeaders(status, -1)
            } else {
                exchange.sendResponseHeaders(status, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
        } finally {
            exchange.close()
        }
    }

    private fun texturesValue(skinUrl: String, model: String?): String {
        val skin = JsonObject()
        skin.addProperty("url", skinUrl)
        if (model != null) {
            val metadata = JsonObject()
            metadata.addProperty("model", model)
            skin.add("metadata", metadata)
        }
        val textures = JsonObject()
        textures.add("SKIN", skin)
        val root = JsonObject()
        root.add("textures", textures)
        return Base64.getEncoder().encodeToString(root.toString().toByteArray())
    }

    private fun profileJson(id: String, skinUrl: String, model: String?): ByteArray {
        val prop = JsonObject()
        prop.addProperty("name", "textures")
        prop.addProperty("value", texturesValue(skinUrl, model))
        val props = JsonArray()
        props.add(prop)
        val root = JsonObject()
        root.addProperty("id", id)
        root.add("properties", props)
        return root.toString().toByteArray()
    }

    private fun profile(id: String, skinUrl: String, model: String?): ByteArray =
        profileJson(id, skinUrl, model)

    @BeforeTest
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            val path = exchange.requestURI.path
            when {
                path.startsWith("/users/profiles/minecraft/") -> {
                    val name = path.removePrefix("/users/profiles/minecraft/")
                    val id = when (name) {
                        "slimuser" -> "uuid-slim"
                        "classicuser" -> "uuid-classic"
                        "biguser" -> "uuid-big"
                        "eviluser" -> "uuid-evil"
                        "rateuser" -> "uuid-rate"
                        else -> null
                    }
                    when {
                        name == "rateuser" -> respond(exchange, 429, ByteArray(0))
                        id != null -> respond(exchange, 200, """{"id":"$id"}""".toByteArray())
                        else -> respond(exchange, 404, ByteArray(0))
                    }
                }
                path == "/session/minecraft/profile/uuid-slim" ->
                    respond(exchange, 200, profile("uuid-slim", "$base/textures/slim.png", "slim"))
                path == "/session/minecraft/profile/uuid-classic" ->
                    respond(exchange, 200, profile("uuid-classic", "$base/textures/slim.png", null))
                path == "/session/minecraft/profile/uuid-big" ->
                    respond(exchange, 200, profile("uuid-big", "$base/textures/big.png", null))
                path == "/session/minecraft/profile/uuid-evil" ->
                    respond(exchange, 200, profile("uuid-evil", "https://evil.example/skin.png", null))
                path == "/textures/slim.png" -> respond(exchange, 200, slimPng, "image/png")
                path == "/textures/big.png" -> respond(exchange, 200, bigBody, "image/png")
                else -> respond(exchange, 404, ByteArray(0))
            }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
        fetcher = newFetcher()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun foundSlim() {
        val skin = fetcher.fromMojang("slimuser")
        assertEquals("slim", skin.model)
        assertContentEquals(slimPng, skin.png)
        assertEquals(SkinValidator.sha256Hex(slimPng), skin.sha256)
    }

    @Test
    fun foundWithoutModelIsClassic() {
        val skin = fetcher.fromMojang("classicuser")
        assertEquals("classic", skin.model)
        assertContentEquals(slimPng, skin.png)
    }

    @Test
    fun notFound404() {
        val error = assertFailsWith<SkinFetchException> { fetcher.fromMojang("notfound") }
        assertEquals("permalan.skin.error.not_found", error.key)
    }

    @Test
    fun rateLimited() {
        val error = assertFailsWith<SkinFetchException> { fetcher.fromMojang("rateuser") }
        assertEquals("permalan.skin.error.rate_limited", error.key)
    }

    @Test
    fun tooBigBody() {
        val error = assertFailsWith<SkinFetchException> { fetcher.fromMojang("biguser") }
        assertEquals("permalan.skin.error.too_big", error.key)
    }

    @Test
    fun textureHostOutsideAllowedPrefixIsInvalid() {
        val error = assertFailsWith<SkinFetchException> { fetcher.fromMojang("eviluser") }
        assertEquals("permalan.skin.error.invalid", error.key)
    }

    @Test
    fun cacheHitMakesNoRequests() {
        val first = fetcher.fromMojang("slimuser")
        val afterFirst = requests.get()
        // Different case hits the same lowercase cache key.
        val second = fetcher.fromMojang("SLIMUSER")
        assertEquals(afterFirst, requests.get())
        assertEquals(first.sha256, second.sha256)
        assertEquals("slim", second.model)

        // After one hour the cache entry expires and requests are made again.
        now += 60L * 60L * 1000L + 1L
        fetcher.fromMojang("slimuser")
        assertEquals(afterFirst * 2, requests.get())
    }

    @Test
    fun notFoundIsCached() {
        assertFailsWith<SkinFetchException> { fetcher.fromMojang("notfound") }
        val afterFirst = requests.get()
        assertFailsWith<SkinFetchException> { fetcher.fromMojang("NOTFOUND") }
        assertEquals(afterFirst, requests.get())
    }

    @Test
    fun fromUrlRejectsNonHttps() {
        val error = assertFailsWith<SkinFetchException> { fetcher.fromUrl("http://127.0.0.1/skin.png", "classic") }
        assertEquals("permalan.skin.error.invalid_url", error.key)
    }
}
