package dev.permalan.client.ui

import dev.hopline.HookRegistration
import dev.hopline.compat.show
import dev.hopline.compat.copiedText
import dev.hopline.compat.openLink
import dev.hopline.compat.tooltip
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
    private var scrollOffset: Int = 0
    /** Index of the notice row shown first; with tight space only one row is shown and "+N more" cycles it. */
    private var noticeStart: Int = 0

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

    /** One notice row: text on the left, three small buttons on the right of the same row. */
    private fun addNoticeButtons() {
        val lay = layout()
        if (lay.visibleNotices.isEmpty()) return
        val update = lay.visibleNotices[0]
        val btnY = lay.panelTop + PANEL_PAD
        var bx = noticeButtonsLeft(lay)
        val actions = listOf<() -> Unit>(
            { openLink(update.release.url) },
            { openLink(update.modrinthUrl) },
            {
                UpdateChecker.dismiss(update.modId, update.release.version)
                noticeStart = 0
                rebuildWidgets()
            },
        )
        for ((index, key) in NOTICE_BUTTON_KEYS.withIndex()) {
            val btn = Button.builder(Component.translatable(key)) { actions[index]() }
                .bounds(bx, btnY, lay.buttonWidths[index], NOTICE_BTN_HEIGHT)
                .build()
            btn.active = true
            addRenderableWidget(btn)
            bx += lay.buttonWidths[index] + NOTICE_BTN_GAP
        }
    }

    private fun panelWidth(): Int = minOf(MAX_PANEL_WIDTH, width - PANEL_MARGIN * 2).coerceAtLeast(200)

    private fun panelBottom(): Int = height - 60

    private fun noticeButtonWidths(): List<Int> = NOTICE_BUTTON_KEYS.map { key ->
        (font.width(Component.translatable(key)) + NOTICE_BTN_PAD).coerceAtLeast(NOTICE_BTN_MIN_WIDTH)
    }

    private fun noticeButtonsWidth(lay: PanelLayout): Int = lay.buttonWidths.sum() + NOTICE_BTN_GAP * 2

    private fun noticeButtonsLeft(lay: PanelLayout): Int = lay.panelLeft + lay.panelW - PANEL_PAD - noticeButtonsWidth(lay)

    /** Where the notice rows sit and how much of the panel the scrolling body gets. */
    private class PanelLayout(
        val panelLeft: Int,
        val panelW: Int,
        val innerWidth: Int,
        val panelTop: Int,
        val panelBottom: Int,
        val notices: List<UpdateChecker.Update>,
        val visibleNotices: List<UpdateChecker.Update>,
        val rowCount: Int,
        val tight: Boolean,
        val buttonWidths: List<Int>,
        val bodyTop: Int,
        val bodyBottom: Int,
    )

    private fun layout(): PanelLayout {
        val panelW = panelWidth()
        val panelLeft = width / 2 - panelW / 2
        val innerWidth = panelW - PANEL_PAD * 2
        val notices = orderedUpdateNotices()
        val widths = noticeButtonWidths()
        val buttonsW = widths.sum() + NOTICE_BTN_GAP * 2
        val moreW = if (notices.size > 1) font.width(updateNoticeMoreText(notices.size - 1)) else 0
        val textW = if (notices.isEmpty()) {
            0
        } else {
            val extra = if (notices.size > 1) moreW + NOTICE_TEXT_GAP else 0
            innerWidth - buttonsW - NOTICE_TEXT_GAP - extra
        }
        val widestText = notices.maxOfOrNull { font.width(updateNoticeText(it)) } ?: 0
        val tight = notices.size > 1 && textW < maxOf(MIN_NOTICE_TEXT_WIDTH, widestText)
        val start = if (notices.isEmpty()) 0 else noticeStart % notices.size
        val visible = if (notices.isEmpty()) emptyList() else if (tight) listOf(notices[start]) else notices
        val rowCount = visible.size
        val bodyTop = if (rowCount == 0) PANEL_TOP + PANEL_PAD else PANEL_TOP + PANEL_PAD + rowCount * NOTICE_ROW_HEIGHT + 2
        return PanelLayout(
            panelLeft = panelLeft,
            panelW = panelW,
            innerWidth = innerWidth,
            panelTop = PANEL_TOP,
            panelBottom = panelBottom(),
            notices = notices,
            visibleNotices = visible,
            rowCount = rowCount,
            tight = tight,
            buttonWidths = widths,
            bodyTop = bodyTop,
            bodyBottom = panelBottom() - PANEL_PAD,
        )
    }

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

    // The panel background is drawn before the widgets so the notice buttons are not covered by it
    // (which made them look greyed out).
    //? if >=1.20.5 {
    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick)
    //?} else {
    /*override fun renderBackground(guiGraphics: GuiGraphics) {
        super.renderBackground(guiGraphics)
    *///?}
        val panelW = panelWidth()
        val panelLeft = width / 2 - panelW / 2
        val panelBottom = panelBottom()
        guiGraphics.fill(panelLeft, PANEL_TOP, panelLeft + panelW, panelBottom, 0x60000000)
        guiGraphics.renderOutline(panelLeft, PANEL_TOP, panelW, panelBottom - PANEL_TOP, 0x60FFFFFF)
    }

    //? if >=1.21.9 {
    /*override fun mouseClicked(event: net.minecraft.client.input.MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (onClick(event.x(), event.y(), event.button())) return true
        return super.mouseClicked(event, doubleClick)
    }
    *///?} else {
    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (onClick(mouseX, mouseY, button)) return true
        return super.mouseClicked(mouseX, mouseY, button)
    }
    //?}

    /** Click on the "+N more" text cycles which notice row is shown when both do not fit. */
    private fun onClick(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0) return false
        val lay = layout()
        if (!lay.tight || lay.notices.size <= 1) return false
        val more = updateNoticeMoreText(lay.notices.size - 1)
        val moreW = font.width(more)
        val moreX = noticeButtonsLeft(lay) - NOTICE_TEXT_GAP - moreW
        val rowTop = lay.panelTop + PANEL_PAD
        if (mouseX >= moreX && mouseX < moreX + moreW && mouseY >= rowTop && mouseY < rowTop + NOTICE_BTN_HEIGHT) {
            noticeStart = (noticeStart + 1) % lay.notices.size
            rebuildWidgets()
            return true
        }
        return false
    }

    //? if >=1.20.5 {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (maxScroll() <= 0) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    //?} else {
    /*override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (maxScroll() <= 0) return super.mouseScrolled(mouseX, mouseY, scrollY)
    *///?}
        if (scrollY == 0.0) return false
        scrollOffset = (scrollOffset - (scrollY * SCROLL_STEP).toInt()).coerceIn(0, maxScroll())
        return true
    }

    private fun errorLines(snap: StatusSnapshot): List<String> = buildList {
        snap.lastError?.let { add(Component.translatable("permalan.status.error").append(": ").append(it).string) }
        dev.permalan.client.ExitSync.lastExitError?.let {
            add(Component.translatable("permalan.status.exit_error", it).string)
        }
    }

    private fun errBlockHeight(errLines: List<String>, lineHeight: Int): Int =
        if (errLines.isEmpty()) 0 else errLines.size * lineHeight + 4

    /** Lays out the sections without drawing to know how tall the scrollable content is. */
    private fun measureSections(lay: PanelLayout, snap: StatusSnapshot, lineHeight: Int): Int {
        val x = lay.panelLeft + PANEL_PAD
        val innerWidth = lay.innerWidth
        if (innerWidth >= TWO_COLUMN_MIN_INNER_WIDTH) {
            val colW = (innerWidth - COLUMN_GAP) / 2
            val left = ColumnDrawer(null, x, colW, 0, lineHeight)
            drawWorldSection(left, snap)
            left.y += SECTION_GAP
            drawPlayersSection(left, snap)
            val right = ColumnDrawer(null, x + colW + COLUMN_GAP, colW, 0, lineHeight)
            drawConnectionSection(right, snap)
            return maxOf(left.y, right.y)
        }
        val single = ColumnDrawer(null, x, innerWidth, 0, lineHeight)
        drawWorldSection(single, snap)
        single.y += SECTION_GAP
        drawPlayersSection(single, snap)
        single.y += SECTION_GAP
        drawConnectionSection(single, snap)
        return single.y
    }

    private fun maxScroll(): Int {
        val snap = snapshot
        if (!snap.hosting) return 0
        val lay = layout()
        val lineHeight = font.lineHeight + 3
        val viewHeight = (lay.bodyBottom - lay.bodyTop).coerceAtLeast(0)
        val contentHeight = contentHeight(lay, snap, lineHeight)
        return (contentHeight - viewHeight).coerceAtLeast(0)
    }

    private fun contentHeight(lay: PanelLayout, snap: StatusSnapshot, lineHeight: Int): Int {
        val errLines = errorLines(snap)
        val errHeight = errBlockHeight(errLines, lineHeight)
        val sectionsHeight = measureSections(lay, snap, lineHeight)
        return sectionsHeight + (if (errLines.isEmpty()) 0 else ERR_GAP) + errHeight
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)

        val centerX = width / 2
        val lay = layout()
        val x = lay.panelLeft + PANEL_PAD
        val innerWidth = lay.innerWidth
        val lineHeight = font.lineHeight + 3

        guiGraphics.drawCenteredString(font, title.copy().append(" " + dev.permalan.PermaLan.modVersion()), centerX, 12, UiStyle.TEXT)
        drawNoticeRows(guiGraphics, lay)

        val snap = snapshot
        if (!snap.hosting) {
            val msg = Component.translatable("permalan.status.not_hosting")
            val msgY = if (lay.notices.isEmpty()) (lay.panelTop + lay.panelBottom - font.lineHeight) / 2 else lay.bodyTop + 2
            guiGraphics.drawCenteredString(font, msg, centerX, msgY, 0xFFAAAAAA.toInt())
            return
        }

        val errLines = errorLines(snap)
        val errBlockHeight = errBlockHeight(errLines, lineHeight)
        val errGap = if (errLines.isEmpty()) 0 else ERR_GAP
        val sectionsHeight = measureSections(lay, snap, lineHeight)
        val contentHeight = sectionsHeight + errGap + errBlockHeight
        val viewHeight = (lay.bodyBottom - lay.bodyTop).coerceAtLeast(0)
        val maxScroll = (contentHeight - viewHeight).coerceAtLeast(0)
        scrollOffset = scrollOffset.coerceIn(0, maxScroll)
        val top = lay.bodyTop - scrollOffset

        var clippedHover: String? = null
        guiGraphics.enableScissor(lay.panelLeft + 1, lay.bodyTop, lay.panelLeft + lay.panelW - 1, lay.bodyBottom + 1)
        if (innerWidth >= TWO_COLUMN_MIN_INNER_WIDTH) {
            val colW = (innerWidth - COLUMN_GAP) / 2
            val left = ColumnDrawer(
                guiGraphics, x, colW, top, lineHeight,
                mouseX, mouseY, lay.bodyTop, lay.bodyBottom,
            ) { clippedHover = it }
            drawWorldSection(left, snap)
            left.y += SECTION_GAP
            drawPlayersSection(left, snap)

            val right = ColumnDrawer(
                guiGraphics, x + colW + COLUMN_GAP, colW, top, lineHeight,
                mouseX, mouseY, lay.bodyTop, lay.bodyBottom,
            ) { clippedHover = it }
            drawConnectionSection(right, snap)
        } else {
            val single = ColumnDrawer(
                guiGraphics, x, innerWidth, top, lineHeight,
                mouseX, mouseY, lay.bodyTop, lay.bodyBottom,
            ) { clippedHover = it }
            // Players first: the connection details are the part that may not fit.
            drawWorldSection(single, snap)
            single.y += SECTION_GAP
            drawPlayersSection(single, snap)
            single.y += SECTION_GAP
            drawConnectionSection(single, snap)
        }

        if (errLines.isNotEmpty()) {
            val errTop = top + sectionsHeight + errGap
            guiGraphics.fill(x, errTop, x + innerWidth, errTop + errBlockHeight, 0x50FF5555)
            var errY = errTop + 2
            for (line in errLines) {
                guiGraphics.drawString(font, clipText(line, innerWidth), x, errY, COLOR_BAD, false)
                errY += lineHeight
            }
        }
        guiGraphics.disableScissor()

        if (maxScroll > 0) drawScrollbar(guiGraphics, lay, viewHeight, contentHeight, maxScroll)
        val hoverText = clippedHover
        if (hoverText != null) {
            guiGraphics.tooltip(font, Component.literal(hoverText), mouseX, mouseY)
        }
    }

    /** Pinned notice rows: ellipsized text on the left, three small buttons on the right. */
    private fun drawNoticeRows(guiGraphics: GuiGraphics, lay: PanelLayout) {
        if (lay.visibleNotices.isEmpty()) return
        val x = lay.panelLeft + PANEL_PAD
        val rowTop = lay.panelTop + PANEL_PAD
        val textOffset = (NOTICE_BTN_HEIGHT - font.lineHeight) / 2
        val textBudget: Int
        if (lay.tight) {
            val more = updateNoticeMoreText(lay.notices.size - 1)
            val moreW = font.width(more)
            val moreX = noticeButtonsLeft(lay) - NOTICE_TEXT_GAP - moreW
            textBudget = (moreX - NOTICE_TEXT_GAP - x).coerceAtLeast(0)
            guiGraphics.drawString(
                font,
                clipText(updateNoticeText(lay.visibleNotices[0]).string, textBudget),
                x,
                rowTop + textOffset,
                COLOR_NOTICE,
                false,
            )
            guiGraphics.drawString(font, more, moreX, rowTop + textOffset, COLOR_NOTICE, false)
        } else {
            textBudget = (noticeButtonsLeft(lay) - NOTICE_TEXT_GAP - x).coerceAtLeast(0)
            for ((index, update) in lay.notices.withIndex()) {
                guiGraphics.drawString(
                    font,
                    clipText(updateNoticeText(update).string, textBudget),
                    x,
                    rowTop + index * NOTICE_ROW_HEIGHT + textOffset,
                    COLOR_NOTICE,
                    false,
                )
            }
        }
    }

    /** Thin scrollbar in the right padding of the panel while the body is taller than its viewport. */
    private fun drawScrollbar(guiGraphics: GuiGraphics, lay: PanelLayout, viewHeight: Int, contentHeight: Int, maxScroll: Int) {
        val trackX = lay.panelLeft + lay.panelW - PANEL_PAD + 2
        val top = lay.bodyTop
        val bottom = lay.bodyBottom
        val trackHeight = bottom - top
        if (trackHeight <= 0 || contentHeight <= 0) return
        guiGraphics.fill(trackX, top, trackX + SCROLLBAR_WIDTH, bottom, 0x60000000)
        val thumbHeight = maxOf(12, trackHeight * viewHeight / contentHeight).coerceAtMost(trackHeight)
        val thumbY = top + (trackHeight - thumbHeight) * scrollOffset / maxScroll
        guiGraphics.fill(trackX, thumbY, trackX + SCROLLBAR_WIDTH, thumbY + thumbHeight, 0xFFC0C0C0.toInt())
        val arrowX = trackX - 1
        if (scrollOffset < maxScroll) {
            guiGraphics.drawString(font, "▼", arrowX, bottom - font.lineHeight, UiStyle.CAPTION, true)
        }
        if (scrollOffset > 0) {
            guiGraphics.drawString(font, "▲", arrowX, top, UiStyle.CAPTION, true)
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
        /** Null while measuring only: nothing is drawn and only the y advance is kept. */
        private val gg: GuiGraphics?,
        private val x: Int,
        private val width: Int,
        var y: Int,
        val lineHeight: Int,
        private val mouseX: Int = -1,
        private val mouseY: Int = -1,
        private val visibleTop: Int = Int.MIN_VALUE,
        private val visibleBottom: Int = Int.MAX_VALUE,
        private val onClippedHover: (String) -> Unit = {},
    ) {
        private val itemX: Int get() = x + ITEM_INDENT
        private val itemWidth: Int get() = (width - ITEM_INDENT).coerceAtLeast(1)

        private fun isRowHovered(): Boolean =
            mouseX >= itemX && mouseX < itemX + itemWidth &&
                mouseY >= y && mouseY < y + lineHeight &&
                y >= visibleTop && y < visibleBottom

        fun sectionHeader(text: String) {
            val g = gg
            if (g != null) {
                g.drawString(font, clipText(text, width), x, y, COLOR_HEADER, false)
            }
            y += font.lineHeight + 2
        }

        fun item(labelKey: String, value: String, valueColor: Int = COLOR_VALUE, hover: String? = null) {
            val g = gg
            if (g != null) {
                val label = Component.translatable(labelKey).append(": ")
                val labelW = font.width(label)
                g.drawString(font, clipText(label.string, itemWidth), itemX, y, COLOR_LABEL, false)
                val clipped = clipText(value, (itemWidth - labelW).coerceAtLeast(0))
                g.drawString(font, clipped, itemX + labelW, y, valueColor, false)
                if ((clipped != value || hover != null) && isRowHovered()) {
                    onClippedHover(hover ?: value)
                }
            }
            y += lineHeight
        }

        fun plainLine(text: String, color: Int) {
            val g = gg
            if (g != null) {
                g.drawString(font, clipText(text, itemWidth), itemX, y, color, false)
            }
            y += lineHeight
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
        var relayHover: String? = null
        val (relayText, relayColor) = if (relay == null) {
            Component.translatable("permalan.status.p2p.relay.off").string to COLOR_GRAY
        } else {
            val regionName = relayDisplayName(relay.first)
            val (stateKey, color) = when (relay.second) {
                "connected" -> "permalan.status.p2p.relay.connected" to COLOR_GOOD
                "rate_limited" -> "permalan.status.p2p.relay.rate_limited" to COLOR_WARN
                "connecting" -> "permalan.status.p2p.relay.connecting" to COLOR_WARN
                else -> "permalan.status.p2p.relay.retrying" to COLOR_WARN
            }
            val base = Component.translatable(stateKey, regionName).string
            val pick = dev.hopline.p2p.relay.RelayMap.lastPick
            val text = if (pick != null && sameRelayHost(relay.first, pick.url)) {
                val reasonKey = when (pick.reason) {
                    dev.hopline.p2p.relay.RelayMap.PickReason.PREFERRED -> "permalan.status.p2p.relay.reason.preferred"
                    dev.hopline.p2p.relay.RelayMap.PickReason.FASTEST -> "permalan.status.p2p.relay.reason.fastest"
                    dev.hopline.p2p.relay.RelayMap.PickReason.NO_REPLY -> "permalan.status.p2p.relay.reason.no_reply"
                }
                val reason = Component.translatable(reasonKey).string
                val latency = pick.latencyMs?.let { " · $it ms" } ?: ""
                relayHover = "$base$latency — $reason"
                // Short on the row (it is narrow): connected shows only region and latency; the reason is
                // spelled out when it is not the usual one, and always in the hover text.
                val head = if (relay.second == "connected") regionName else base
                if (pick.reason == dev.hopline.p2p.relay.RelayMap.PickReason.PREFERRED) "$head$latency" else "$head$latency — $reason"
            } else {
                base
            }
            text to color
        }
        drawer.item("permalan.status.label.relay", relayText, relayColor, relayHover)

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
        for (p in snap.players) {
            // The body scrolls, so every player stays reachable instead of being hidden below the fold.
            drawer.plainLine(playerLine(p), COLOR_VALUE)
        }
    }

    private fun relayDisplayName(url: String): String {
        val relayMap = dev.hopline.p2p.relay.RelayMap
        val lang = net.minecraft.locale.Language.getInstance()
        val region = relayMap.regionOf(url)
        val regionKey = "permalan.relay.region.$region"
        if (lang.has(regionKey)) {
            return Component.translatable(regionKey).string
        }
        val builtin = relayMap.BUILTIN_RELAYS.firstOrNull { entry ->
            val entryRegion = entry.region
            entryRegion != null && relayMap.isOwnRelay(entry.url) && sameRelayHost(url, entry.url)
        }
        val builtinRegion = builtin?.region
        if (builtinRegion != null) {
            val builtinKey = "permalan.relay.region.builtin.$builtinRegion"
            if (lang.has(builtinKey)) {
                return Component.translatable(builtinKey).string
            }
        }
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: url
        val label = host.substringBefore('.')
        return if (label.length > 18) label.take(18) + "…" else label
    }

    private fun sameRelayHost(a: String, b: String): Boolean {
        val hostA = runCatching { java.net.URI(a).host }.getOrNull() ?: return false
        val hostB = runCatching { java.net.URI(b).host }.getOrNull() ?: return false
        return hostA == hostB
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
        /** One pinned notice row: a 20 px button row plus a 2 px gap before the next block. */
        private const val NOTICE_ROW_HEIGHT = 22
        /** UiStyle.BUTTON_HEIGHT is the only existing helper, so notice buttons keep the standard 20 px height. */
        private const val NOTICE_BTN_HEIGHT = 20
        private const val NOTICE_BTN_GAP = 4
        private const val NOTICE_BTN_PAD = 12
        private const val NOTICE_BTN_MIN_WIDTH = 40
        private const val NOTICE_TEXT_GAP = 6
        private const val MIN_NOTICE_TEXT_WIDTH = 140
        private const val ERR_GAP = 4
        private const val SCROLL_STEP = 24.0
        private const val SCROLLBAR_WIDTH = 3
        private val NOTICE_BUTTON_KEYS = listOf(
            "permalan.update.short.notes",
            "permalan.update.short.modrinth",
            "permalan.update.short.ignore",
        )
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
