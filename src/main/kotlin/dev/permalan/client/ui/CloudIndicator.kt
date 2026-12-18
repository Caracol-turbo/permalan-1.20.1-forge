package dev.permalan.client.ui

import dev.permalan.compat.currentScreen
import dev.permalan.compat.hudHidden
import dev.permalan.compat.overlayMessage
import dev.permalan.compat.toastSink
import dev.permalan.client.ClientSettings
import dev.permalan.client.HostController
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

object CloudIndicator {
    private const val DONE_HOLD_MS = 2_000L
    private const val FAIL_HOLD_MS = 5_000L
    private const val FADE_MS = 500L
    private const val TOP_MARGIN = 26
    private const val RIGHT_MARGIN = 6
    private const val CLOUD_W = 16
    private const val CLOUD_H = 9

    private enum class Phase { HIDDEN, UPLOADING, DONE, FAILED }

    private data class Snapshot(
        val phase: Phase,
        val percent: Int,
        val holdUntilMs: Long,
        val fadeUntilMs: Long,
    )

    private val hiddenSnapshot = Snapshot(Phase.HIDDEN, 0, 0L, 0L)

    // Immutable snapshot swapped atomically: writers replace it, the HUD frame reads it without a lock.
    private val state = AtomicReference(hiddenSnapshot)

    @JvmStatic
    fun begin() {
        state.set(Snapshot(Phase.UPLOADING, 0, 0L, 0L))
    }

