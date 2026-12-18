package dev.permalan.sync

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator

object StagingMirror {
    data class MirrorStats(val copied: Int, val deleted: Int, val unchanged: Int, val bytesCopied: Long)

    /** Makes `staging` an exact copy of `world` (recursively), copying only files whose size or
     *  lastModifiedTime differ, deleting files/dirs in staging that no longer exist in world.
     *  Skips `session.lock`. Copies with COPY_ATTRIBUTES + REPLACE_EXISTING so mtimes match next time. */
    fun mirror(world: Path, staging: Path): MirrorStats {
        Files.createDirectories(staging)

        val worldDirs = HashSet<Path>()
        val worldFiles = HashSet<Path>()

        var copied = 0
        var deleted = 0
        var unchanged = 0
        var bytesCopied = 0L

        Files.walk(world).use { stream ->
            stream.forEach { src ->
                if (src == world) return@forEach
                val rel = world.relativize(src)
                if (Files.isDirectory(src)) {
                    worldDirs.add(rel)
                    val dstDir = staging.resolve(rel)
                    if (Files.isRegularFile(dstDir)) {
                        Files.delete(dstDir)
                        deleted++
                    }
                    Files.createDirectories(dstDir)
                    return@forEach
                }
                if (!Files.isRegularFile(src)) return@forEach
                if (src.fileName.toString() == "session.lock") return@forEach

                worldFiles.add(rel)
                val dst = staging.resolve(rel)
                if (Files.isDirectory(dst)) {
                    deleteRecursively(dst)
                }

                val srcSize = Files.size(src)
                val srcMtime = Files.getLastModifiedTime(src)
                val same = Files.isRegularFile(dst) &&
                    Files.size(dst) == srcSize &&
                    // Millisecond precision: a copy keeps fewer timestamp digits on some filesystems
                    // (Linux stores microseconds), and exact equality would recopy every file each time.
                    Files.getLastModifiedTime(dst).toMillis() == srcMtime.toMillis()

                if (same) {
                    unchanged++
                } else {
                    dst.parent?.let { Files.createDirectories(it) }
                    Files.copy(src, dst, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING)
                    copied++
                    bytesCopied += srcSize
                }
            }
        }

        val toDelete = Files.walk(staging).use { stream ->
            stream.filter { it != staging }
                .sorted(Comparator.reverseOrder())
                .toList()
        }
        for (dst in toDelete) {
            val rel = staging.relativize(dst)
            if (Files.isDirectory(dst)) {
                if (rel !in worldDirs) {
                    Files.deleteIfExists(dst)
                }
            } else {
                if (rel !in worldFiles) {
                    if (Files.deleteIfExists(dst)) {
                        deleted++
                    }
                }
            }
        }

        return MirrorStats(copied = copied, deleted = deleted, unchanged = unchanged, bytesCopied = bytesCopied)
    }

    private fun deleteRecursively(dir: Path) {
        if (!Files.exists(dir)) return
        Files.walk(dir).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}
