package dev.permalan.world

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale

data class WorldSettings(
    val version: Int = 1,
    val onlineMode: Boolean = false,
    val whitelistEnabled: Boolean = false,
    val whitelist: List<String> = emptyList(),
    val difficulty: String = "normal",
    val defaultGameMode: String = "survival",
    val pvp: Boolean = true,
    val commandsForPlayers: Boolean = false,
    val priorityHosts: List<String> = emptyList(),
    val uploadIntervalMinutes: Int = 5,
    val passwordsEnabled: Boolean = false,
    val skinsEnabled: Boolean = true,
    val autoSkins: Boolean = true,
    val customSkinCommands: Boolean = true,
    val motdLine1: String = "",
    val motdLine2: String = "",
    val iconHash: String? = null,
)

object WorldSettingsStore {
    const val MAX_LIST_SIZE = 100
    val VALID_DIFFICULTIES = listOf("peaceful", "easy", "normal", "hard")
    val VALID_GAME_MODES = listOf("survival", "creative", "adventure", "spectator")
    val VALID_UPLOAD_INTERVALS = listOf(5, 10, 15)

    private val NAME_REGEX = Regex("^[A-Za-z0-9_]{3,16}$")
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    private class RawWorldSettings {
        var version: Int? = 1
        var onlineMode: Boolean? = false
        var whitelistEnabled: Boolean? = false
        var whitelist: List<String?>? = emptyList()
        var difficulty: String? = "normal"
        var defaultGameMode: String? = "survival"
        var pvp: Boolean? = true
        var commandsForPlayers: Boolean? = false
        var priorityHosts: List<String?>? = emptyList()
        var uploadIntervalMinutes: Int? = 5
        var passwordsEnabled: Boolean? = false
        var skinsEnabled: Boolean? = true
        var autoSkins: Boolean? = true
        var customSkinCommands: Boolean? = true
        var motdLine1: String? = ""
        var motdLine2: String? = ""
        var iconHash: String? = null
    }

    fun path(cloudId: String): String = "worlds/$cloudId/settings.json"

    fun read(backend: StorageBackend, cloudId: String): Pair<WorldSettings, String?> {
        val versioned = backend.readSmall(path(cloudId)) ?: return WorldSettings() to null
        return fromJson(versioned.bytes) to versioned.etag
    }

    fun write(backend: StorageBackend, cloudId: String, s: WorldSettings, etag: String?): CasResult {
        val normalized = normalize(s)
        return backend.writeIfMatch(path(cloudId), toJson(normalized), etag)
    }

    fun cacheFile(gameDir: Path, cloudId: String): Path =
        gameDir.resolve("permalan-cache").resolve(cloudId).resolve("settings.json")

    fun writeCache(gameDir: Path, cloudId: String, s: WorldSettings) {
        val target = cacheFile(gameDir, cloudId)
        Files.createDirectories(target.parent)
        val tmp = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.write(tmp, toJson(s))
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun readCache(gameDir: Path, cloudId: String): WorldSettings {
        val file = cacheFile(gameDir, cloudId)
        return try {
            if (!Files.isRegularFile(file)) WorldSettings()
            else fromJson(Files.readAllBytes(file))
        } catch (_: Exception) {
            WorldSettings()
        }
    }

    fun toJson(s: WorldSettings): ByteArray =
        gson.toJson(normalize(s)).toByteArray(Charsets.UTF_8)

    fun fromJson(bytes: ByteArray): WorldSettings {
        val raw = gson.fromJson(String(bytes, Charsets.UTF_8), RawWorldSettings::class.java)
            ?: return WorldSettings()
        return normalize(
            WorldSettings(
                version = raw.version ?: 1,
                onlineMode = raw.onlineMode ?: false,
                whitelistEnabled = raw.whitelistEnabled ?: false,
                whitelist = raw.whitelist?.filterNotNull().orEmpty(),
                difficulty = raw.difficulty ?: "normal",
                defaultGameMode = raw.defaultGameMode ?: "survival",
                pvp = raw.pvp ?: true,
                commandsForPlayers = raw.commandsForPlayers ?: false,
                priorityHosts = raw.priorityHosts?.filterNotNull().orEmpty(),
                uploadIntervalMinutes = raw.uploadIntervalMinutes ?: 5,
                passwordsEnabled = raw.passwordsEnabled ?: false,
                skinsEnabled = raw.skinsEnabled ?: true,
                autoSkins = raw.autoSkins ?: true,
                customSkinCommands = raw.customSkinCommands ?: true,
                motdLine1 = raw.motdLine1 ?: "",
                motdLine2 = raw.motdLine2 ?: "",
                iconHash = raw.iconHash,
            )
        )
    }

    fun normalize(s: WorldSettings): WorldSettings {
        val normalizedDifficulty = s.difficulty.trim().lowercase(Locale.ROOT)
            .takeIf { it in VALID_DIFFICULTIES } ?: "normal"
        val normalizedGameMode = s.defaultGameMode.trim().lowercase(Locale.ROOT)
            .takeIf { it in VALID_GAME_MODES } ?: "survival"
        val normalizedInterval = when {
            s.uploadIntervalMinutes <= 7 -> 5
            s.uploadIntervalMinutes <= 12 -> 10
            else -> 15
        }
        return WorldSettings(
            version = s.version.coerceAtLeast(1),
            onlineMode = s.onlineMode,
            whitelistEnabled = s.whitelistEnabled,
            whitelist = normalizeNames(s.whitelist),
            difficulty = normalizedDifficulty,
            defaultGameMode = normalizedGameMode,
            pvp = s.pvp,
            commandsForPlayers = s.commandsForPlayers,
            priorityHosts = normalizeNames(s.priorityHosts),
            uploadIntervalMinutes = normalizedInterval,
            passwordsEnabled = s.passwordsEnabled,
            skinsEnabled = s.skinsEnabled,
            autoSkins = s.autoSkins,
            customSkinCommands = s.customSkinCommands,
            motdLine1 = ServerAppearance.normalizeMotdLine(s.motdLine1),
            motdLine2 = ServerAppearance.normalizeMotdLine(s.motdLine2),
            iconHash = ServerAppearance.normalizeIconHash(s.iconHash),
        )
    }

    fun isValidPlayerName(name: String): Boolean = NAME_REGEX.matches(name.trim())

    fun normalizeNames(names: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>(minOf(names.size, MAX_LIST_SIZE))
        for (raw in names) {
            val trimmed = raw.trim()
            if (!NAME_REGEX.matches(trimmed)) continue
            if (seen.add(trimmed.lowercase(Locale.ROOT))) {
                result.add(trimmed)
                if (result.size >= MAX_LIST_SIZE) break
            }
        }
        return result
    }
}
