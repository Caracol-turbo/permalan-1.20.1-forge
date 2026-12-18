package dev.permalan.auth

import dev.permalan.compat.nameOrNull
import com.mojang.authlib.GameProfile
import dev.permalan.client.HostController
import dev.permalan.world.PermaLanIdentity
import dev.permalan.world.WorldSettingsStore
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object AuthHost {
    private const val NONCE_LEN = 32
    private const val PUB_LEN = 32

    private val nonces = ConcurrentHashMap<String, ByteArray>()
    private val random = SecureRandom()

    /** null = no check for this player (passwords off, not a PermaLAN world, or the host's own memory connection). */
    fun challengeFor(server: MinecraftServer, profile: GameProfile, memoryConnection: Boolean): AuthChallengePayload? {
        if (memoryConnection) return null
        val name = profile.nameOrNull ?: return null
        if (name.isBlank()) return null
        val registry = PermaLanIdentity.activeRegistry() ?: return null
        val cloudId = HostController.settingsContext().cloudId ?: return null
        val gameDir = Minecraft.getInstance().gameDirectory.toPath()
        val settings = WorldSettingsStore.readCache(gameDir, cloudId)
        if (!settings.passwordsEnabled) return null

        val nonce = ByteArray(NONCE_LEN)
        random.nextBytes(nonce)
        nonces[name.lowercase(Locale.ROOT)] = nonce

        val worldName = server.worldData.levelName.ifBlank { cloudId }
        val hasPub = registry.publicKey(name) != null
        return AuthChallengePayload(cloudId, worldName, nonce, hasPub)
    }

    /** null = accepted; otherwise the disconnect reason. Registers the pub on first use (first come). */
    fun onAnswer(server: MinecraftServer, profile: GameProfile, answer: AuthAnswerPayload): Component? {
        val name = profile.name
        if (name.isNullOrBlank()) {
            return Component.translatable("permalan.auth.failed")
        }
        val nonce = nonces.remove(name.lowercase(Locale.ROOT))
            ?: return Component.translatable("permalan.auth.failed")
        if (answer.cancelled) {
            return Component.translatable("permalan.auth.required")
        }
        val registry = PermaLanIdentity.activeRegistry()
            ?: return Component.translatable("permalan.auth.failed")
        val cloudId = HostController.settingsContext().cloudId
            ?: return Component.translatable("permalan.auth.failed")
        val message = AuthCore.message(cloudId, name, nonce)

        val registered = registry.publicKey(name)
        if (registered != null) {
            return if (AuthCore.verify(registered, message, answer.sig)) {
                null
            } else {
                Component.translatable("permalan.auth.failed")
            }
        }

        val pub = answer.pub
        if (pub == null || pub.size != PUB_LEN) {
            return Component.translatable("permalan.auth.failed")
        }
        if (!AuthCore.verify(pub, message, answer.sig)) {
            return Component.translatable("permalan.auth.failed")
        }
        registry.setPublicKey(name, pub)
        return null
    }

    /** Drops the pending nonce for this profile (disconnect). */
    fun forget(profile: GameProfile) {
        val name = profile.nameOrNull ?: return
        nonces.remove(name.lowercase(Locale.ROOT))
    }
}
