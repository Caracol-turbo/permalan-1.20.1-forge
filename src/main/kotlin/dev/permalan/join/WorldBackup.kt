package dev.permalan.join

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object WorldBackup {
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun zip(levelDir: Path, dest: Path): Long {
        dest.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        val tmp = dest.resolveSibling(dest.fileName.toString() + ".tmp")
        try {
            val files = ArrayList<Path>()
            Files.walk(levelDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { files.add(it) }
            }
            files.sort()
            ZipOutputStream(Files.newOutputStream(tmp)).use { zos ->
                for (file in files) {
                    if (file.fileName.toString() == "session.lock") continue
                    val name = levelDir.relativize(file).joinToString("/") { it.toString() }
                    zos.putNextEntry(ZipEntry(name))
                    Files.newInputStream(file).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            try {
                Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING)
            }
            return Files.size(dest)
        } catch (e: Exception) {
            Files.deleteIfExists(tmp)
            throw e
        }
    }

    fun defaultDest(gameDir: Path, worldName: String, now: LocalDateTime = LocalDateTime.now(), tag: String? = null): Path {
        val safe = worldName
            .map { ch -> if ((ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '.' || ch == '_' || ch == '-') ch else '_' }
            .joinToString("")
            .take(60)
            .ifEmpty { "world" }
        val suffix = if (tag != null) "-$tag" else ""
        return gameDir.resolve("permalan").resolve("backups").resolve("$safe$suffix-${STAMP.format(now)}.zip")
    }
}
