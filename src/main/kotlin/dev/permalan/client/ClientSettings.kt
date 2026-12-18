package dev.permalan.client

import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import net.minecraft.client.Minecraft
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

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
            AtomicFiles.writeAtomic(file, gson.toJson(ClientSettingsData(debugMode = _debugMode)))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to save client settings to {}", file, e)
        }
    }
}
