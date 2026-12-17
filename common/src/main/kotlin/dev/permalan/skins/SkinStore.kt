package dev.permalan.skins

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Locale

data class SkinChoice(val source: String, val model: String, val sha256: String)

class SkinStore(
    private val backend: StorageBackend,
    private val cloudId: String,
) {

    private val indexPrefix = "worlds/$cloudId/"
    private val indexFile = "${indexPrefix}skins.json"
    private val skinsPrefix = "${indexPrefix}skins/"

    private val lock = Any()

    /** Full path -> size in bytes for uploaded skin blobs, discovered lazily from backend.list. */
    private var knownBlobs: MutableMap<String, Long>? = null

    fun loadIndex(): Map<String, SkinChoice> {
        val versioned = backend.readSmall(indexFile) ?: return emptyMap()
        return parseIndex(versioned.bytes)
    }

    fun put(name: String, choice: SkinChoice, png: ByteArray) {
        val key = name.lowercase(Locale.ROOT)
        require(SHA256_PATTERN.matches(choice.sha256)) { "invalid sha256: ${choice.sha256}" }
        synchronized(lock) {
            ensureBlobUploaded(choice.sha256, png)
            updateIndex { it[key] = choice }
        }
    }

    fun remove(name: String) {
        val key = name.lowercase(Locale.ROOT)
        synchronized(lock) {
            updateIndex { it.remove(key) }
        }
    }

    fun png(sha256: String): ByteArray? {
        if (!SHA256_PATTERN.matches(sha256)) return null
        val path = skinPath(sha256)
        synchronized(lock) {
            val blobs = ensureListing()
            var size = blobs[path]
            if (size == null) {
                // Maybe uploaded by another host after our listing was cached: refresh once.
                val fresh = refreshListing()
                size = fresh[path]
                if (size == null) return null
            }
            if (size > SkinValidator.MAX_BYTES) return null
            return backend.readRange(path, 0, size.toInt())
        }
    }

    private fun ensureBlobUploaded(sha256: String, png: ByteArray) {
        val blobs = ensureListing()
        val path = skinPath(sha256)
        if (blobs.containsKey(path)) return
        val tmp = Files.createTempFile("permalan-skin-", ".png")
        try {
            Files.write(tmp, png)
            backend.upload(path, tmp)
        } finally {
            Files.deleteIfExists(tmp)
        }
        blobs[path] = png.size.toLong()
    }

    private fun ensureListing(): MutableMap<String, Long> {
        return knownBlobs ?: refreshListing()
    }

    private fun refreshListing(): MutableMap<String, Long> {
        val fresh = backend.list(skinsPrefix).associate { it.path to it.size }.toMutableMap()
        knownBlobs = fresh
        return fresh
    }

    private fun updateIndex(transform: (MutableMap<String, SkinChoice>) -> Unit) {
        for (attempt in 0 until MAX_CAS_ATTEMPTS) {
            val current = backend.readSmall(indexFile)
            val entries = if (current == null) LinkedHashMap() else LinkedHashMap(parseIndex(current.bytes))
            val before = LinkedHashMap(entries)
            transform(entries)
            if (entries == before && current != null) return
            val bytes = serializeIndex(entries)
            when (backend.writeIfMatch(indexFile, bytes, current?.etag)) {
                is CasResult.Ok -> return
                is CasResult.Conflict -> continue
            }
        }
        throw IllegalStateException("Could not update skins index after $MAX_CAS_ATTEMPTS attempts")
    }

    private fun skinPath(sha256: String): String = "$skinsPrefix$sha256.png"

    private fun parseIndex(bytes: ByteArray): Map<String, SkinChoice> {
        return try {
            val root = JsonParser.parseString(String(bytes, StandardCharsets.UTF_8)).asJsonObject
            val players = root.get("players")?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyMap()
            val out = LinkedHashMap<String, SkinChoice>()
            for ((name, element) in players.entrySet()) {
                if (!element.isJsonObject) continue
                val obj = element.asJsonObject
                val source = obj.get("source")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                val model = obj.get("model")?.takeIf { it.isJsonPrimitive }?.asString ?: "classic"
                val sha256 = obj.get("sha256")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                out[name.lowercase(Locale.ROOT)] = SkinChoice(source, model, sha256)
            }
            out
        } catch (e: RuntimeException) {
            emptyMap()
        }
    }

    private fun serializeIndex(entries: Map<String, SkinChoice>): ByteArray {
        val players = JsonObject()
        for ((name, choice) in entries.toSortedMap()) {
            val obj = JsonObject()
            obj.addProperty("source", choice.source)
            obj.addProperty("model", choice.model)
            obj.addProperty("sha256", choice.sha256)
            players.add(name, obj)
        }
        val root = JsonObject()
        root.addProperty("v", 1)
        root.add("players", players)
        return root.toString().toByteArray(StandardCharsets.UTF_8)
    }

    companion object {
        private const val MAX_CAS_ATTEMPTS = 5
        private val SHA256_PATTERN = Regex("[0-9a-fA-F]{64}")
    }
}
