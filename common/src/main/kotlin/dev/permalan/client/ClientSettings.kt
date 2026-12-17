package dev.permalan.client

import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private data class ClientSettingsData(
    val debugMode: Boolean = false,
)

object ClientSettings {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()
    private var loaded = false
    private var _debugMode = false

    private fun configFile(): Path =
        Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("permalan-client.json")

    var debugMode: Boolean
        get() = synchronized(lock) {
            ensureLoaded()
            _debugMode
        }
        set(value) {
            synchronized(lock) {
                ensureLoaded()
                if (_debugMode != value) {
                    _debugMode = value
                    saveLocked()
                }
            }
        }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val file = configFile()
        if (!Files.exists(file)) return
        try {
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use { reader ->
                val parsed = gson.fromJson(reader, ClientSettingsData::class.java)
                if (parsed != null) {
                    _debugMode = parsed.debugMode
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to read client settings from {}", file, e)
        }
    }

    private fun saveLocked() {
        val file = configFile()
        try {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling("${file.fileName}.tmp")
            Files.writeString(tmp, gson.toJson(ClientSettingsData(debugMode = _debugMode)), StandardCharsets.UTF_8)
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to save client settings to {}", file, e)
        }
    }
}
