package dev.permalan.world

import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import dev.permalan.cloud.LocalFolderBackend
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdentityRulesTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-identities"

    @Test
    fun `json round trip preserves all fields including mojang uuids and nulls`() {
        val alexUuid = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val alexMojang = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val bobUuid = UUID.fromString("33333333-3333-3333-8333-333333333333")

        val original = IdentitiesFile(
            v = 1,
            players = mapOf(
                "alex" to IdentityEntry(
                    name = "Alex",
                    uuid = alexUuid,
                    mojang = alexMojang,
                    first = 1_797_400_000_000L,
                ),
                "bob" to IdentityEntry(
                    name = "Bob",
                    uuid = bobUuid,
                    mojang = null,
                    first = 1_797_400_123_456L,
                ),
            ),
        )

        val bytes = IdentitiesCodec.toJson(original)
        val decoded = IdentitiesCodec.fromJson(bytes)
        assertEquals(original, decoded)
    }

    @Test
    fun `fromJson ignores unknown fields and invalid entries`() {
        val validUuid = "11111111-1111-4111-8111-111111111111"
        val json = """
            {
              "v": 1,
              "extraTopLevel": true,
              "players": {
                "Alex": {
                  "name": "Alex",
                  "uuid": "$validUuid",
                  "mojang": null,
                  "first": 12345,
                  "pub": "future-ed25519-key"
                },
                "broken": {
                  "name": "Broken",
                  "uuid": "not-a-uuid"
                }
              }
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val decoded = IdentitiesCodec.fromJson(json)
        assertEquals(1, decoded.players.size)
        val alex = decoded.players["alex"]
        assertNotNull(alex)
        assertEquals("Alex", alex.name)
        assertEquals(UUID.fromString(validUuid), alex.uuid)
        assertNull(alex.mojang)
        assertEquals(12345L, alex.first)
    }

    @Test
    fun `lookup creates new entry when absent and preserves profile properties`() {
        val offlineId = UUID.fromString("33333333-3333-3333-8333-333333333333")
        val incomingOffline = profileWithTextures(offlineId, "Steve", "off-tex")

        val res1 = IdentityRules.resolve(IdentitiesFile(), incomingOffline, premium = false, nowMillis = 5000L)
        assertTrue(res1.changed)
        assertEquals(offlineId, res1.profile.id)
        assertEquals("Steve", res1.profile.name)
        assertEquals("off-tex", res1.profile.properties.get("textures").first().value)
        assertEquals(
            IdentityEntry("Steve", offlineId, mojang = null, first = 5000L),
            res1.file.players["steve"],
        )

        val mojangId = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val incomingPremium = profileWithTextures(mojangId, "Alex", "mojang-tex")

        val res2 = IdentityRules.resolve(res1.file, incomingPremium, premium = true, nowMillis = 6000L)
        assertTrue(res2.changed)
        assertEquals(mojangId, res2.profile.id)
        assertEquals("Alex", res2.profile.name)
        assertEquals("mojang-tex", res2.profile.properties.get("textures").first().value)
        assertEquals(
            IdentityEntry("Alex", mojangId, mojang = mojangId, first = 6000L),
            res2.file.players["alex"],
        )
    }

    @Test
    fun `lookup preserves canonical uuid when switching between offline and online modes`() {
        val offlineId = UUID.fromString("33333333-3333-3333-8333-333333333333")
        val mojangId = UUID.fromString("44444444-4444-4444-8444-444444444444")

        // First seen in offline mode -> canonical uuid is offlineId
        val first = IdentityRules.resolve(
            IdentitiesFile(),
            GameProfile(offlineId, "PlayerOne"),
            premium = false,
            nowMillis = 1000L,
        )

        // World switches to online mode -> PlayerOne logs in with Mojang UUID and skin textures
        val onlineProfile = profileWithTextures(mojangId, "PlayerOne", "skin-value")
        val second = IdentityRules.resolve(first.file, onlineProfile, premium = true, nowMillis = 2000L)
        assertTrue(second.changed)
        assertEquals(offlineId, second.profile.id)
        assertEquals("PlayerOne", second.profile.name)
        assertEquals("skin-value", second.profile.properties.get("textures").first().value)
        assertEquals(offlineId, second.file.players["playerone"]?.uuid)
        assertEquals(mojangId, second.file.players["playerone"]?.mojang)

        // World switches back to offline mode -> still gets canonical offlineId
        val third = IdentityRules.resolve(
            second.file,
            GameProfile(offlineId, "PlayerOne"),
            premium = false,
            nowMillis = 3000L,
        )
        assertFalse(third.changed)
        assertEquals(offlineId, third.profile.id)
    }

    @Test
    fun `lookup matches premium rename by mojang uuid, updates name, and keeps canonical uuid`() {
        val canonicalId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val mojangId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val initial = IdentitiesFile(
            v = 1,
            players = mapOf(
                "oldname" to IdentityEntry(
                    name = "OldName",
                    uuid = canonicalId,
                    mojang = mojangId,
                    first = 1000L,
                ),
            ),
        )

        val renamedProfile = profileWithTextures(mojangId, "NewName", "new-skin")
        val res = IdentityRules.resolve(initial, renamedProfile, premium = true, nowMillis = 2000L)
        assertTrue(res.changed)
        assertEquals(canonicalId, res.profile.id)
        assertEquals("NewName", res.profile.name)
        assertEquals("new-skin", res.profile.properties.get("textures").first().value)
        assertEquals(1, res.file.players.size)
        assertNull(res.file.players["oldname"])
        assertEquals(
            IdentityEntry(name = "NewName", uuid = canonicalId, mojang = mojangId, first = 1000L),
            res.file.players["newname"],
        )

        // Subsequent offline login under the new name also keeps canonicalId
        val offlineAfterRename = IdentityRules.resolve(
            res.file,
            GameProfile(UUID.randomUUID(), "NewName"),
            premium = false,
            nowMillis = 3000L,
        )
        assertFalse(offlineAfterRename.changed)
        assertEquals(canonicalId, offlineAfterRename.profile.id)
    }

    @Test
    fun `lookup is case-insensitive on player name`() {
        val aliceId = UUID.fromString("55555555-5555-3555-8555-555555555555")
        val initial = IdentityRules.resolve(
            IdentitiesFile(),
            GameProfile(aliceId, "Alice"),
            premium = false,
            nowMillis = 1000L,
        ).file

        val lowerIncoming = profileWithTextures(UUID.randomUUID(), "alice", "tex-lower")
        val resLower = IdentityRules.resolve(initial, lowerIncoming, premium = false, nowMillis = 2000L)
        assertFalse(resLower.changed)
        assertEquals(aliceId, resLower.profile.id)
        assertEquals("alice", resLower.profile.name)
        assertEquals("tex-lower", resLower.profile.properties.get("textures").first().value)

        val upperIncoming = GameProfile(UUID.randomUUID(), "ALICE")
        val resUpper = IdentityRules.resolve(resLower.file, upperIncoming, premium = false, nowMillis = 3000L)
        assertFalse(resUpper.changed)
        assertEquals(aliceId, resUpper.profile.id)
        assertEquals("ALICE", resUpper.profile.name)
    }

    @Test
    fun `merge takes union of entries and never overwrites existing canonical uuid`() {
        val aliceUuid1 = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val aliceUuid2 = UUID.fromString("99999999-9999-4999-8999-999999999999")
        val bobUuid = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val charlieUuid = UUID.fromString("33333333-3333-4333-8333-333333333333")

        val existing = IdentitiesFile(
            v = 1,
            players = mapOf(
                "alice" to IdentityEntry("Alice", aliceUuid1, mojang = null, first = 100L),
                "bob" to IdentityEntry("Bob", bobUuid, mojang = bobUuid, first = 200L),
            ),
        )
        val incoming = IdentitiesFile(
            v = 1,
            players = mapOf(
                "alice" to IdentityEntry("Alice", aliceUuid2, mojang = aliceUuid2, first = 300L),
                "charlie" to IdentityEntry("Charlie", charlieUuid, mojang = null, first = 400L),
            ),
        )

        val merged = IdentityRules.merge(existing, incoming)
        assertEquals(3, merged.players.size)
        assertEquals(aliceUuid1, merged.players["alice"]?.uuid)
        assertEquals(aliceUuid2, merged.players["alice"]?.mojang)
        assertEquals(bobUuid, merged.players["bob"]?.uuid)
        assertEquals(charlieUuid, merged.players["charlie"]?.uuid)
    }

    @Test
    fun `registry resolves cas conflict by merging union of entries with LocalFolderBackend`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir, clock = { 1_000_000L })

        val regA = IdentityRegistry(backend, cloudId, clock = { 1000L }, autoSave = false)
        val regB = IdentityRegistry(backend, cloudId, clock = { 2000L }, autoSave = false)

        assertTrue(regA.load())
        assertTrue(regB.load())

        val aliceUuid = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val aliceConflictUuid = UUID.fromString("99999999-9999-4999-8999-999999999999")
        val bobUuid = UUID.fromString("22222222-2222-4222-8222-222222222222")

        // Writer A records Alice and flushes first (etag null -> etag1)
        regA.resolve(GameProfile(aliceUuid, "Alice"), premium = true)
        assertTrue(regA.flush())

        // Writer B still holds stale null etag, records Alice with a different UUID AND Bob, then flushes
        regB.resolve(GameProfile(aliceConflictUuid, "Alice"), premium = false)
        regB.resolve(GameProfile(bobUuid, "Bob"), premium = false)
        assertTrue(regB.flush())

        // Verify cloud file has union of Alice (with A's canonical UUID preserved) and Bob
        val versioned = backend.readSmall("worlds/$cloudId/identities.json")
        assertNotNull(versioned)
        val persisted = IdentitiesCodec.fromJson(versioned.bytes)
        assertEquals(2, persisted.players.size)
        assertEquals(aliceUuid, persisted.players["alice"]?.uuid)
        assertEquals(aliceUuid, persisted.players["alice"]?.mojang)
        assertEquals(bobUuid, persisted.players["bob"]?.uuid)
    }

    @Test
    fun `pub survives a json round trip`() {
        val alexUuid = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val bobUuid = UUID.fromString("33333333-3333-3333-8333-333333333333")
        val pub = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA="
        val original = IdentitiesFile(
            v = 1,
            players = mapOf(
                "alex" to IdentityEntry(name = "Alex", uuid = alexUuid, mojang = null, first = 12345L, pub = pub),
                "bob" to IdentityEntry(name = "Bob", uuid = bobUuid, mojang = bobUuid, first = 67890L, pub = null),
            ),
        )

        val decoded = IdentitiesCodec.fromJson(IdentitiesCodec.toJson(original))
        assertEquals(original, decoded)
        assertEquals(pub, decoded.players["alex"]?.pub)
        assertNull(decoded.players["bob"]?.pub)
    }

    @Test
    fun `merge keeps pub preferring existing`() {
        val aliceUuid1 = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val aliceUuid2 = UUID.fromString("99999999-9999-4999-8999-999999999999")
        val bobUuid = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val existing = IdentitiesFile(
            v = 1,
            players = mapOf(
                "alice" to IdentityEntry("Alice", aliceUuid1, mojang = null, first = 100L, pub = "existing-pub"),
                "bob" to IdentityEntry("Bob", bobUuid, mojang = bobUuid, first = 200L, pub = null),
            ),
        )
        val incoming = IdentitiesFile(
            v = 1,
            players = mapOf(
                "alice" to IdentityEntry("Alice", aliceUuid2, mojang = aliceUuid2, first = 300L, pub = "incoming-pub"),
                "bob" to IdentityEntry("Bob", bobUuid, mojang = bobUuid, first = 400L, pub = "bob-pub"),
            ),
        )

        val merged = IdentityRules.merge(existing, incoming)
        assertEquals("existing-pub", merged.players["alice"]?.pub)
        assertEquals("bob-pub", merged.players["bob"]?.pub)
    }

    private fun profileWithTextures(id: UUID, name: String, textureValue: String): GameProfile {
        val profile = GameProfile(id, name)
        profile.properties.put("textures", Property("textures", textureValue, "sig-$textureValue"))
        return profile
    }
}
