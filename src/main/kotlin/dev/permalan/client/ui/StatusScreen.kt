package dev.permalan.client.ui

import dev.hopline.HookRegistration
import dev.hopline.compat.show
import dev.hopline.compat.copiedText
import dev.hopline.compat.openLink
import dev.hopline.compat.currentScreen
import dev.hopline.update.UpdateChecker
import dev.permalan.client.ClientSettings
import dev.permalan.client.HostController
import dev.permalan.client.StatusSnapshot
import dev.permalan.lease.Transport
import dev.hopline.p2p.P2pDiagnostics
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import java.util.Locale

class StatusScreen(
    private val parent: Screen?,
) : PermaLanScreen(Component.translatable("permalan.status.title")) {

    private sealed class FreeSpaceState {
        data object Loading : FreeSpaceState()
        data class Loaded(val freeBytes: Long?, val totalBytes: Long?) : FreeSpaceState()
    }

    private var snapshot: StatusSnapshot = HostController.statusSnapshot()
    private var freeSpaceState: FreeSpaceState = FreeSpaceState.Loading
    private var freeSpaceRequested: Boolean = false
    private var lastRefreshMs: Long = 0L
    private var copiedUntilMs: Long = 0L

    // The invite is read from the store files on disk, so it is only recomputed when the
    // hosting session changes, not on every snapshot refresh. The copy button still reads it fresh.
    private var inviteKey: Triple<Boolean, String?, String?>? = null
    private var inviteAvailable: Boolean = false

    private var copyButton: Button? = null
    private var debugButton: Button? = null
    private var updateListener: HookRegistration? = null

    override fun init() {
        // Rebuild when the background update check finishes or a version is ignored.
        if (updateListener == null) {
            updateListener = UpdateChecker.addListener {
                if (Minecraft.getInstance().currentScreen === this) rebuildWidgets()
            }
        }
        refreshSnapshot()
        if (!freeSpaceRequested) {
            freeSpaceRequested = true
            if (snapshot.hosting) {
                HostController.fetchFreeSpace { freeBytes, totalBytes ->
                    freeSpaceState = FreeSpaceState.Loaded(freeBytes, totalBytes)
                }
            } else {
                freeSpaceState = FreeSpaceState.Loaded(null, null)
            }
        }

        val ctx = HostController.settingsContext()
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.settings.open")) {
                Minecraft.getInstance().show(
                    dev.permalan.client.ui.WorldSettingsScreen(this, ctx.backend, ctx.cloudId, ctx.server, ctx.server != null && ctx.cloudId != null)
                )
            }.bounds(width / 2 - 152, height - 52, 150, 20).build(),
        )
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.backups.open")) {
                dev.permalan.client.Backups.open(this)
            }.bounds(width / 2 + 2, height - 52, 150, 20).build(),
        )

        val btnY = height - 28
        val totalBtnWidth = COPY_BTN_WIDTH + BTN_GAP + DEBUG_BTN_WIDTH + BTN_GAP + BACK_BTN_WIDTH
        val startX = (width - totalBtnWidth) / 2

        val copyBtn = Button.builder(copyButtonLabel()) {
            val invite = extractCopyValue(HostController.inviteChatLine())
            if (invite != null) {
                Minecraft.getInstance().keyboardHandler.clipboard = invite
                copiedUntilMs = System.currentTimeMillis() + COPIED_FEEDBACK_MS
                copyButton?.message = copyButtonLabel()
            }
        }.bounds(startX, btnY, COPY_BTN_WIDTH, BUTTON_HEIGHT).build()
        copyBtn.active = snapshot.hosting && inviteAvailable
        copyButton = copyBtn
        addRenderableWidget(copyBtn)

        val debugBtn = Button.builder(debugButtonLabel()) {
            ClientSettings.debugMode = !ClientSettings.debugMode
            debugButton?.message = debugButtonLabel()
        }.bounds(startX + COPY_BTN_WIDTH + BTN_GAP, btnY, DEBUG_BTN_WIDTH, BUTTON_HEIGHT).build()
        debugButton = debugBtn
        addRenderableWidget(debugBtn)

        addRenderableWidget(
            Button.builder(Component.translatable("gui.back")) {
                onClose()
            }.bounds(startX + COPY_BTN_WIDTH + BTN_GAP + DEBUG_BTN_WIDTH + BTN_GAP, btnY, BACK_BTN_WIDTH, BUTTON_HEIGHT).build(),
        )

        addNoticeButtons()
    }

    /** One notice line and three buttons (What's new, Modrinth page, Ignore this version) per update. */
    private fun addNoticeButtons() {
        val notices = orderedUpdateNotices()
        if (notices.isEmpty()) return
        val panelW = minOf(MAX_PANEL_WIDTH, width - PANEL_MARGIN * 2).coerceAtLeast(200)
        val panelLeft = width / 2 - panelW / 2
        val innerWidth = panelW - PANEL_PAD * 2
        val btnW = ((innerWidth - NOTICE_GAP * 2) / 3).coerceIn(40, NOTICE_BTN_MAX_WIDTH)
        val startX = panelLeft + (panelW - (btnW * 3 + NOTICE_GAP * 2)) / 2
        for ((index, update) in notices.withIndex()) {
            val btnY = noticeTop(index) + font.lineHeight + 2
            addRenderableWidget(
                Button.builder(Component.translatable("hopline.update.notes")) {
                    openLink(update.release.url)
                }.bounds(startX, btnY, btnW, BUTTON_HEIGHT).build(),
            )
            addRenderableWidget(
                Button.builder(Component.translatable("hopline.update.modrinth")) {
                    openLink(update.modrinthUrl)
                }.bounds(startX + btnW + NOTICE_GAP, btnY, btnW, BUTTON_HEIGHT).build(),
            )
            addRenderableWidget(
                Button.builder(Component.translatable("hopline.update.ignore")) {
                    UpdateChecker.dismiss(update.modId, update.release.version)
                    rebuildWidgets()
                }.bounds(startX + (btnW + NOTICE_GAP) * 2, btnY, btnW, BUTTON_HEIGHT).build(),
            )
        }
    }

    private fun noticeTop(index: Int): Int = PANEL_TOP + PANEL_PAD + index * NOTICE_BLOCK_HEIGHT

    override fun tick() {
        val now = System.currentTimeMillis()
        if (copiedUntilMs > 0L && now >= copiedUntilMs) {
            copiedUntilMs = 0L
            copyButton?.message = copyButtonLabel()
        }
        if (now - lastRefreshMs >= REFRESH_INTERVAL_MS) {
            refreshSnapshot()
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)

        val centerX = width / 2
        val panelW = minOf(MAX_PANEL_WIDTH, width - PANEL_MARGIN * 2).coerceAtLeast(200)
        val panelLeft = centerX - panelW / 2
        val panelTop = PANEL_TOP
        val panelBottom = height - 60

        guiGraphics.drawCenteredString(font, title.copy().append(" " + dev.permalan.PermaLan.modVersion()), centerX, 12, UiStyle.TEXT)
        guiGraphics.fill(panelLeft, panelTop, panelLeft + panelW, panelBottom, 0x60000000)
        guiGraphics.renderOutline(panelLeft, panelTop, panelW, panelBottom - panelTop, 0x60FFFFFF)

        val x = panelLeft + PANEL_PAD
        val innerWidth = panelW - PANEL_PAD * 2
        val lineHeight = font.lineHeight + 3

        // Update notices sit at the top of the panel; the sections below start after them.
        val notices = orderedUpdateNotices()
        for ((index, update) in notices.withIndex()) {
            guiGraphics.drawCenteredString(
                font,
                Component.literal(clipText(updateNoticeText(update).string, innerWidth)),
                centerX,
                noticeTop(index),
                COLOR_NOTICE,
            )
        }
        val startY = noticeTop(notices.size)

        val snap = snapshot
        if (!snap.hosting) {
            val msg = Component.translatable("permalan.status.not_hosting")
            val msgY = if (notices.isEmpty()) (panelTop + panelBottom - font.lineHeight) / 2 else startY + 2
            guiGraphics.drawCenteredString(font, msg, centerX, msgY, 0xFFAAAAAA.toInt())
            return
        }

        val errLines = buildList {
            snap.lastError?.let { add(Component.translatable("permalan.status.error").append(": ").append(it).string) }
            dev.permalan.client.ExitSync.lastExitError?.let {
                add(Component.translatable("permalan.status.exit_error", it).string)
            }
        }
        val errBlockHeight = if (errLines.isEmpty()) 0 else errLines.size * lineHeight + 4
        val errTop = panelBottom - PANEL_PAD - errBlockHeight
        val contentLimit = if (errLines.isEmpty()) panelBottom - PANEL_PAD else errTop - 2

        if (innerWidth >= TWO_COLUMN_MIN_INNER_WIDTH) {
            val colW = (innerWidth - COLUMN_GAP) / 2
            val left = ColumnDrawer(guiGraphics, x, colW, contentLimit, lineHeight, startY)
            drawWorldSection(left, snap)
            left.y += SECTION_GAP
            drawPlayersSection(left, snap)

            val right = ColumnDrawer(guiGraphics, x + colW + COLUMN_GAP, colW, contentLimit, lineHeight, startY)
            drawConnectionSection(right, snap)
        } else {
            val single = ColumnDrawer(guiGraphics, x, innerWidth, contentLimit, lineHeight, startY)
            // Players first: the connection details are the part that may not fit.
            drawWorldSection(single, snap)
            single.y += SECTION_GAP
            drawPlayersSection(single, snap)
            single.y += SECTION_GAP
            drawConnectionSection(single, snap)
        }

        if (errLines.isNotEmpty()) {
            guiGraphics.fill(x, errTop, x + innerWidth, errTop + errBlockHeight, 0x50FF5555)
            var errY = errTop + 2
            for (line in errLines) {
                guiGraphics.drawString(font, clipText(line, innerWidth), x, errY, COLOR_BAD, false)
                errY += lineHeight
            }
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    override fun removed() {
        updateListener?.close()
        updateListener = null
        super.removed()
    }

    private fun refreshInviteAvailability() {
        val key = Triple(snapshot.hosting, HostController.inviteLevelId(), snapshot.worldName)
        if (key == inviteKey) return
        inviteKey = key
        inviteAvailable = snapshot.hosting && extractCopyValue(HostController.inviteChatLine()) != null
    }

    private fun refreshSnapshot() {
        snapshot = HostController.statusSnapshot()
        lastRefreshMs = System.currentTimeMillis()
        refreshInviteAvailability()
        copyButton?.active = snapshot.hosting && inviteAvailable
        if (snapshot.hosting && freeSpaceState is FreeSpaceState.Loaded && !freeSpaceRequested) {
            freeSpaceRequested = true
            HostController.fetchFreeSpace { freeBytes, totalBytes ->
                freeSpaceState = FreeSpaceState.Loaded(freeBytes, totalBytes)
            }
        }
    }

    private inner class ColumnDrawer(
        private val gg: GuiGraphics,
        private val x: Int,
        private val width: Int,
        val limit: Int,
        val lineHeight: Int,
        var y: Int,
    ) {
        private val itemX: Int get() = x + ITEM_INDENT
        private val itemWidth: Int get() = (width - ITEM_INDENT).coerceAtLeast(1)

        fun fits(): Boolean = y + lineHeight <= limit

        fun sectionHeader(text: String) {
            if (!fits()) return
            gg.drawString(font, clipText(text, width), x, y, COLOR_HEADER, false)
            y += font.lineHeight + 2
        }

        fun item(labelKey: String, value: String, valueColor: Int = COLOR_VALUE) {
            if (!fits()) return
            val label = Component.translatable(labelKey).append(": ")
            val labelW = font.width(label)
            gg.drawString(font, clipText(label.string, itemWidth), itemX, y, COLOR_LABEL, false)
            val clipped = clipText(value, (itemWidth - labelW).coerceAtLeast(0))
            gg.drawString(font, clipped, itemX + labelW, y, valueColor, false)
            y += lineHeight
        }

        fun plainLine(text: String, color: Int): Boolean {
            if (!fits()) return false
            gg.drawString(font, clipText(text, itemWidth), itemX, y, color, false)
            y += lineHeight
            return true
        }
    }

    private fun drawWorldSection(drawer: ColumnDrawer, snap: StatusSnapshot) {
        drawer.sectionHeader(Component.translatable("permalan.status.section.world").string)
        drawer.item("permalan.status.label.world", snap.worldName ?: "-")
        drawer.item("permalan.status.label.host", snap.holderName ?: "-")
        drawer.item("permalan.status.label.cloud", formatProvider(snap.provider))
        val hasSync = snap.lastSyncMillis != null
        drawer.item(
            "permalan.status.label.last_copy",
            formatLastSync(snap).string,
            if (hasSync) COLOR_VALUE else COLOR_WARN,
        )
        drawer.item("permalan.status.label.next_copy", formatNextSync(snap).string)
        val (freeText, freeColor) = when (val st = freeSpaceState) {
            FreeSpaceState.Loading -> Component.translatable("permalan.status.free_space_loading").string to COLOR_GRAY
            is FreeSpaceState.Loaded -> formatFreeSpace().string to if (st.freeBytes != null) COLOR_VALUE else COLOR_WARN
        }
        drawer.item("permalan.status.label.free_space", freeText, freeColor)
    }

    private fun drawConnectionSection(drawer: ColumnDrawer, snap: StatusSnapshot) {
        drawer.sectionHeader(Component.translatable("permalan.status.section.connection").string)

        if (snap.p2pStarting) {
            // The host starts P2P in the background: its diagnostics are not populated yet.
            drawer.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.starting").string, COLOR_WARN)
            return
        }

        if (P2pDiagnostics.listening && snap.p2pPeers.isNotEmpty()) {
            drawer.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.peers_connected", snap.p2pPeers.size).string, COLOR_GOOD)
        } else if (P2pDiagnostics.listening) {
            drawer.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.listening").string, COLOR_GOOD)
        } else {
            drawer.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.state_stopped").string, COLOR_BAD)
        }

        val (ntfyKey, ntfyColor) = when (P2pDiagnostics.ntfy) {
            "connected" -> "permalan.status.p2p.ntfy.connected" to COLOR_GOOD
            "connecting" -> "permalan.status.p2p.ntfy.connecting" to COLOR_WARN
            "retrying" -> "permalan.status.p2p.ntfy.retrying" to COLOR_WARN
            else -> "permalan.status.p2p.ntfy.off" to COLOR_GRAY
        }
        drawer.item("permalan.status.label.notifications", Component.translatable(ntfyKey).string, ntfyColor)

        val relay = P2pDiagnostics.relay
        val (relayText, relayColor) = if (relay == null) {
            Component.translatable("permalan.status.p2p.relay.off").string to COLOR_GRAY
        } else {
            val region = dev.hopline.p2p.relay.RelayMap.regionOf(relay.first)
            val regionKey = "permalan.relay.region.$region"
            val regionName = if (net.minecraft.locale.Language.getInstance().has(regionKey)) {
                Component.translatable(regionKey).string
            } else {
                region
            }
            val (stateKey, color) = when (relay.second) {
                "connected" -> "permalan.status.p2p.relay.connected" to COLOR_GOOD
                "rate_limited" -> "permalan.status.p2p.relay.rate_limited" to COLOR_WARN
                "connecting" -> "permalan.status.p2p.relay.connecting" to COLOR_WARN
                else -> "permalan.status.p2p.relay.retrying" to COLOR_WARN
            }
            Component.translatable(stateKey, regionName).string to color
        }
        drawer.item("permalan.status.label.relay", relayText, relayColor)

        val (natKey, natColor) = when (P2pDiagnostics.natMapping) {
            "consistent" -> "permalan.status.p2p.nat_consistent" to COLOR_GOOD
            "varies" -> "permalan.status.p2p.nat_varies" to COLOR_BAD
            else -> "permalan.status.p2p.nat_unknown" to COLOR_WARN
        }
        drawer.item("permalan.status.label.nat", Component.translatable(natKey).string, natColor)

        val (routerText, routerColor) = when (P2pDiagnostics.upnp) {
            "mapped" -> Component.translatable("permalan.status.p2p.upnp_mapped").string to COLOR_GOOD
            "no_router" -> Component.translatable("permalan.status.p2p.upnp_no_router").string to COLOR_WARN
            "refused" -> Component.translatable("permalan.status.p2p.upnp_refused").string to COLOR_BAD
            "cgnat" -> Component.translatable("permalan.status.upnp.cgnat_short").string to COLOR_WARN
            else -> "-" to COLOR_GRAY
        }
        drawer.item("permalan.status.label.router", routerText, routerColor)

        val routeTypes = snap.transports
            .map { it.type.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (routeTypes.isEmpty()) {
            drawer.item("permalan.status.label.routes", Component.translatable("permalan.status.none").string, COLOR_GRAY)
        } else {
            drawer.item("permalan.status.label.routes", routeTypes.joinToString(" · ") { formatTransportType(it) })
        }

        val peer = P2pDiagnostics.lastRequestPeer
        val requestAt = P2pDiagnostics.lastRequestAtMillis
        if (peer != null && requestAt != null) {
            val via = P2pDiagnostics.lastRequestVia
            val suffix = if (via != null) {
                Component.translatable("permalan.status.p2p.via", when (via) { "ntfy" -> "ntfy"; "relay" -> "relay"; else -> "Drive" }).string
            } else {
                ""
            }
            drawer.item("permalan.status.label.last_request", "$peer, ${formatRelativeShort(requestAt)}$suffix")
        }

        P2pDiagnostics.lastResult?.let { result ->
            val resultKey = when (result) {
                "connected" -> "permalan.status.p2p.result_connected"
                "failed" -> "permalan.status.p2p.result_failed"
                "no_answer" -> "permalan.status.p2p.result_no_answer"
                else -> null
            }
            if (resultKey != null) {
                val summary = punchSentReceived(P2pDiagnostics.lastPunch)
                val value = Component.translatable(resultKey).string + if (summary != null) " ($summary)" else ""
                val color = when (result) {
                    "connected" -> COLOR_GOOD
                    "failed" -> COLOR_BAD
                    else -> COLOR_WARN
                }
                drawer.item("permalan.status.label.last_punch", value, color)
            }
        }
    }

    private fun drawPlayersSection(drawer: ColumnDrawer, snap: StatusSnapshot) {
        drawer.sectionHeader(Component.translatable("permalan.status.section.players", snap.players.size).string)
        if (snap.players.isEmpty()) {
            drawer.plainLine(Component.translatable("permalan.status.no_players").string, COLOR_DIM)
            return
        }
        for ((idx, p) in snap.players.withIndex()) {
            val remaining = snap.players.size - idx
            if (!drawer.fits()) break
            if (remaining > 1 && drawer.y + 2 * drawer.lineHeight > drawer.limit) {
                // Not enough room for the rest: say how many are hidden instead of dropping them silently.
                drawer.plainLine("… (+$remaining)", COLOR_DIM)
                break
            }
            drawer.plainLine(playerLine(p), COLOR_VALUE)
        }
    }

    private fun formatTransportType(type: String): String = when (type) {
        "lan" -> "LAN"
        "p2p" -> "P2P"
        "upnp" -> "UPnP"
        "tailscale" -> "Tailscale"
        else -> type.uppercase(Locale.ROOT)
    }

    private fun playerLine(p: dev.permalan.client.PlayerInfo): String {
        val base = "${p.name} — ${p.via}"
        val rtt = p.rttMs
        return if (rtt != null) "$base · $rtt ms" else base
    }

    private fun formatRelativeShort(atMillis: Long): String {
        val elapsedSec = ((System.currentTimeMillis() - atMillis) / 1000L).coerceAtLeast(0L)
        return when {
            elapsedSec < 60L -> "$elapsedSec s"
            elapsedSec < 3600L -> "${elapsedSec / 60L} min"
            else -> "${elapsedSec / 3600L} h"
        }
    }

    private fun punchSentReceived(describe: String?): String? {
        if (describe == null) return null
        return describe.substringBefore(", pairs tried=")
    }

    private fun clipText(text: String, maxWidth: Int): String = font.ellipsize(text, maxWidth)

    private fun copyButtonLabel(): Component {
        return if (copiedUntilMs > System.currentTimeMillis()) {
            Component.translatable("permalan.status.copied")
        } else {
            Component.translatable("permalan.status.copy_invite")
        }
    }

    private fun debugButtonLabel(): Component {
        val key = if (ClientSettings.debugMode) "permalan.status.debug_on" else "permalan.status.debug_off"
        return Component.translatable(key)
    }

    private fun formatProvider(provider: String?): String = when (provider) {
        "gdrive" -> "Google Drive"
        "gscript" -> "Google Drive"
        "dropbox" -> "Dropbox"
        null -> "-"
        else -> provider
    }

    private fun formatLastSync(snap: StatusSnapshot): Component {
        val syncMillis = snap.lastSyncMillis ?: return Component.translatable("permalan.status.last_sync.none_session")
        val elapsedSec = ((System.currentTimeMillis() - syncMillis) / 1000L).coerceAtLeast(0L)
        val ago = when {
            elapsedSec < 5L -> Component.translatable("permalan.status.ago_now")
            elapsedSec < 60L -> Component.translatable("permalan.status.ago_seconds", elapsedSec)
            elapsedSec < 3600L -> Component.translatable("permalan.status.ago_minutes", elapsedSec / 60L)
            else -> Component.translatable("permalan.status.ago_hours", elapsedSec / 3600L)
        }
        val gen = snap.generation?.toString() ?: "-"
        val mb = snap.lastSyncBytes?.let { formatMb(it) } ?: "-"
        return Component.translatable("permalan.status.last_sync_value", ago, gen, mb)
    }

    private fun formatNextSync(snap: StatusSnapshot): Component {
        if (snap.syncing) return Component.translatable("permalan.status.syncing_now")
        val nextMs = snap.nextSyncInMillis ?: return Component.literal("-")
        if (nextMs <= 0L) return Component.translatable("permalan.status.sync_soon")
        val secs = nextMs / 1000L
        return if (secs < 60L) {
            Component.translatable("permalan.status.in_seconds", secs)
        } else {
            Component.translatable("permalan.status.in_minutes", secs / 60L, secs % 60L)
        }
    }

    private fun formatFreeSpace(): Component = when (val st = freeSpaceState) {
        FreeSpaceState.Loading -> Component.translatable("permalan.status.free_space_loading")
        is FreeSpaceState.Loaded -> when {
            st.freeBytes != null && st.totalBytes != null ->
                Component.translatable("permalan.status.free_space_value", formatGb(st.freeBytes), formatGb(st.totalBytes))
            st.freeBytes != null ->
                Component.translatable("permalan.status.free_space_free_only", formatGb(st.freeBytes))
            else ->
                Component.translatable("permalan.status.free_space_unavailable")
        }
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))

    private fun formatGb(bytes: Long): String =
        String.format(Locale.ROOT, "%.1f", bytes / GIB_BYTES)

    private fun extractCopyValue(component: Component?): String? {
        if (component == null) return null
        copiedText(component.style.clickEvent)?.let { return it }
        for (sibling in component.siblings) {
            val found = extractCopyValue(sibling)
            if (found != null) return found
        }
        return null
    }

    private companion object {
        private const val MAX_PANEL_WIDTH = 480
        private const val PANEL_MARGIN = 8
        private const val PANEL_PAD = 8
        private const val PANEL_TOP = 30
        /** One update notice: text line + gap + button row (20) + spacing before the next block. */
        private const val NOTICE_BLOCK_HEIGHT = 35
        private const val NOTICE_GAP = 6
        private const val NOTICE_BTN_MAX_WIDTH = 120
        private const val COLOR_NOTICE = UiStyle.AMBER
        // 427 px scaled (854x480 at scale 2) gives 395 px inner width: two 189 px columns fit the
        // P2P section beside world/players; a single column would cut it below the fold.
        private const val TWO_COLUMN_MIN_INNER_WIDTH = 380
        private const val COLUMN_GAP = 16
        private const val ITEM_INDENT = 8
        private const val SECTION_GAP = 6
        private const val COLOR_HEADER = 0xFFFFD966.toInt()
        private const val COLOR_LABEL = UiStyle.MUTED
        private const val COLOR_VALUE = UiStyle.TEXT
        private const val COLOR_GOOD = UiStyle.GOOD
        private const val COLOR_WARN = UiStyle.AMBER
        private const val COLOR_BAD = UiStyle.ERROR
        private const val COLOR_GRAY = UiStyle.GRAY
        private const val COLOR_DIM = 0xFFCCCCCC.toInt()
        private const val BUTTON_HEIGHT = UiStyle.BUTTON_HEIGHT
        private const val COPY_BTN_WIDTH = 120
        private const val DEBUG_BTN_WIDTH = 136
        private const val BACK_BTN_WIDTH = 72
        private const val BTN_GAP = 6
        private const val REFRESH_INTERVAL_MS = 1_000L
        private const val COPIED_FEEDBACK_MS = 2_000L
        private const val GIB_BYTES = 1024.0 * 1024.0 * 1024.0
    }
}
