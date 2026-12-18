package dev.permalan.world

import dev.permalan.compat.nameOrNull
import com.mojang.authlib.GameProfile
import dev.permalan.PermaLan
import dev.permalan.mixin.MinecraftServerAccessor
import net.minecraft.core.UUIDUtil
import net.minecraft.server.MinecraftServer

object PermaLanIdentity {
    private const val LOAD_WAIT_MS = 15_000L
    private const val LATE_REGISTER_WAIT_MS = 120_000L

    private val lock = Any()

    @Volatile
    private var activeLevelId: String? = null

    @Volatile
    private var activeRegistryRef: IdentityRegistry? = null

    @JvmStatic
    fun activate(levelId: String, registry: IdentityRegistry) {
        val previous: IdentityRegistry?
        synchronized(lock) {
            previous = activeRegistryRef
            activeLevelId = levelId
            activeRegistryRef = registry
        }
        if (previous != null && previous !== registry) {
            previous.close()
        }
    }

    @JvmStatic
    fun deactivate() {
        val previous: IdentityRegistry?
        synchronized(lock) {
            previous = activeRegistryRef
            activeLevelId = null
            activeRegistryRef = null
        }
        previous?.close()
    }

    @JvmStatic
    fun activeRegistry(): IdentityRegistry? = synchronized(lock) { activeRegistryRef }

    @JvmStatic
    fun isPremium(server: MinecraftServer, profile: GameProfile): Boolean {
        val name = profile.nameOrNull ?: return false
        val offlineId = UUIDUtil.createOfflinePlayerUUID(name)
        if (profile.id == offlineId) return false
        return server.usesAuthentication() || server.singleplayerProfile?.id == profile.id
    }

    @JvmStatic
    fun remap(server: MinecraftServer, profile: GameProfile): GameProfile {
        return try {
            val (expectedLevelId, registry) = synchronized(lock) {
                activeLevelId to activeRegistryRef
            }
            if (expectedLevelId == null || registry == null) {
                return profile
            }
            val levelId = (server as? MinecraftServerAccessor)?.storageSource?.levelId ?: return profile
            if (levelId != expectedLevelId) {
                return profile
            }
            if (profile.name.isNullOrBlank()) {
                return profile
            }
            if (!registry.awaitLoaded(LOAD_WAIT_MS)) {
                PermaLan.LOG.warn(
                    "Identity registry for '{}' not loaded within {} ms; using incoming profile for {}",
                    levelId,
                    LOAD_WAIT_MS,
                    profile.name,
                )
                registerLate(registry, profile, isPremium(server, profile))
                return profile
            }
            registry.resolve(profile, isPremium(server, profile))
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Identity remap failed for '{}': {}", profile.name, t.message)
            profile
        }
    }

    /** Registers a profile that logged in before the registry loaded, so the next login maps to the same UUID. */
    private fun registerLate(registry: IdentityRegistry, profile: GameProfile, premium: Boolean) {
        val t = Thread({
            try {
                if (!registry.awaitLoaded(LATE_REGISTER_WAIT_MS)) return@Thread
                val canonical = registry.resolve(profile, premium)
                if (canonical.id != profile.id) {
                    PermaLan.LOG.warn("{} joined with {} before identities loaded; registry says {}", profile.name, profile.id, canonical.id)
                } else {
                    PermaLan.LOG.info("Registered {} in identity registry after late load", profile.name)
                }
            } catch (t: Throwable) {
                PermaLan.LOG.warn("Late identity registration failed for '{}': {}", profile.name, t.message)
            }
        }, "PermaLAN-IdentityLate")
        t.isDaemon = true
        t.start()
    }
}
