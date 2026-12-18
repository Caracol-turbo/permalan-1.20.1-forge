package dev.permalan.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64

/**
 * Local store of the per-player auth seeds for one cloud world:
 * `{ "<lower name>": "<base64 seed>" }`. Never log its contents.
 */
class KeyStore(private val file: Path) {

    fun get(name: String): ByteArray? = synchronized(LOCK) {
        try {
            val encoded = readAll()[key(name)]?.asString ?: return null
            Base64.getDecoder().decode(encoded)
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Failed to read auth key store entry: {}", t.message)
            null
        }
    }

    fun put(name: String, seed: ByteArray) {
        write { obj -> obj.addProperty(key(name), Base64.getEncoder().encodeToString(seed)) }
    }

    fun remove(name: String) {
        write { obj -> obj.remove(key(name)) }
    }

    private fun key(name: String): String = name.lowercase()

    private fun readAll(): JsonObject {
        val text = try {
            Files.readString(file, StandardCharsets.UTF_8)
        } catch (e: NoSuchFileException) {
            return JsonObject()
        }
        return try {
            val element = JsonParser.parseString(text)
            if (element.isJsonObject) element.asJsonObject else JsonObject()
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Auth key store is corrupt, starting a new one: {}", t.message)
            JsonObject()
        }
    }

    // Callers on the auth worker and the client thread share the same file and its .tmp sibling.
    private fun write(edit: (JsonObject) -> Unit) = synchronized(LOCK) {
        try {
            val obj = readAll()
            edit(obj)
            val parent = file.parent
            if (parent != null) Files.createDirectories(parent)
            val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.writeString(tmp, obj.toString(), StandardCharsets.UTF_8)
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Failed to write auth key store: {}", t.message)
        }
    }

    companion object {
        /** One lock for every store: instances are created per call, all under the same keys folder. */
        private val LOCK = Any()

        fun forCloud(cloudId: String): KeyStore = KeyStore(
            Minecraft.getInstance().gameDirectory.toPath()
                .resolve("permalan")
                .resolve("keys")
                .resolve("$cloudId.json")
        )
    }
}
