package dev.permalan.join

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsStore
import java.security.SecureRandom
import java.util.Locale

data class HandoffEntry(
    val id: String,
    val name: String,
    val t: Long,
    val rnd: Long,
)

sealed class HandoffStatus {
    data class WaitingRelease(val hostName: String? = null) : HandoffStatus()
    object Collecting : HandoffStatus()
    object YouHost : HandoffStatus()
    data class WaitingHost(val hostName: String) : HandoffStatus()
}

sealed class HandoffOutcome {
    object HandedOff : HandoffOutcome()
    object Cancelled : HandoffOutcome()
    data class Failed(val reason: String) : HandoffOutcome()
}

object HandoffElection {
    const val POLL_INTERVAL_MS = 2_000L
    const val RELEASE_WAIT_TIMEOUT_MS = 150_000L
    const val COLLECTION_WINDOW_MS = 8_000L
    const val HOST_TAKEOVER_TIMEOUT_MS = 90_000L
    const val MAX_ENTRY_AGE_MS = 5 * 60_000L
    const val CLEANUP_MAX_AGE_MS = 10 * 60_000L

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val random = SecureRandom()

    private data class Payload(
        val name: String? = null,
        val t: Long? = null,
        val rnd: Long? = null,
    )

    fun handoffPrefix(cloudId: String): String = "worlds/$cloudId/handoff/"

    fun entryPath(cloudId: String, selfId: String): String = "${handoffPrefix(cloudId)}$selfId.json"

    fun filterFreshEntries(
        entries: List<HandoffEntry>,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_ENTRY_AGE_MS,
    ): List<HandoffEntry> = entries.filter { entry ->
        nowMillis - entry.t <= maxAgeMillis
    }

    fun orderCandidates(
        entries: List<HandoffEntry>,
        priorityHosts: List<String>,
        excludedNames: Set<String> = emptySet(),
    ): List<HandoffEntry> {
        val excludedLower = excludedNames.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val priorityRank = HashMap<String, Int>()
        priorityHosts.forEachIndexed { index, raw ->
            val key = raw.trim().lowercase(Locale.ROOT)
            if (key.isNotEmpty() && !priorityRank.containsKey(key)) {
                priorityRank[key] = index
            }
        }
        return entries
            .filter { it.name.trim().lowercase(Locale.ROOT) !in excludedLower }
            .sortedWith(
                compareBy<HandoffEntry> { entry ->
                    priorityRank[entry.name.trim().lowercase(Locale.ROOT)] ?: Int.MAX_VALUE
                }
                    .thenBy { it.rnd }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
                    .thenBy { it.id },
            )
    }

    fun selectCandidate(
        entries: List<HandoffEntry>,
        priorityHosts: List<String>,
        excludedNames: Set<String> = emptySet(),
    ): HandoffEntry? = orderCandidates(entries, priorityHosts, excludedNames).firstOrNull()

    fun encodePayload(name: String, t: Long, rnd: Long): ByteArray =
        gson.toJson(Payload(name = name, t = t, rnd = rnd)).toByteArray(Charsets.UTF_8)

    fun decodeEntry(id: String, bytes: ByteArray): HandoffEntry? {
        return try {
            val payload = gson.fromJson(String(bytes, Charsets.UTF_8), Payload::class.java) ?: return null
            val name = payload.name?.takeIf { it.isNotBlank() } ?: return null
            val t = payload.t ?: return null
            val rnd = payload.rnd ?: return null
            HandoffEntry(id = id, name = name, t = t, rnd = rnd)
        } catch (_: Exception) {
            null
        }
    }

