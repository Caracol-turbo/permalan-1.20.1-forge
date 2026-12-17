package dev.permalan.world

import com.mojang.authlib.GameProfile
import dev.permalan.PermaLan
import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.mixin.MinecraftServerAccessor
import dev.permalan.mixin.MinecraftServerStatusIconAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.core.UUIDUtil
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.status.ServerStatus
import net.minecraft.server.players.GameProfileCache
import net.minecraft.server.players.UserWhiteListEntry
import net.minecraft.world.Difficulty
import net.minecraft.world.level.GameType

object WorldSettingsApplier {
    /**
     * Applies [s] to [server] on the server thread.
     * Returns whitelist player names that could not be resolved in online mode.
     */
    fun apply(server: IntegratedServer, s: WorldSettings): List<String> {
        val settings = WorldSettingsStore.normalize(s)

        val difficulty = Difficulty.byName(settings.difficulty) ?: Difficulty.NORMAL
        server.setDifficulty(difficulty, true)
        server.setPvpAllowed(settings.pvp)

        val gameType = GameType.byName(settings.defaultGameMode, GameType.SURVIVAL)
        server.setDefaultGameType(gameType)

        val playerList = server.playerList
        playerList.setAllowCommandsForAllPlayers(settings.commandsForPlayers)
        // Clients keep the old command tree until told: resend permission level and commands so
        // newly allowed commands show up (and autocomplete) without reconnecting.
        for (player in playerList.players.toList()) {
            playerList.sendPlayerPermissionLevel(player)
        }
        server.setUsesAuthentication(settings.onlineMode)
        GameProfileCache.setUsesAuthentication(settings.onlineMode)

        playerList.setUsingWhiteList(settings.whitelistEnabled)
        val whiteList = playerList.whiteList
        for (entry in whiteList.entries.toList()) {
            whiteList.remove(entry)
        }

        val hostProfile = server.singleplayerProfile
        if (hostProfile != null) {
            whiteList.add(UserWhiteListEntry(hostProfile))
            if (!settings.onlineMode && hostProfile.name != null) {
                whiteList.add(UserWhiteListEntry(UUIDUtil.createOfflineProfile(hostProfile.name)))
            }
        }

        val unresolved = ArrayList<String>()
        val profileCache = server.profileCache
        for (name in settings.whitelist) {
            val profile: GameProfile? = if (!settings.onlineMode) {
                UUIDUtil.createOfflineProfile(name)
            } else {
                val online = playerList.getPlayerByName(name)?.gameProfile
                when {
                    online != null -> online
                    hostProfile != null && name.equals(hostProfile.name, ignoreCase = true) -> hostProfile
                    else -> profileCache?.get(name)?.orElse(null)
                }
            }
            if (profile != null) {
                whiteList.add(UserWhiteListEntry(profile))
            } else {
                unresolved.add(name)
            }
        }

        if (unresolved.isNotEmpty()) {
            PermaLan.LOG.warn("Could not resolve whitelist profiles: {}", unresolved.joinToString(", "))
        }

        if (settings.whitelistEnabled) {
            // Resolved on the host: a kicked client may not have PermaLAN (and its lang file).
            val kickMsg = Component.literal(Component.translatable("permalan.settings.whitelist.kicked").string)
            for (player in playerList.players.toList()) {
                val profile = player.gameProfile
                if (server.isSingleplayerOwner(profile)) continue
                if (!whiteList.isWhiteListed(profile)) {
                    player.connection.disconnect(kickMsg)
                }
            }
        }

        applyAppearance(server, settings)

        return unresolved
    }

    /** Custom MOTD and server-list icon; any failure is logged and never stops settings from applying. */
    private fun applyAppearance(server: IntegratedServer, settings: WorldSettings) {
        try {
            if (settings.motdLine1.isNotBlank() || settings.motdLine2.isNotBlank()) {
                server.setMotd(legacyMotd(settings.motdLine1) + "\n" + legacyMotd(settings.motdLine2))
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to apply the world MOTD: {}", e.message)
        }
        val hash = settings.iconHash ?: return
        try {
            val resolved = resolveCloud(server)
            if (resolved == null) {
                PermaLan.LOG.warn("Could not resolve the cloud storage for the world icon")
                return
            }
            val (backend, cloudId) = resolved
            val gameDir = Minecraft.getInstance().gameDirectory.toPath()
            val bytes = ServerAppearance.iconFor(backend, cloudId, hash, gameDir)
            if (bytes == null) {
                PermaLan.LOG.warn("World icon {} is not available; keeping the current server icon", hash)
                return
            }
            (server as MinecraftServerStatusIconAccessor).setStatusIcon(ServerStatus.Favicon(bytes))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to apply the world icon: {}", e.message)
        }
    }

    /** Turns only valid '&x' formatting codes into '§x'; any other '&' stays as text. */
    private fun legacyMotd(line: String): String = LEGACY_CODE.replace(line) { "§" + it.groupValues[1] }

    private val LEGACY_CODE = Regex("&([0-9a-fk-orA-FK-OR])")

    private fun resolveCloud(server: IntegratedServer): Pair<StorageBackend, String>? {
        val ctx = try {
            HostController.settingsContext()
        } catch (_: Exception) {
            null
        }
        if (ctx != null && ctx.server === server && ctx.backend != null && ctx.cloudId != null) {
            return ctx.backend to ctx.cloudId
        }
        val levelId = (server as? MinecraftServerAccessor)?.storageSource?.levelId ?: return null
        val store = PermaLanClient.store
        val binding = store.binding(levelId) ?: return null
        val cloudId = binding.cloudId ?: return null
        val account = store.account(binding.accountId) ?: return null
        return Backends.create(account) to cloudId
    }
}