    @JvmStatic
    fun progress(doneBytes: Long, totalBytes: Long) {
        val pct = if (totalBytes > 0L) {
            ((doneBytes * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        } else {
            0
        }
        state.set(Snapshot(Phase.UPLOADING, pct, 0L, 0L))
    }

    @JvmStatic
    fun done() {
        val now = System.currentTimeMillis()
        state.set(Snapshot(Phase.DONE, 100, now + DONE_HOLD_MS, now + DONE_HOLD_MS + FADE_MS))
    }

    @JvmStatic
    fun fail() {
        // Red until the next upload starts (begin()); no fade.
        state.set(Snapshot(Phase.FAILED, 0, Long.MAX_VALUE, Long.MAX_VALUE))
        val mc = Minecraft.getInstance()
        mc.execute {
            if (mc.level != null) {
                // The bar above the hotbar ("action bar").
                mc.overlayMessage(Component.translatable("permalan.indicator.failed_bar"), false)
            } else {
                // The world is already closed (final upload): a toast in the menus.
                net.minecraft.client.gui.components.toasts.SystemToast.add(
                    mc.toastSink,
                    net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                    Component.translatable("permalan.indicator.failed_toast_title"),
                    Component.translatable("permalan.indicator.failed_toast"),
                )
            }
        }
    }


    @JvmStatic
    fun draw(guiGraphics: GuiGraphics) {
        val mc = Minecraft.getInstance()
        if (mc.hudHidden || mc.currentScreen != null) return

        val now = System.currentTimeMillis()
        val s = state.get()
        val snap = if (s.phase == Phase.DONE && now >= s.fadeUntilMs) {
            // Only hide the DONE we saw; if a writer replaced it meanwhile, show the writer's state.
            state.compareAndSet(s, hiddenSnapshot)
            state.get()
        } else {
            s
        }

        val font = mc.font
        val screenWidth = guiGraphics.guiWidth()
        var nextY = TOP_MARGIN

        // Just a small cloud in the corner, no box and no text: it fills with green while uploading,
        // stays green for a moment when done, and turns (and stays) red on failure.
        if (snap.phase != Phase.HIDDEN) {
            val alpha = when (snap.phase) {
                Phase.DONE -> when {
                    now <= snap.holdUntilMs -> 1f
                    now < snap.fadeUntilMs -> ((snap.fadeUntilMs - now).toFloat() / FADE_MS.toFloat()).coerceIn(0f, 1f)
                    else -> 0f
                }
                else -> 1f
            }
            val a = (alpha * 255f).toInt().coerceIn(0, 255)
            if (a > 4) {
                val x = screenWidth - CLOUD_W - RIGHT_MARGIN
                val y = nextY
                val percent = if (snap.phase == Phase.UPLOADING) snap.percent else 100
                drawCloud(guiGraphics, x, y, percent, snap.phase == Phase.FAILED, a)
                nextY = y + CLOUD_H + 4
            }
        }

        if (ClientSettings.debugMode) {
            renderDebugPanel(guiGraphics, font, screenWidth, nextY, now)
        }
    }

    /** 16x9 pixel-art cloud: 'o' = outline, '#' = body (fills bottom-up with the upload progress). */
    private val CLOUD = arrayOf(
        ".....oooo.......",
        "....o####o.ooo..",
        "..oo######o###o.",
        ".o#############o",
        "o##############o",
        "o##############o",
        "o##############o",
        ".o############o.",
        "..oooooooooooo..",
    )
    private const val BODY_TOP = 1
    private const val BODY_ROWS = 7 // rows 1..7 contain body pixels

    private fun argb(alpha: Int, rgb: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (rgb and 0xFFFFFF)

    private fun drawCloud(guiGraphics: GuiGraphics, x: Int, y: Int, percent: Int, failed: Boolean, a: Int) {
        // Fill level in body rows, counted from the bottom; partial rows round up so 1% shows something.
        val level = if (failed) BODY_ROWS else (BODY_ROWS * percent + 99) / 100
        val outline = argb(a * 0xD0 / 255, if (failed) 0x5A1010 else 0x1E2A1E)
        val empty = argb(a * 0x70 / 255, 0xFFFFFF)
        val lightFill = argb(a, if (failed) 0xFF6B6B else 0x7CE87C)
        val darkFill = argb(a, if (failed) 0xD93A3A else 0x3FB24A)
        for ((row, line) in CLOUD.withIndex()) {
            val fromBottom = BODY_TOP + BODY_ROWS - 1 - row
            val filled = fromBottom in 0 until level
            for ((col, ch) in line.withIndex()) {
                val color = when (ch) {
                    'o' -> outline
                    '#' -> when {
                        !filled -> empty
                        row <= BODY_TOP + 2 -> lightFill   // lighter top: a little volume
                        else -> darkFill
                    }
                    else -> continue
                }
                guiGraphics.fill(x + col, y + row, x + col + 1, y + row + 1, color)
            }
        }
    }

    private fun renderDebugPanel(
        guiGraphics: GuiGraphics,
        font: Font,
        screenWidth: Int,
        topY: Int,
        now: Long,
    ) {
        // The HUD draws every frame; the snapshot (players, peers) and the text only change a few times a second.
        if (now - debugLinesAtMs >= DEBUG_REFRESH_MS || now < debugLinesAtMs) {
            debugLines = debugLines(now)
            debugLinesAtMs = now
        }
        val lines = debugLines
        if (lines.isEmpty()) return

        val pad = 4
        val lineH = font.lineHeight + 1
        val maxW = lines.maxOf { font.width(it.first) }
        val panelW = maxW + pad * 2
        val panelH = lines.size * lineH + pad * 2 - 1
        val panelX = screenWidth - panelW - RIGHT_MARGIN

        guiGraphics.fill(panelX, topY, panelX + panelW, topY + panelH, 0x80000000.toInt())
        var y = topY + pad
        for ((text, color) in lines) {
            guiGraphics.drawString(font, text, panelX + pad, y, color, false)
            y += lineH
        }
    }

    private const val DEBUG_REFRESH_MS = 250L
    private var debugLines: List<Pair<String, Int>> = emptyList()
    private var debugLinesAtMs = 0L

    /** The debug panel's lines with their colours; empty when there is nothing to show. */
    private fun debugLines(now: Long): List<Pair<String, Int>> {
        val status = HostController.statusSnapshot()
        if (!status.hosting && status.lastError == null) return emptyList()

        val lines = mutableListOf<Pair<String, Int>>()
        val syncingTag = if (status.syncing) " [syncing]" else ""
        lines.add("PermaLAN Debug (gen=${status.generation ?: "-"})$syncingTag" to 0xFF55FFFF.toInt())
        lines.add("last: ${formatAge(status.lastSyncMillis, now)} | ${formatBytes(status.lastSyncBytes)}" to 0xFFDDDDDD.toInt())
        lines.add("next: ${formatNext(status.nextSyncInMillis)} | transports: ${status.transports.size}" to 0xFFDDDDDD.toInt())
        val playersText = if (status.players.isEmpty()) {
            "-"
        } else {
            status.players.joinToString(", ") { "${it.name}(${it.via})" }
        }
        lines.add("players (${status.players.size}): $playersText" to 0xFFDDDDDD.toInt())
        status.lastError?.let { err ->
            val clipped = if (err.length > 48) err.take(47) + "…" else err
            lines.add("err: $clipped" to 0xFFFF5555.toInt())
        }
        return lines
    }

    private fun formatAge(lastSyncMillis: Long?, now: Long): String {
        if (lastSyncMillis == null) return "-"
        val secs = ((now - lastSyncMillis) / 1000L).coerceAtLeast(0L)
        return when {
            secs < 60L -> "${secs}s"
            secs < 3600L -> "${secs / 60L}m"
            else -> "${secs / 3600L}h"
        }
    }

    private fun formatBytes(bytes: Long?): String {
        if (bytes == null) return "-"
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.ROOT, "%.1f MB", mb)
    }

    private fun formatNext(nextMillis: Long?): String {
        if (nextMillis == null) return "-"
        if (nextMillis <= 0L) return "now"
        val secs = nextMillis / 1000L
        return "${secs / 60L}m${secs % 60L}s"
    }
}