    fun cleanupExpiredEntries(
        backend: StorageBackend,
        cloudId: String,
        nowMillis: Long = backend.serverTimeMillis(),
        maxAgeMillis: Long = CLEANUP_MAX_AGE_MS,
    ) {
        val prefix = handoffPrefix(cloudId)
        val files = backend.list(prefix)
        for (file in files) {
            if (!file.path.endsWith(".json")) continue
            val id = file.path.substringAfterLast('/').removeSuffix(".json")
            val versioned = try {
                backend.readSmall(file.path)
            } catch (_: Exception) {
                null
            } ?: continue
            val entry = decodeEntry(id, versioned.bytes)
            if (entry == null || nowMillis - entry.t > maxAgeMillis) {
                try {
                    backend.delete(file.path)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun deleteOwnEntry(backend: StorageBackend, cloudId: String, selfId: String) {
        try {
            backend.delete(entryPath(cloudId, selfId))
        } catch (_: Exception) {
        }
    }

    fun run(
        backend: StorageBackend,
        cloudId: String,
        self: Holder,
        oldHolderId: String?,
        isCancelled: () -> Boolean,
        onStatus: (HandoffStatus) -> Unit,
        onBecomeHost: (head: String?) -> Boolean,
        onConnect: (hostId: String?, decision: JoinDecision.Connect) -> Boolean,
    ): HandoffOutcome {
        val ownPath = entryPath(cloudId, self.id)
        val leaseManager = LeaseManager(backend, "worlds/$cloudId/lease.json", self)
        var ownWritten = false

        try {
            // 1. Write worlds/<cloudId>/handoff/<selfId>.json = {name, t, rnd} (CAS create)
            val rnd = random.nextLong()
            val bytes = encodePayload(self.name, backend.serverTimeMillis(), rnd)
            when (backend.writeIfMatch(ownPath, bytes, null)) {
                is CasResult.Ok -> ownWritten = true
                is CasResult.Conflict -> {
                    backend.delete(ownPath)
                    when (backend.writeIfMatch(ownPath, bytes, null)) {
                        is CasResult.Ok -> ownWritten = true
                        is CasResult.Conflict -> return HandoffOutcome.Failed("Failed to register handoff entry")
                    }
                }
            }
            if (isCancelled()) return HandoffOutcome.Cancelled

            // 2. Wait until the lease is not Alive with the old holder (poll every 2 s, max 150 s)
            var nextStatus: LeaseStatus? = leaseManager.status()
            val releasingHolderName = (nextStatus as? LeaseStatus.Alive)
                ?.lease?.holder?.name?.trim()?.takeIf { it.isNotEmpty() }
            onStatus(HandoffStatus.WaitingRelease(releasingHolderName))
            val releaseStartMs = System.currentTimeMillis()
            var observedOldHolderId = oldHolderId
            while (true) {
                if (isCancelled()) return HandoffOutcome.Cancelled
                val status = nextStatus ?: leaseManager.status()
                nextStatus = null
                if (status is LeaseStatus.Alive) {
                    val holder = status.lease.holder
                    if (observedOldHolderId == null) {
                        observedOldHolderId = holder?.id
                    }
                    val stillOldHolder = holder != null && holder.id == observedOldHolderId
                    if (!stillOldHolder) {
                        if (holder != null && holder.id != self.id && status.lease.transports.isNotEmpty()) {
                            deleteOwnEntry(backend, cloudId, self.id)
                            ownWritten = false
                            val decision = JoinDecision.Connect(
                                holderName = holder.name,
                                transports = JoinPlanner.order(status.lease.transports),
                            )
                            if (onConnect(holder.id, decision)) {
                                return HandoffOutcome.HandedOff
                            }
                        }
                        break
                    }
                    if (System.currentTimeMillis() - releaseStartMs >= RELEASE_WAIT_TIMEOUT_MS) {
                        return HandoffOutcome.Failed("Timed out waiting for host release")
                    }
                    sleepInterruptibly(POLL_INTERVAL_MS, isCancelled)
                } else {
                    break
                }
            }
            if (isCancelled()) return HandoffOutcome.Cancelled

            // 3..6 Election loop
            val excludedNames = HashSet<String>()
            while (true) {
                if (isCancelled()) return HandoffOutcome.Cancelled
                onStatus(HandoffStatus.Collecting)
                sleepInterruptibly(COLLECTION_WINDOW_MS, isCancelled)
                if (isCancelled()) return HandoffOutcome.Cancelled

                val nowServerMs = backend.serverTimeMillis()
                val entries = readFreshEntries(backend, cloudId, nowServerMs)
                val settings = try {
                    WorldSettingsStore.read(backend, cloudId).first
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to read WorldSettings during handoff: {}", e.message)
                    WorldSettings()
                }
                val chosen = selectCandidate(entries, settings.priorityHosts, excludedNames)
                    ?: return HandoffOutcome.Failed("No candidates remaining")

                if (chosen.id == self.id) {
                    // 4. I am the chosen one: run Host path
                    onStatus(HandoffStatus.YouHost)
                    val head = extractHead(leaseManager.status())
                    deleteOwnEntry(backend, cloudId, self.id)
                    ownWritten = false
                    cleanupExpiredEntries(backend, cloudId, nowServerMs)
                    val ok = onBecomeHost(head)
                    return if (ok) {
                        HandoffOutcome.HandedOff
                    } else if (isCancelled()) {
                        HandoffOutcome.Cancelled
                    } else {
                        HandoffOutcome.Failed("Failed to host world")
                    }
                }

                // 5. Wait for chosen holder (or any new holder) to acquire lease & publish transports
                onStatus(HandoffStatus.WaitingHost(chosen.name))
                val waitStartMs = System.currentTimeMillis()
                var connected = false
                while (System.currentTimeMillis() - waitStartMs < HOST_TAKEOVER_TIMEOUT_MS) {
                    if (isCancelled()) return HandoffOutcome.Cancelled
                    val status = leaseManager.status()
                    if (status is LeaseStatus.Alive) {
                        val holder = status.lease.holder
                        val isNewHolder = holder != null && holder.id != observedOldHolderId && holder.id != self.id
                        if (isNewHolder && status.lease.transports.isNotEmpty()) {
                            deleteOwnEntry(backend, cloudId, self.id)
                            ownWritten = false
                            val decision = JoinDecision.Connect(
                                holderName = holder!!.name,
                                transports = JoinPlanner.order(status.lease.transports),
                            )
                            if (onConnect(holder.id, decision)) {
                                connected = true
                                break
                            }
                        }
                    }
                    sleepInterruptibly(POLL_INTERVAL_MS, isCancelled)
                }
                if (connected) {
                    return HandoffOutcome.HandedOff
                }
                if (isCancelled()) return HandoffOutcome.Cancelled

                // 6. Chosen one did not take the lease within 90 s: exclude and repeat step 3
                excludedNames.add(chosen.name)
            }
        } catch (_: InterruptedException) {
            return HandoffOutcome.Cancelled
        } catch (e: Exception) {
            if (isCancelled()) return HandoffOutcome.Cancelled
            return HandoffOutcome.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            if (ownWritten) {
                val wasInterrupted = Thread.interrupted()
                try {
                    deleteOwnEntry(backend, cloudId, self.id)
                } finally {
                    if (wasInterrupted) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }
    }

    private fun readFreshEntries(backend: StorageBackend, cloudId: String, nowMillis: Long): List<HandoffEntry> {
        val prefix = handoffPrefix(cloudId)
        val files = backend.list(prefix)
        val parsed = ArrayList<HandoffEntry>(files.size)
        for (file in files) {
            if (!file.path.endsWith(".json")) continue
            val id = file.path.substringAfterLast('/').removeSuffix(".json")
            if (id.isBlank()) continue
            val versioned = try {
                backend.readSmall(file.path)
            } catch (_: Exception) {
                null
            } ?: continue
            val entry = decodeEntry(id, versioned.bytes) ?: continue
            parsed.add(entry)
        }
        return filterFreshEntries(parsed, nowMillis)
    }

    private fun sleepInterruptibly(totalMillis: Long, isCancelled: () -> Boolean) {
        var remaining = totalMillis
        while (remaining > 0L) {
            if (isCancelled()) throw InterruptedException("Cancelled")
            val chunk = minOf(remaining, 250L)
            Thread.sleep(chunk)
            remaining -= chunk
        }
    }

    private fun extractHead(status: LeaseStatus): String? = when (status) {
        is LeaseStatus.Absent -> null
        is LeaseStatus.Alive -> status.lease.head
        is LeaseStatus.Expired -> status.lease.head
        is LeaseStatus.Handoff -> status.lease.head
        is LeaseStatus.Idle -> status.lease.head
    }
}
