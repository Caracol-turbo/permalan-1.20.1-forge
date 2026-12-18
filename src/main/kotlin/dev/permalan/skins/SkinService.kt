package dev.permalan.skins

import dev.permalan.compat.hostServer
import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.world.WorldSettings
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class SkinSettings(
    val skinsEnabled: Boolean = true,
    val autoSkins: Boolean = true,
    val customSkinCommands: Boolean = true,
)

object SkinService {
    private const val CHANGE_INTERVAL_MILLIS = 10_000L
    private val NAME_PATTERN = Regex("[A-Za-z0-9_]{1,16}")

    private data class Mutation(val model: String, val png: ByteArray, val message: Component)

    @Volatile
    private var store: SkinStore? = null

    @Volatile
    var settings: SkinSettings = SkinSettings()

    private val index = ConcurrentHashMap<String, SkinChoice>()
    private val pngCache = ConcurrentHashMap<String, ByteArray>()
    private val fetcher = SkinFetcher()

    private val lastChange = ConcurrentHashMap<UUID, Long>()

    @Volatile
    private var generation: Long = 0L

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PermaLAN-Skins").apply { isDaemon = true }
    }

    fun start(server: MinecraftServer, backend: StorageBackend, cloudId: String, settings: WorldSettings) {
        val newStore = SkinStore(backend, cloudId)
        val gen = synchronized(this) {
            generation += 1
            store = newStore
            this.settings = SkinSettings(
                settings.skinsEnabled,
                settings.autoSkins,
                settings.customSkinCommands,
            )
            index.clear()
            pngCache.clear()
            lastChange.clear()
            generation
        }
        executor.execute {
            try {
                val loaded = newStore.loadIndex()
                if (generation == gen) {
                    index.clear()
                    index.putAll(loaded)
                    // The host session starts after the host has already joined (Open to LAN), so push skins
                    // to everyone already online instead of waiting for their next join.
                    server.execute {
                        if (generation == gen) server.playerList.players.forEach { onJoin(server, it) }
                    }
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to load skin index: {}", e.message)
            }
        }
    }

    fun stop() {
        synchronized(this) {
            generation += 1
            store = null
            settings = SkinSettings()
            index.clear()
            pngCache.clear()
            lastChange.clear()
        }
    }

    fun applySettings(server: MinecraftServer, settings: WorldSettings) {
        val snapshot = SkinSettings(
            settings.skinsEnabled,
            settings.autoSkins,
            settings.customSkinCommands,
        )
        val previous = synchronized(this) {
            val prev = this.settings
            this.settings = snapshot
            prev
        }
        if (previous.skinsEnabled && !snapshot.skinsEnabled) {
            val empty = ByteArray(0)
            server.execute {
                for (player in server.playerList.players) {
                    SkinNet.send(player, SkinPayload(player.uuid, "classic", empty))
                }
            }
        }
    }

    private fun onJoin(server: MinecraftServer, player: ServerPlayer) {
        if (!settings.skinsEnabled) return
        val gen = generation
        val storeNow = store ?: return
        val selfUuid = player.uuid
        val selfName = player.gameProfile.name
        val others: List<Pair<UUID, String>> = try {
            server.playerList.players
                .filter { it.uuid != selfUuid }
                .map { it.uuid to it.gameProfile.name }
        } catch (e: Exception) {
            emptyList()
        }

        executor.execute {
            try {
                if (generation != gen || !settings.skinsEnabled) return@execute

                for ((uuid, name) in others) {
                    if (generation != gen || !settings.skinsEnabled) return@execute
                    val choice = index[name.lowercase(Locale.ROOT)] ?: continue
                    val png = pngFor(storeNow, choice.sha256) ?: continue
                    SkinNet.send(player, SkinPayload(uuid, choice.model, png))
                }

                val key = selfName.lowercase(Locale.ROOT)
                var model: String? = null
                var png: ByteArray? = null
                val choice = index[key]
                if (choice != null) {
                    val cached = pngFor(storeNow, choice.sha256)
                    if (cached != null) {
                        png = cached
                        model = choice.model
                    }
                }
                if (png == null && settings.autoSkins) {
                    try {
                        val fetched = fetcher.fromMojang(selfName)
                        pngCache[fetched.sha256] = fetched.png
                        png = fetched.png
                        model = fetched.model
                    } catch (_: SkinFetchException) {
                    }
                }
                val skinPng = png
                val skinModel = model
                if (skinPng == null || skinModel == null || skinPng.isEmpty()) return@execute
                if (generation != gen || !settings.skinsEnabled) return@execute
                val payload = SkinPayload(selfUuid, skinModel, skinPng)
                server.execute {
                    if (generation == gen && settings.skinsEnabled) {
                        SkinNet.broadcast(server, payload)
                    }
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Skin join handling failed for {}: {}", selfName, e.message)
            }
        }
    }

    @JvmStatic
    fun onJoinStatic(player: ServerPlayer) {
        try {
            onJoin(player.hostServer, player)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Skin join hook failed: {}", e.message)
        }
    }

    fun setFromName(
        server: MinecraftServer,
        target: ServerPlayer,
        name: String,
    ): CompletableFuture<Pair<Boolean, Component>> = change(server, target) { _, storeNow ->
        val trimmed = name.trim()
        if (!NAME_PATTERN.matches(trimmed)) {
            throw SkinFetchException("permalan.skin.error.not_found")
        }
        val fetched = fetcher.fromMojang(trimmed)
        val choice = SkinChoice("mojang:$trimmed", fetched.model, fetched.sha256)
        applyChoice(storeNow, target, choice, fetched.png)
        Mutation(fetched.model, fetched.png, Component.translatable("permalan.skin.set", target.gameProfile.name))
    }

    fun setFromUrl(
        server: MinecraftServer,
        target: ServerPlayer,
        url: String,
        model: String,
    ): CompletableFuture<Pair<Boolean, Component>> = change(server, target) { _, storeNow ->
        val trimmed = url.trim()
        val normalizedModel = if (model == "slim") "slim" else "classic"
        val fetched = fetcher.fromUrl(trimmed, normalizedModel)
        val choice = SkinChoice("url:$trimmed", fetched.model, fetched.sha256)
        applyChoice(storeNow, target, choice, fetched.png)
        Mutation(fetched.model, fetched.png, Component.translatable("permalan.skin.set", target.gameProfile.name))
    }

    fun reset(
        server: MinecraftServer,
        target: ServerPlayer,
    ): CompletableFuture<Pair<Boolean, Component>> = change(server, target) { _, storeNow ->
        val name = target.gameProfile.name
        storeNow.remove(name)
        index.remove(name.lowercase(Locale.ROOT))
        Mutation("classic", ByteArray(0), Component.translatable("permalan.skin.reset"))
    }

    private fun applyChoice(storeNow: SkinStore, target: ServerPlayer, choice: SkinChoice, png: ByteArray) {
        val name = target.gameProfile.name
        storeNow.put(name, choice, png)
        index[name.lowercase(Locale.ROOT)] = choice
        pngCache[choice.sha256] = png
    }

    private fun pngFor(store: SkinStore, sha256: String): ByteArray? {
        pngCache[sha256]?.let { return it }
        return try {
            val png = store.png(sha256) ?: return null
            pngCache[sha256] = png
            png
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to read skin blob {}: {}", sha256, e.message)
            null
        }
    }

    private fun change(
        server: MinecraftServer,
        target: ServerPlayer,
        operation: (SkinSettings, SkinStore) -> Mutation,
    ): CompletableFuture<Pair<Boolean, Component>> {
        val future = CompletableFuture<Pair<Boolean, Component>>()
        val snap = settings
        val gen = generation
        val storeNow = store
        if (!snap.skinsEnabled || storeNow == null) {
            future.complete(false to Component.translatable("permalan.skin.error.disabled"))
            return future
        }
        val targetUuid = target.uuid
        executor.execute {
            try {
                if (generation != gen || store == null || !settings.skinsEnabled) {
                    future.complete(false to Component.translatable("permalan.skin.error.disabled"))
                    return@execute
                }
                val now = System.currentTimeMillis()
                val last = lastChange[targetUuid]
                if (last != null && now - last < CHANGE_INTERVAL_MILLIS) {
                    future.complete(false to Component.translatable("permalan.skin.error.too_fast"))
                    return@execute
                }
                val mutation = operation(snap, storeNow)
                lastChange[targetUuid] = now
                val payload = SkinPayload(targetUuid, mutation.model, mutation.png)
                server.execute {
                    if (generation == gen && settings.skinsEnabled) {
                        SkinNet.broadcast(server, payload)
                    }
                }
                future.complete(true to mutation.message)
            } catch (e: SkinFetchException) {
                future.complete(false to Component.translatable(e.key))
            } catch (e: Exception) {
                PermaLan.LOG.warn("Skin change failed for {}: {}", target.gameProfile.name, e.message)
                future.complete(false to Component.translatable("permalan.skin.error.network"))
            }
        }
        return future
    }
}
