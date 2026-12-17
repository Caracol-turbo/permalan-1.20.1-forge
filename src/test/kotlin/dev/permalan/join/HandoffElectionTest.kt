package dev.permalan.join

import dev.permalan.cloud.LocalFolderBackend
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HandoffElectionTest {

    @field:TempDir
    lateinit var tempDir: Path

    @Test
    fun `priority hosts are chosen in configured order before random candidates`() {
        val entries = listOf(
            HandoffEntry("id-charlie", "Charlie", t = 1_000L, rnd = Long.MIN_VALUE),
            HandoffEntry("id-bob", "Bob", t = 1_000L, rnd = 500L),
            HandoffEntry("id-alice", "Alice", t = 1_000L, rnd = 999L),
        )
        val chosen = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("Alice", "Bob"),
            excludedNames = emptySet(),
        )
        assertEquals("id-alice", chosen?.id)

        val ordered = HandoffElection.orderCandidates(entries, listOf("Bob", "Alice"))
        assertEquals(listOf("id-bob", "id-alice", "id-charlie"), ordered.map { it.id })
    }

    @Test
    fun `falls back to ascending rnd when no priority hosts match`() {
        val entries = listOf(
            HandoffEntry("id-1", "PlayerA", t = 1_000L, rnd = 42L),
            HandoffEntry("id-2", "PlayerB", t = 1_000L, rnd = -10L),
            HandoffEntry("id-3", "PlayerC", t = 1_000L, rnd = 0L),
        )
        val ordered = HandoffElection.orderCandidates(entries, priorityHosts = listOf("AbsentHost"))
        assertEquals(listOf("id-2", "id-3", "id-1"), ordered.map { it.id })
        assertEquals("id-2", HandoffElection.selectCandidate(entries, listOf("AbsentHost"))?.id)
    }

    @Test
    fun `excluded names are skipped case-insensitively and empty result returns null`() {
        val entries = listOf(
            HandoffEntry("id-alice", "Alice", t = 1_000L, rnd = 100L),
            HandoffEntry("id-bob", "Bob", t = 1_000L, rnd = 50L),
            HandoffEntry("id-charlie", "Charlie", t = 1_000L, rnd = 10L),
        )
        val afterFirstExclude = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("alice", "bob"),
            excludedNames = setOf("ALICE"),
        )
        assertEquals("id-bob", afterFirstExclude?.id)

        val afterSecondExclude = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("alice", "bob"),
            excludedNames = setOf("Alice", "bob"),
        )
        assertEquals("id-charlie", afterSecondExclude?.id)

        val noneLeft = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("alice", "bob"),
            excludedNames = setOf("Alice", "Bob", "Charlie"),
        )
        assertNull(noneLeft)
    }

    @Test
    fun `ties on rnd and priority are broken deterministically`() {
        val entries = listOf(
            HandoffEntry("id-2", "Zed", t = 1_000L, rnd = 7L),
            HandoffEntry("id-3", "Amy", t = 1_000L, rnd = 7L),
            HandoffEntry("id-1", "amy", t = 1_000L, rnd = 7L),
        )
        val ordered = HandoffElection.orderCandidates(entries, priorityHosts = emptyList())
        assertEquals(listOf("id-1", "id-3", "id-2"), ordered.map { it.id })
    }

    @Test
    fun `filterFreshEntries keeps entries within 5 minutes and drops older ones`() {
        val now = 1_000_000L
        val entries = listOf(
            HandoffEntry("fresh", "Fresh", t = now - 60_000L, rnd = 1L),
            HandoffEntry("boundary", "Boundary", t = now - HandoffElection.MAX_ENTRY_AGE_MS, rnd = 2L),
            HandoffEntry("stale", "Stale", t = now - HandoffElection.MAX_ENTRY_AGE_MS - 1L, rnd = 3L),
        )
        val kept = HandoffElection.filterFreshEntries(entries, now)
        assertEquals(listOf("fresh", "boundary"), kept.map { it.id })
    }

    @Test
    fun `encode and decode handoff payload roundtrips and rejects invalid json`() {
        val encoded = HandoffElection.encodePayload("Alice", 123456L, -99L)
        val decoded = HandoffElection.decodeEntry("uuid-1", encoded)
        assertNotNull(decoded)
        assertEquals(HandoffEntry("uuid-1", "Alice", 123456L, -99L), decoded)

        assertNull(HandoffElection.decodeEntry("uuid-2", "{bad".toByteArray()))
        assertNull(HandoffElection.decodeEntry("uuid-3", """{"name":"","t":1,"rnd":2}""".toByteArray()))
    }

    @Test
    fun `cleanupExpiredEntries deletes entries older than 10 minutes only`() {
        val now = 2_000_000L
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { now }
        val cloudId = "cloud-1"
        val oldPath = HandoffElection.entryPath(cloudId, "old")
        val freshPath = HandoffElection.entryPath(cloudId, "fresh")
        backend.writeIfMatch(
            oldPath,
            HandoffElection.encodePayload("Old", now - HandoffElection.CLEANUP_MAX_AGE_MS - 1L, 1L),
            null,
        )
        backend.writeIfMatch(
            freshPath,
            HandoffElection.encodePayload("Fresh", now - 60_000L, 2L),
            null,
        )

        HandoffElection.cleanupExpiredEntries(backend, cloudId, now)

        assertNull(backend.readSmall(oldPath))
        assertNotNull(backend.readSmall(freshPath))
    }
}
