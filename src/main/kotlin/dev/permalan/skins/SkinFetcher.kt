package dev.permalan.skins

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class FetchedSkin(val png: ByteArray, val model: String, val sha256: String)

class SkinFetchException(val key: String) : Exception(key)

class SkinFetcher(
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build(),
    private val mojangApi: String = "https://api.mojang.com",
    private val sessionApi: String = "https://sessionserver.mojang.com",
    private val clock: () -> Long = System::currentTimeMillis,
    private val textureHosts: List<String> = listOf(
        "http://textures.minecraft.net/",
        "https://textures.minecraft.net/",
    ),
) {

    private data class Cached(val at: Long, val skin: FetchedSkin?)

    private val cache = ConcurrentHashMap<String, Cached>()

    fun fromMojang(name: String): FetchedSkin {
        val key = name.lowercase(Locale.ROOT)
        val now = clock()
        val cached = cache[key]
        if (cached != null && now >= cached.at && now - cached.at < CACHE_MILLIS) {
            return cached.skin ?: throw SkinFetchException(ERROR_NOT_FOUND)
        }
        val skin = lookupMojang(name)
        cache[key] = Cached(now, skin)
        return skin ?: throw SkinFetchException(ERROR_NOT_FOUND)
    }

    fun fromUrl(url: String, model: String): FetchedSkin {
        if (!url.startsWith("https://")) throw SkinFetchException(ERROR_INVALID_URL)
        val normalizedModel = if (model == "slim") "slim" else "classic"
        return download(url, normalizedModel, ERROR_INVALID_URL)
    }

    private fun lookupMojang(name: String): FetchedSkin? {
        val encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20")
        val profileReq = HttpRequest.newBuilder(URI.create("${mojangApi.trimEnd('/')}/users/profiles/minecraft/$encoded"))
            .timeout(REQUEST_TIMEOUT)
            .GET()
            .build()
        val profile = getJson(profileReq) ?: return null
        val id = profile.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return null

        val sessionReq = HttpRequest.newBuilder(
            URI.create("${sessionApi.trimEnd('/')}/session/minecraft/profile/$id"),
        )
            .timeout(REQUEST_TIMEOUT)
            .GET()
            .build()
        val session = getJson(sessionReq) ?: return null

        val texturesValue = session.get("properties")
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?.firstOrNull { el ->
                el.isJsonObject && el.asJsonObject.get("name")?.takeIf { it.isJsonPrimitive }?.asString == "textures"
            }
            ?.asJsonObject
            ?.get("value")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?: return null

        val texturesJson = try {
            JsonParser.parseString(String(Base64.getDecoder().decode(texturesValue), StandardCharsets.UTF_8)).asJsonObject
        } catch (e: RuntimeException) {
            throw SkinFetchException(ERROR_NETWORK)
        }
        val skinObj = texturesJson.get("textures")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("SKIN")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return null
        val url = skinObj.get("url")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val model = skinObj.get("metadata")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("model")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it == "slim" }
            ?: "classic"

        if (textureHosts.none { url.startsWith(it) }) throw SkinFetchException(ERROR_INVALID)
        return download(url, model, ERROR_INVALID)
    }

    private fun getJson(request: HttpRequest): com.google.gson.JsonObject? {
        val response = send(request)
        val status = response.statusCode()
        if (status == 404 || status == 204) {
            closeQuietly(response)
            return null
        }
        if (status == 429) {
            closeQuietly(response)
            throw SkinFetchException(ERROR_RATE_LIMITED)
        }
        val bytes = response.body().use { readBody(it, MAX_JSON_BYTES, ERROR_NETWORK) }
        if (status != 200) throw SkinFetchException(ERROR_NETWORK)
        return try {
            JsonParser.parseString(String(bytes, StandardCharsets.UTF_8)).asJsonObject
        } catch (e: RuntimeException) {
            throw SkinFetchException(ERROR_NETWORK)
        }
    }

    private fun download(url: String, model: String, invalidKey: String): FetchedSkin {
        val uri = try {
            URI.create(url)
        } catch (e: IllegalArgumentException) {
            throw SkinFetchException(invalidKey)
        }
        val request = try {
            HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).GET().build()
        } catch (e: IllegalArgumentException) {
            throw SkinFetchException(invalidKey)
        }
        val response = send(request)
        response.body().use { input ->
            if (response.statusCode() != 200) throw SkinFetchException(ERROR_NETWORK)
            val bytes = readBody(input, SkinValidator.MAX_BYTES, ERROR_TOO_BIG)
            SkinValidator.validate(bytes)?.let { throw SkinFetchException(it) }
            return FetchedSkin(bytes, model, SkinValidator.sha256Hex(bytes))
        }
    }

    private fun send(request: HttpRequest): HttpResponse<InputStream> {
        return try {
            http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (e: HttpTimeoutException) {
            throw SkinFetchException(ERROR_TIMEOUT)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw SkinFetchException(ERROR_NETWORK)
        } catch (e: IOException) {
            throw SkinFetchException(ERROR_NETWORK)
        }
    }

    private fun readBody(input: InputStream, max: Int, overflowKey: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > max) throw SkinFetchException(overflowKey)
            }
        } catch (e: SocketTimeoutException) {
            throw SkinFetchException(ERROR_TIMEOUT)
        } catch (e: IOException) {
            throw SkinFetchException(ERROR_NETWORK)
        }
        return out.toByteArray()
    }

    private fun closeQuietly(response: HttpResponse<InputStream>) {
        try {
            response.body().close()
        } catch (_: IOException) {
        }
    }

    companion object {
        private val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(5)
        private const val CACHE_MILLIS = 60L * 60L * 1000L
        private const val MAX_JSON_BYTES = 1024 * 1024

        private const val ERROR_TOO_BIG = "permalan.skin.error.too_big"
        private const val ERROR_INVALID = "permalan.skin.error.invalid"
        private const val ERROR_INVALID_URL = "permalan.skin.error.invalid_url"
        private const val ERROR_NOT_FOUND = "permalan.skin.error.not_found"
        private const val ERROR_RATE_LIMITED = "permalan.skin.error.rate_limited"
        private const val ERROR_TIMEOUT = "permalan.skin.error.timeout"
        private const val ERROR_NETWORK = "permalan.skin.error.network"
    }
}
