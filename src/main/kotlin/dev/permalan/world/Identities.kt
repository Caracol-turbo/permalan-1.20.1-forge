package dev.permalan.world

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.mojang.authlib.GameProfile
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class IdentityEntry(
    val name: String,
    val uuid: UUID,
    val mojang: UUID? = null,
    val first: Long = 0L,
    val pub: String? = null,
)

data class IdentitiesFile(
    val v: Int = 1,
    val players: Map<String, IdentityEntry> = emptyMap(),
)

data class IdentityResolution(
    val profile: GameProfile,
    val file: IdentitiesFile,
    val changed: Boolean,
)

object IdentitiesCodec {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

    private class RawIdentityEntry {
        var name: String? = null
        var uuid: String? = null
        var mojang: String? = null
        var first: Long? = null
        var pub: String? = null
    }

    private class RawIdentitiesFile {
        var v: Int? = 1
        var players: Map<String, RawIdentityEntry?>? = null
    }

    fun path(cloudId: String): String = "worlds/$cloudId/identities.json"

    fun toJson(file: IdentitiesFile): ByteArray {
        val rawPlayers = LinkedHashMap<String, RawIdentityEntry>(file.players.size)
        for ((key, entry) in file.players.entries.sortedBy { it.key }) {
            rawPlayers[key.lowercase(Locale.ROOT)] = RawIdentityEntry().apply {
                name = entry.name
                uuid = entry.uuid.toString()
                mojang = entry.mojang?.toString()
                first = entry.first
                pub = entry.pub
            }
        }
        val raw = RawIdentitiesFile().apply {
            v = file.v.coerceAtLeast(1)
            players = rawPlayers
        }
        return gson.toJson(raw).toByteArray(Charsets.UTF_8)
    }

    fun fromJson(bytes: ByteArray): IdentitiesFile {
        if (bytes.isEmpty()) return IdentitiesFile()
        val raw = gson.fromJson(String(bytes, Charsets.UTF_8), RawIdentitiesFile::class.java)
            ?: return IdentitiesFile()
        val parsed = LinkedHashMap<String, IdentityEntry>()
        for ((rawKey, rawEntry) in raw.players.orEmpty()) {
            if (rawEntry == null) continue
            val name = rawEntry.name?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val uuid = parseUuid(rawEntry.uuid) ?: continue
            val mojang = parseUuid(rawEntry.mojang)
            val first = rawEntry.first ?: 0L
            val pub = rawEntry.pub?.trim()?.takeIf { it.isNotEmpty() }
            val key = rawKey.trim().lowercase(Locale.ROOT).ifEmpty { name.lowercase(Locale.ROOT) }
            parsed[key] = IdentityEntry(
                name = name,
                uuid = uuid,
                mojang = mojang,
                first = first,
                pub = pub,
            )
        }
        return IdentitiesFile(
            v = (raw.v ?: 1).coerceAtLeast(1),
            players = parsed,
        )
    }

