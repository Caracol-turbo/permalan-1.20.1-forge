package dev.permalan.client.setup

import dev.permalan.client.ui.UiStyle
import dev.permalan.client.ui.ellipsize
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component

enum class Difficulty(val key: String, val color: Int) {
    EASY("permalan.setup.difficulty.easy", UiStyle.SUCCESS),
    MEDIUM("permalan.setup.difficulty.medium", 0xFFFFDD55.toInt()),
    HARD("permalan.setup.difficulty.hard", UiStyle.ERROR),
}

class ProviderCard(
    x: Int,
    y: Int,
    width: Int,
    private val title: Component,
    private val difficulty: Difficulty,
    private val timeText: Component,
    private val pros: Component,
    private val cons: Component,
    private val onClick: () -> Unit,
) : AbstractButton(x, y, width, layoutHeight(width, title, difficulty, timeText), title) {

    companion object {
        /** Title and pros/cons line; the time and difficulty sit right-aligned on the title line. */
        const val TWO_LINE_HEIGHT = 36

        /** Title, time/difficulty on its own line, then pros/cons (narrow cards). */
        const val THREE_LINE_HEIGHT = 40

        private const val PAD_X = 6
        private const val HEADER_GAP = 4

        /** Height the card needs at [width]: the secondary label moves to its own line when it does not fit. */
        fun layoutHeight(width: Int, title: Component, difficulty: Difficulty, timeText: Component): Int {
            val font = Minecraft.getInstance().font
            return if (headerFits(font, width, title, difficulty, timeText)) TWO_LINE_HEIGHT else THREE_LINE_HEIGHT
        }

        private fun secondaryWidth(font: Font, difficulty: Difficulty, timeText: Component): Int =
            font.width(timeWithSep(timeText)) + font.width(Component.translatable(difficulty.key))

        private fun headerFits(
            font: Font,
            width: Int,
            title: Component,
            difficulty: Difficulty,
            timeText: Component,
        ): Boolean = font.width(title) <= width - 2 * PAD_X - secondaryWidth(font, difficulty, timeText) - HEADER_GAP

        private fun timeWithSep(timeText: Component): Component = Component.empty().append(timeText).append(" · ")
    }

    //? if >=1.21.9 {
    /*override fun onPress(input: net.minecraft.client.input.InputWithModifiers) {
        onClick()
    }

    override fun renderContents(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) { drawCard(g, mouseX, mouseY) }
    *///?} else {
    override fun onPress() {
        onClick()
    }

    override fun renderWidget(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) { drawCard(g, mouseX, mouseY) }
    //?}

    override fun updateWidgetNarration(output: NarrationElementOutput) {
        defaultButtonNarrationText(output)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun drawCard(g: GuiGraphics, mouseX: Int, mouseY: Int) {
        val bgColor = if (active) {
            if (isHovered() || isFocused()) 0xC0303A48.toInt() else 0xA0101418.toInt()
        } else {
            0x80101010.toInt()
        }
        g.fill(x, y, x + width, y + height, bgColor)

        val outlineColor = if (!active) {
            0xFF303030.toInt()
        } else if (isHovered() || isFocused()) {
            UiStyle.TEXT
        } else {
            0xFF505860.toInt()
        }
        g.renderOutline(x, y, width, height, outlineColor)

        val font = Minecraft.getInstance().font
        val titleColor = if (active) UiStyle.TEXT else UiStyle.GRAY
        val diffComp = Component.translatable(difficulty.key)
        val timeWithSep = timeWithSep(timeText)
        val timeColor = if (active) UiStyle.MUTED else 0xFF707070.toInt()
        val maxTextWidth = width - 2 * PAD_X
        val diffWidth = font.width(diffComp)
        val timeWidth = font.width(timeWithSep)

        val prosColor = if (active) 0xFF7FD97F.toInt() else 0xFF707070.toInt()
        val consColor = if (active) 0xFFE07070.toInt() else 0xFF707070.toInt()

        if (font.width(title) <= maxTextWidth - timeWidth - diffWidth - HEADER_GAP) {
            // Compact: title on the left, time and difficulty right-aligned on the same line.
            g.drawString(font, title, x + PAD_X, y + 5, titleColor, true)
            val diffX = x + width - PAD_X - diffWidth
            g.drawString(font, diffComp, diffX, y + 5, difficulty.color, true)
            g.drawString(font, timeWithSep, diffX - timeWidth, y + 5, timeColor, true)
            drawProsCons(g, font, x, y + 20, maxTextWidth, prosColor, consColor)
        } else {
            // Narrow: the title stays on its own line and the whole time/difficulty label
            // ("~4 min · Medium") moves to the next line as one unit, never split across lines.
            g.drawString(font, font.ellipsize(title.string, maxTextWidth), x + PAD_X, y + 5, titleColor, true)
            if (timeWidth + diffWidth <= maxTextWidth) {
                g.drawString(font, timeWithSep, x + PAD_X, y + 16, timeColor, true)
                g.drawString(font, diffComp, x + PAD_X + timeWidth, y + 16, difficulty.color, true)
            } else {
                // Even the secondary label alone is wider than the card: ellipsize it whole.
                val whole = Component.empty().append(timeWithSep).append(diffComp)
                g.drawString(font, font.ellipsize(whole.string, maxTextWidth), x + PAD_X, y + 16, timeColor, true)
            }
            drawProsCons(g, font, x, y + 27, maxTextWidth, prosColor, consColor)
        }
    }

    /** Draws pros and cons on [lineY], both ellipsized inside [maxTextWidth] when they do not fit together. */
    private fun drawProsCons(
        g: GuiGraphics,
        font: Font,
        x: Int,
        lineY: Int,
        maxTextWidth: Int,
        prosColor: Int,
        consColor: Int,
    ) {
        val prosWidth = font.width(pros)
        val consWidth = font.width(cons)
        val gapWidth = font.width("  ")
        if (prosWidth + gapWidth + consWidth <= maxTextWidth) {
            g.drawString(font, pros, x + PAD_X, lineY, prosColor, true)
            g.drawString(font, cons, x + PAD_X + prosWidth + gapWidth, lineY, consColor, true)
            return
        }
        val budget = (maxTextWidth - gapWidth).coerceAtLeast(0)
        val prosBudget: Int
        val consBudget: Int
        if (prosWidth <= budget / 2) {
            prosBudget = prosWidth
            consBudget = (budget - prosBudget).coerceAtLeast(0)
        } else if (consWidth <= budget / 2) {
            consBudget = consWidth
            prosBudget = (budget - consBudget).coerceAtLeast(0)
        } else {
            prosBudget = budget * 3 / 5
            consBudget = budget - prosBudget
        }
        val prosShown = font.ellipsize(pros.string, prosBudget)
        val consShown = font.ellipsize(cons.string, consBudget)
        g.drawString(font, prosShown, x + PAD_X, lineY, prosColor, true)
        g.drawString(font, consShown, x + PAD_X + font.width(prosShown) + gapWidth, lineY, consColor, true)
    }
}
