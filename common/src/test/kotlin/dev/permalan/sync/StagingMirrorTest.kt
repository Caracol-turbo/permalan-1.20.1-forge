package dev.permalan.sync

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StagingMirrorTest {

    @TempDir
    lateinit var tmp: Path

    @Test
    fun `first mirror copies all and skips session lock`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("region"))
        Files.createDirectories(world.resolve("playerdata"))

        val levelBytes = byteArrayOf(1, 2, 3, 4, 5)
        val regionBytes = byteArrayOf(10, 20, 30)
        val playerBytes = byteArrayOf(42, 43)
        Files.write(world.resolve("level.dat"), levelBytes)
        Files.write(world.resolve("region/r.0.0.mca"), regionBytes)
        Files.write(world.resolve("playerdata/a.dat"), playerBytes)
        Files.write(world.resolve("session.lock"), byteArrayOf(9, 9, 9))

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(3, stats.copied)
        assertEquals(0, stats.deleted)
        assertEquals(0, stats.unchanged)
        assertEquals((levelBytes.size + regionBytes.size + playerBytes.size).toLong(), stats.bytesCopied)
        assertTrue(Files.readAllBytes(staging.resolve("level.dat")).contentEquals(levelBytes))
        assertTrue(Files.readAllBytes(staging.resolve("region/r.0.0.mca")).contentEquals(regionBytes))
        assertTrue(Files.readAllBytes(staging.resolve("playerdata/a.dat")).contentEquals(playerBytes))
        assertTrue(Files.notExists(staging.resolve("session.lock")))
    }

    @Test
    fun `second mirror with no changes copies zero`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("data"))
        Files.write(world.resolve("level.dat"), byteArrayOf(1, 2, 3))
        Files.write(world.resolve("data/raids.dat"), byteArrayOf(4, 5, 6, 7))

        StagingMirror.mirror(world, staging)
        val second = StagingMirror.mirror(world, staging)

        assertEquals(0, second.copied)
        assertEquals(0, second.deleted)
        assertEquals(2, second.unchanged)
        assertEquals(0L, second.bytesCopied)
    }

    @Test
    fun `modified file is copied`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world)
        val level = world.resolve("level.dat")
        val other = world.resolve("other.dat")
        Files.write(level, byteArrayOf(1, 2, 3))
        Files.write(other, byteArrayOf(8, 9))

        StagingMirror.mirror(world, staging)

        val updated = byteArrayOf(1, 2, 3, 4, 5, 6)
        Files.write(level, updated)
        val oldTime = Files.getLastModifiedTime(level).toMillis()
        Files.setLastModifiedTime(level, FileTime.fromMillis(oldTime + 2_000L))

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(1, stats.copied)
        assertEquals(0, stats.deleted)
        assertEquals(1, stats.unchanged)
        assertEquals(updated.size.toLong(), stats.bytesCopied)
        assertTrue(Files.readAllBytes(staging.resolve("level.dat")).contentEquals(updated))
    }

    @Test
    fun `deleted file and empty dir are removed`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("extra/sub"))
        Files.write(world.resolve("level.dat"), byteArrayOf(1, 2))
        Files.write(world.resolve("extra/sub/old.dat"), byteArrayOf(3, 4, 5))

        StagingMirror.mirror(world, staging)
        assertTrue(Files.exists(staging.resolve("extra/sub/old.dat")))

        Files.delete(world.resolve("extra/sub/old.dat"))
        Files.delete(world.resolve("extra/sub"))
        Files.delete(world.resolve("extra"))

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(0, stats.copied)
        assertEquals(1, stats.deleted)
        assertEquals(1, stats.unchanged)
        assertTrue(Files.notExists(staging.resolve("extra/sub/old.dat")))
        assertTrue(Files.notExists(staging.resolve("extra/sub")))
        assertTrue(Files.notExists(staging.resolve("extra")))
        assertTrue(Files.exists(staging.resolve("level.dat")))
    }
}