    private fun parseUuid(raw: String?): UUID? {
        if (raw.isNullOrBlank()) return null
        return try {
            UUID.fromString(raw.trim())
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

object IdentityRules {
    fun resolve(
        file: IdentitiesFile,
        incoming: GameProfile,
        premium: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ): IdentityResolution {
        val incomingName = incoming.name
        if (incomingName.isNullOrBlank()) {
            return IdentityResolution(incoming, file, changed = false)
        }
        val lowerKey = incomingName.lowercase(Locale.ROOT)

        // (1) If premium-authenticated and an entry already tracks this Mojang UUID, reuse it (handles renames).
        if (premium) {
            val byMojang = file.players.entries.firstOrNull { it.value.mojang == incoming.id }
            if (byMojang != null) {
                val oldKey = byMojang.key
                val existing = byMojang.value
                val targetKey = if (oldKey == lowerKey || !file.players.containsKey(lowerKey) || file.players[lowerKey]?.uuid == existing.uuid) {
                    lowerKey
                } else {
                    oldKey
                }
                val changed = existing.name != incomingName || oldKey != targetKey
                val updatedFile = if (!changed) {
                    file
                } else {
                    val updatedMap = LinkedHashMap(file.players)
                    if (oldKey != targetKey) {
                        updatedMap.remove(oldKey)
                    }
                    updatedMap[targetKey] = existing.copy(name = incomingName)
                    file.copy(v = file.v.coerceAtLeast(1), players = updatedMap)
                }
                return IdentityResolution(copyProfile(existing.uuid, incoming), updatedFile, changed)
            }
        }

        // (2) Entry by lower-case name (also check entry.name case-insensitively if a previous rename kept an old key).
        val byKey = file.players[lowerKey]?.let { lowerKey to it }
            ?: file.players.entries.firstOrNull { it.value.name.equals(incomingName, ignoreCase = true) }?.let { it.key to it.value }
        if (byKey != null) {
            val (foundKey, existing) = byKey
            val shouldFillMojang = premium && existing.mojang == null
            val shouldUpdateName = premium && existing.name != incomingName
            val changed = shouldFillMojang || shouldUpdateName
            val updatedFile = if (!changed) {
                file
            } else {
                val updatedMap = LinkedHashMap(file.players)
                updatedMap[foundKey] = existing.copy(
                    name = if (shouldUpdateName) incomingName else existing.name,
                    mojang = if (shouldFillMojang) incoming.id else existing.mojang,
                )
                file.copy(v = file.v.coerceAtLeast(1), players = updatedMap)
            }
            return IdentityResolution(copyProfile(existing.uuid, incoming), updatedFile, changed)
        }

        // (3) New player: canonical UUID is the incoming UUID (preserves existing worlds' playerdata).
        val newEntry = IdentityEntry(
            name = incomingName,
            uuid = incoming.id,
            mojang = if (premium) incoming.id else null,
            first = nowMillis,
        )
        val updatedMap = LinkedHashMap(file.players)
        updatedMap[lowerKey] = newEntry
        return IdentityResolution(
            profile = copyProfile(incoming.id, incoming),
            file = file.copy(v = file.v.coerceAtLeast(1), players = updatedMap),
            changed = true,
        )
    }

    /**
     * Merges [incoming] into [existing] after a CAS conflict: takes the union of entries and
     * never overwrites an existing canonical UUID.
     */
    fun merge(existing: IdentitiesFile, incoming: IdentitiesFile): IdentitiesFile {
        val merged = LinkedHashMap<String, IdentityEntry>(existing.players.size + incoming.players.size)
        for ((k, v) in existing.players) {
            merged[k.lowercase(Locale.ROOT)] = v
        }
        for ((rawKey, inc) in incoming.players) {
            val key = rawKey.lowercase(Locale.ROOT)
            val cur = merged[key]
            if (cur == null) {
                merged[key] = inc
            } else {
                val mojang = cur.mojang ?: inc.mojang
                val pub = cur.pub ?: inc.pub
                if (mojang != cur.mojang || pub != cur.pub) {
                    merged[key] = cur.copy(mojang = mojang, pub = pub)
                }
            }
        }
        return IdentitiesFile(
            v = maxOf(existing.v, incoming.v, 1),
            players = merged,
        )
    }

    fun copyProfile(canonicalUuid: UUID, incoming: GameProfile): GameProfile {
        if (canonicalUuid == incoming.id) {
            return incoming
        }
        val out = GameProfile(canonicalUuid, incoming.name)
        out.properties.putAll(incoming.properties)
        return out
    }
}

class IdentityRegistry(
    private val backend: StorageBackend,
    private val cloudId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val autoSave: Boolean = true,
) {
    private val path: String = IdentitiesCodec.path(cloudId)
    private val stateLock = Any()
    private val ioLock = Any()
    private val executorLock = Any()
    private val loadedLatch = CountDownLatch(1)

    private var currentFile: IdentitiesFile = IdentitiesFile()
    private var currentEtag: String? = null
    private var loaded: Boolean = false
    private var dirty: Boolean = false
    private var saveScheduled: Boolean = false
    private var executor: ExecutorService? = null

    @Volatile
    private var closed: Boolean = false

    fun load(): Boolean {
        return try {
            val loadedCount: Int
            synchronized(ioLock) {
                val remote = backend.readSmall(path)
                val remoteFile = remote?.let { IdentitiesCodec.fromJson(it.bytes) } ?: IdentitiesFile()
                synchronized(stateLock) {
                    currentFile = if (currentFile.players.isEmpty()) {
                        remoteFile
                    } else {
                        val merged = IdentityRules.merge(remoteFile, currentFile)
                        if (merged != remoteFile) {
                            dirty = true
                        }
                        merged
                    }
                    currentEtag = remote?.etag
                    loaded = true
                    loadedCount = currentFile.players.size
                }
            }
            PermaLan.LOG.info("Loaded {} player identities for cloudId={}", loadedCount, cloudId)
            true
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to load identities for {}: {}", cloudId, e.message)
            false
        } finally {
            loadedLatch.countDown()
        }
    }

    fun loadAsync() {
        val exec = getOrCreateExecutor() ?: return
        try {
            exec.execute { load() }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to schedule identity load for {}: {}", cloudId, e.message)
            loadedLatch.countDown()
        }
    }

    fun awaitLoaded(timeoutMillis: Long = DEFAULT_LOAD_WAIT_MS): Boolean {
        if (isLoaded()) return true
        return try {
            loadedLatch.await(timeoutMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            isLoaded()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            isLoaded()
        }
    }

    fun isLoaded(): Boolean = synchronized(stateLock) { loaded }

    fun snapshot(): IdentitiesFile = synchronized(stateLock) { currentFile }

    fun resolve(incoming: GameProfile, premium: Boolean): GameProfile {
        val result: IdentityResolution
        val triggerSave: Boolean
        synchronized(stateLock) {
            if (!loaded) {
                return incoming
            }
            result = IdentityRules.resolve(currentFile, incoming, premium, clock())
            if (result.changed) {
                currentFile = result.file
                dirty = true
            }
            triggerSave = result.changed && autoSave && !closed && !saveScheduled
            if (triggerSave) {
                saveScheduled = true
            }
        }
        if (triggerSave) {
            submitAsyncSave()
        }
        return result.profile
    }

    fun publicKey(name: String): ByteArray? {
        val encoded = synchronized(stateLock) {
            currentFile.players[name.trim().lowercase(Locale.ROOT)]?.pub
        } ?: return null
        return try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun setPublicKey(name: String, pub: ByteArray?) {
        val encoded = pub?.let { Base64.getEncoder().encodeToString(it) }
        val triggerSave: Boolean
        synchronized(stateLock) {
            if (!loaded) {
                return
            }
            val key = name.trim().lowercase(Locale.ROOT)
            val existing = currentFile.players[key] ?: return
            if (existing.pub == encoded) {
                return
            }
            val updatedMap = LinkedHashMap(currentFile.players)
            updatedMap[key] = existing.copy(pub = encoded)
            currentFile = currentFile.copy(players = updatedMap)
            dirty = true
            triggerSave = autoSave && !closed && !saveScheduled
            if (triggerSave) {
                saveScheduled = true
            }
        }
        if (triggerSave) {
            submitAsyncSave()
        }
    }

    fun seedHost(profile: GameProfile, premium: Boolean): GameProfile {
        if (!awaitLoaded(DEFAULT_LOAD_WAIT_MS)) {
            return profile
        }
        return resolve(profile, premium)
    }

    fun flush(): Boolean {
        synchronized(ioLock) {
            for (attempt in 1..MAX_CAS_RETRIES) {
                val snapshot: IdentitiesFile
                val expectedEtag: String?
                synchronized(stateLock) {
                    saveScheduled = false
                    if (!loaded || !dirty) {
                        return true
                    }
                    snapshot = currentFile
                    expectedEtag = currentEtag
                    dirty = false
                }

                val writeResult = try {
                    backend.writeIfMatch(path, IdentitiesCodec.toJson(snapshot), expectedEtag)
                } catch (e: Exception) {
                    synchronized(stateLock) {
                        dirty = true
                    }
                    PermaLan.LOG.warn("Failed to write {} for {}: {}", path, cloudId, e.message)
                    return false
                }

                when (writeResult) {
                    is CasResult.Ok -> {
                        synchronized(stateLock) {
                            currentEtag = writeResult.etag
                            if (!dirty) {
                                return true
                            }
                        }
                    }
                    is CasResult.Conflict -> {
                        val remote = try {
                            backend.readSmall(path)
                        } catch (e: Exception) {
                            synchronized(stateLock) {
                                dirty = true
                            }
                            PermaLan.LOG.warn("Failed to re-read {} after CAS conflict for {}: {}", path, cloudId, e.message)
                            return false
                        }
                        val remoteFile = remote?.let { IdentitiesCodec.fromJson(it.bytes) } ?: IdentitiesFile()
                        synchronized(stateLock) {
                            val merged = IdentityRules.merge(remoteFile, currentFile)
                            currentFile = merged
                            currentEtag = remote?.etag
                            if (merged == remoteFile && !dirty) {
                                dirty = false
                                return true
                            }
                            dirty = true
                        }
                        PermaLan.LOG.debug("Resolved CAS conflict merging identities for {} (attempt {})", cloudId, attempt)
                    }
                }
            }
            synchronized(stateLock) {
                dirty = true
            }
            PermaLan.LOG.warn("Exceeded {} CAS retries writing identities for {}", MAX_CAS_RETRIES, cloudId)
            return false
        }
    }

    fun close() {
        closed = true
        val exec = synchronized(executorLock) {
            val current = executor
            executor = null
            current
        }
        if (exec != null) {
            exec.shutdown()
            try {
                exec.awaitTermination(2, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun submitAsyncSave() {
        val exec = getOrCreateExecutor()
        if (exec == null) {
            synchronized(stateLock) {
                saveScheduled = false
            }
            return
        }
        try {
            exec.execute {
                try {
                    flush()
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Async identity save failed for {}: {}", cloudId, e.message)
                }
            }
        } catch (e: Exception) {
            synchronized(stateLock) {
                saveScheduled = false
            }
            PermaLan.LOG.warn("Failed to schedule identity save for {}: {}", cloudId, e.message)
        }
    }

    private fun getOrCreateExecutor(): ExecutorService? = synchronized(executorLock) {
        if (closed) return null
        executor ?: Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "PermaLAN-Identities-$cloudId").apply { isDaemon = true }
        }.also { executor = it }
    }

    companion object {
        const val DEFAULT_LOAD_WAIT_MS = 3_000L
        private const val MAX_CAS_RETRIES = 8
    }
}
