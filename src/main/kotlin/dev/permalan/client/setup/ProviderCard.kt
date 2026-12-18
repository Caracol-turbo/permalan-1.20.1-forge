package dev.permalan.client.setup

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component

enum class Difficulty(val key: String, val color: Int) {
    EASY("permalan.setup.difficulty.easy", 0xFF55FF55.toInt()),
    MEDIUM("permalan.setup.difficulty.medium", 0xFFFFDD55.toInt()),
    HARD("permalan.setup.difficulty.hard", 0xFFFF5555.toInt()),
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
) : AbstractButton(x, y, width, HEIGHT, title) {

    companion object {
        const val HEIGHT = 36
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
            0xFFFFFFFF.toInt()
        } else {
            0xFF505860.toInt()
        }
        g.renderOutline(x, y, width, height, outlineColor)

        val font = Minecraft.getInstance().font
        val titleColor = if (active) 0xFFFFFFFF.toInt() else 0xFF808080.toInt()
        g.drawString(font, title, x + 6, y + 5, titleColor, true)

        val diffComp = Component.translatable(difficulty.key)
        val diffX = x + width - 6 - font.width(diffComp)
        g.drawString(font, diffComp, diffX, y + 5, difficulty.color, true)

        val timeWithSep = Component.empty().append(timeText).append(" · ")
        val timeColor = if (active) 0xFFA0A0A0.toInt() else 0xFF707070.toInt()
        g.drawString(font, timeWithSep, diffX - font.width(timeWithSep), y + 5, timeColor, true)

        val line2Y = y + 20
        val prosColor = if (active) 0xFF7FD97F.toInt() else 0xFF707070.toInt()
        val consColor = if (active) 0xFFE07070.toInt() else 0xFF707070.toInt()

        g.drawString(font, pros, x + 6, line2Y, prosColor, true)

        val prosWidth = font.width(pros)
        val gapWidth = font.width("  ")
        val maxLine2Width = width - 12
        val remaining = maxLine2Width - prosWidth - gapWidth
        if (remaining > 0) {
            val consX = x + 6 + prosWidth + gapWidth
            if (font.width(cons) <= remaining) {
                g.drawString(font, cons, consX, line2Y, consColor, true)
            } else {
                val ellipsis = "…"
                val avail = (remaining - font.width(ellipsis)).coerceAtLeast(0)
                val truncated = font.plainSubstrByWidth(cons.string, avail) + ellipsis
                g.drawString(font, truncated, consX, line2Y, consColor, true)
            }
        }
    }
}
