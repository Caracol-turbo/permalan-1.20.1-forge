package dev.permalan.client.ui

import dev.permalan.compat.show
import dev.permalan.compat.scrollY
import dev.permalan.compat.colored
import dev.permalan.compat.drawCentered
import dev.permalan.world.PermaLanIdentity
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

class PasswordResetScreen(
    private val parent: Screen?,
) : PermaLanScreen(Component.translatable("permalan.passwords_reset.title")) {

    private var statusMessage: Component? = null
    private var statusColor: Int = COLOR_INFO
    private var listTop: Int = 34
    private var listBottom: Int = 180
    private var listWidget: PlayerSelectionList? = null
    private var playerNames: List<String> = emptyList()

    override fun init() {
        val centerX = width / 2
        listTop = 34
        val bottomReserved = if (statusMessage != null) 46 else 30
        listBottom = (height - bottomReserved).coerceAtLeast(listTop + 40)

        playerNames = registryPlayers().orEmpty()

        val list = PlayerSelectionList(
            Minecraft.getInstance(),
            width,
            listBottom - listTop,
            listTop,
            ITEM_HEIGHT,
        )
        listWidget = list
        addRenderableWidget(list)

        val btnY = height - 26
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.settings.list.done")) {
                onClose()
            }.bounds(centerX - 75, btnY, 150, BUTTON_HEIGHT).build()
        )

        refreshListEntries(preserveScroll = false)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, 8, 0xFFFFFFFF.toInt())

        val centerListY = (listTop + listBottom - font.lineHeight) / 2
        if (PermaLanIdentity.activeRegistry() == null) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.passwords_reset.not_hosting"),
                centerX,
                centerListY,
                COLOR_WARN,
            )
        } else if (playerNames.isEmpty()) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.passwords_reset.empty"),
                centerX,
                centerListY,
                0xFFAAAAAA.toInt(),
            )
        }

        val status = statusMessage
        if (status != null) {
            MultiLineLabel.create(font, colored(status, statusColor), COLUMN_WIDTH)
                .drawCentered(guiGraphics, centerX, listBottom + 3, font.lineHeight + 1)
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun registryPlayers(): List<String>? {
        val registry = PermaLanIdentity.activeRegistry() ?: return null
        return registry.snapshot().players.values
            .filter { it.pub != null }
            .map { it.name }
            .distinct()
            .sorted()
    }

    private fun confirmReset(playerName: String) {
        val mc = Minecraft.getInstance()
        mc.show(
            PermaLanConfirmScreen(
                { confirmed ->
                    if (confirmed) {
                        resetPassword(playerName)
                    }
                    mc.show(this)
                },
                title,
                Component.translatable("permalan.passwords_reset.confirm", playerName),
                Component.translatable("gui.yes"),
                Component.translatable("gui.no"),
            )
        )
    }

    private fun resetPassword(playerName: String) {
        val registry = PermaLanIdentity.activeRegistry() ?: return
        registry.setPublicKey(playerName, null)
        statusMessage = Component.translatable("permalan.passwords_reset.done", playerName)
        statusColor = COLOR_INFO
        refreshListEntries(preserveScroll = false)
    }

    private fun refreshListEntries(preserveScroll: Boolean) {
        val list = listWidget ?: return
        val prevScroll = if (preserveScroll) list.scrollY else 0.0
        list.replaceEntries(playerNames.map { PlayerEntry(it) })
        if (preserveScroll) {
            list.scrollY = prevScroll
        }
    }

    private inner class PlayerSelectionList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : ContainerObjectSelectionList<PlayerEntry>(mc, width, height, y, itemHeight) {

        override fun getRowWidth(): Int = COLUMN_WIDTH

        //? if >=1.21.4 {
        /*override fun scrollBarX(): Int = this.width / 2 + COLUMN_WIDTH / 2 + 6
        *///?} else
        override fun getScrollbarPosition(): Int = this.width / 2 + COLUMN_WIDTH / 2 + 6

        fun replaceEntries(entries: List<PlayerEntry>) {
            clearEntries()
            for (entry in entries) {
                addEntry(entry)
            }
        }
    }

    private inner class PlayerEntry(
        private val playerName: String,
    ) : ContainerObjectSelectionList.Entry<PlayerEntry>() {

        private val resetBtn: Button = Button.builder(Component.translatable("permalan.passwords_reset.reset")) {
            confirmReset(playerName)
        }.bounds(0, 0, RESET_BTN_WIDTH, ITEM_BTN_HEIGHT).build()

        //? if >=1.21.9 {
        /*override fun renderContent(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, hovering: Boolean, partialTick: Float) {
            drawRow(guiGraphics, contentY, contentX, contentWidth, contentHeight, mouseX, mouseY, hovering, partialTick)
        }
        *///?} else {
        override fun render(
            guiGraphics: GuiGraphics,
            index: Int,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) = drawRow(guiGraphics, top, left, width, height, mouseX, mouseY, hovering, partialTick)
        //?}

        @Suppress("UNUSED_PARAMETER")
        private fun drawRow(
            guiGraphics: GuiGraphics,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) {
            val textY = top + (height - font.lineHeight) / 2
            val maxNameW = width - RESET_BTN_WIDTH - 12
            val clipped = if (font.width(playerName) > maxNameW) {
                font.plainSubstrByWidth(playerName, (maxNameW - font.width("…")).coerceAtLeast(0)) + "…"
            } else {
                playerName
            }
            guiGraphics.drawString(font, clipped, left + 4, textY, 0xFFFFFFFF.toInt(), false)

            resetBtn.x = left + width - RESET_BTN_WIDTH - 2
            resetBtn.y = top + (height - ITEM_BTN_HEIGHT) / 2
            resetBtn.render(guiGraphics, mouseX, mouseY, partialTick)
        }

        override fun children(): List<GuiEventListener> = listOf(resetBtn)

        override fun narratables(): List<NarratableEntry> = listOf(resetBtn)
    }

    private companion object {
        private const val COLUMN_WIDTH = 300
        private const val RESET_BTN_WIDTH = 84
        private const val BUTTON_HEIGHT = 20
        private const val ITEM_BTN_HEIGHT = 18
        private const val ITEM_HEIGHT = 22
        private const val COLOR_INFO = 0xFFFFFFFF.toInt()
        private const val COLOR_WARN = 0xFFFFFF55.toInt()
    }
}
