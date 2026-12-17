package dev.permalan.skins

import com.google.gson.JsonParser
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkinStoreTest {

    @field:TempDir
    lateinit var root: Path

    private val cloudId = "world-skins"

    private class RecordingBackend(
        private val delegate: StorageBackend,
        var injectConflicts: Int = 0,
    ) : StorageBackend by delegate {
        val uploads = ArrayList<String>()
        var writeCalls = 0

        override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
            uploads.add(path)
            delegate.upload(path, file, progress)
        }

        override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
            writeCalls++
            if (injectConflicts > 0) {
                injectConflicts--
                return CasResult.Conflict(expectedEtag)
            }
            return delegate.writeIfMatch(path, bytes, expectedEtag)
        }
    }

    private fun backend(): RecordingBackend = RecordingBackend(LocalFolderBackend(root, 10L shl 20))

    private fun bytes(seed: Int, size: Int = 300): ByteArray = ByteArray(size) { ((it + seed) % 256).toByte() }

    @Test
    fun emptyIndex() {
        val store = SkinStore(backend(), cloudId)
        assertTrue(store.loadIndex().isEmpty())
    }

    @Test
    fun putThenLoadAndReadPng() {
        val backend = backend()
        val store = SkinStore(backend, cloudId)
        val png = bytes(1)
        val sha = SkinValidator.sha256Hex(png)
        val choice = SkinChoice("mojang:Steve", "slim", sha)

        store.put("Steve", choice, png)

        val index = store.loadIndex()
        assertEquals(mapOf("steve" to choice), index)
        assertContentEquals(png, store.png(sha))
        assertEquals(listOf("worlds/$cloudId/skins/$sha.png"), backend.uploads)

        val raw = backend.readSmall("worlds/$cloudId/skins.json") ?: error("index missing")
        val json = JsonParser.parseString(String(raw.bytes, StandardCharsets.UTF_8)).asJsonObject
        assertEquals(1, json.get("v").asInt)
        val player = json.getAsJsonObject("players").getAsJsonObject("steve")
        assertEquals("mojang:Steve", player.get("source").asString)
        assertEquals("slim", player.get("model").asString)
        assertEquals(sha, player.get("sha256").asString)
    }

    @Test
    fun duplicateBlobIsNotUploadedTwice() {
        val backend = backend()
        val store = SkinStore(backend, cloudId)
        val png = bytes(2)
        val sha = SkinValidator.sha256Hex(png)
        val choice = SkinChoice("url:https://example.com/a.png", "classic", sha)

        store.put("alex", choice, png)
        store.put("Sam", choice, png)

        assertEquals(1, backend.uploads.size)
        assertEquals(setOf("alex", "sam"), store.loadIndex().keys)
        assertContentEquals(png, store.png(sha))
    }

    @Test
    fun overwriteAndRemove() {
        val store = SkinStore(backend(), cloudId)
        val pngA = bytes(3)
        val shaA = SkinValidator.sha256Hex(pngA)
        val pngB = bytes(4)
        val shaB = SkinValidator.sha256Hex(pngB)

        store.put("Alex", SkinChoice("mojang:Alex", "classic", shaA), pngA)
        store.put("Alex", SkinChoice("url:https://example.com/b.png", "slim", shaB), pngB)
        assertEquals(SkinChoice("url:https://example.com/b.png", "slim", shaB), store.loadIndex()["alex"])
        assertContentEquals(pngA, store.png(shaA))
        assertContentEquals(pngB, store.png(shaB))

        store.remove("ALEX")
        assertTrue(store.loadIndex().isEmpty())
        assertNull(store.png(SkinValidator.sha256Hex(bytes(99))))
    }

    @Test
    fun pngAbsentIsNull() {
        val store = SkinStore(backend(), cloudId)
        assertNull(store.png("0".repeat(64)))
        assertNull(store.png("not-a-sha"))
    }

    @Test
    fun casConflictIsRetried() {
        val backend = backend()
        backend.injectConflicts = 1
        val store = SkinStore(backend, cloudId)
        val png = bytes(5)
        val sha = SkinValidator.sha256Hex(png)
        val choice = SkinChoice("mojang:Retry", "classic", sha)

        store.put("Retry", choice, png)

        assertEquals(2, backend.writeCalls)
        assertEquals(choice, store.loadIndex()["retry"])
    }

    @Test
    fun independentStoresShareStateThroughBackend() {
        val backend = backend()
        val first = SkinStore(backend, cloudId)
        val second = SkinStore(backend, cloudId)
        val png = bytes(6)
        val sha = SkinValidator.sha256Hex(png)
        val choice = SkinChoice("mojang:Shared", "slim", sha)

        first.put("Shared", choice, png)
        assertEquals(choice, second.loadIndex()["shared"])
        assertNotNull(second.png(sha))
        assertContentEquals(png, second.png(sha))
    }
}
