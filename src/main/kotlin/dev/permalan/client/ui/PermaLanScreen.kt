package dev.permalan.client.ui

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * Base for PermaLAN's own screens. Modpacks often have bright worlds and title panoramas, and a
 * screen opened in-world only gets a light blur: darken whatever is behind so the text stays
 * readable on any of them.
 */
abstract class PermaLanScreen(title: Component) : Screen(title) {
    //? if >=1.20.5 {
    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick)
    //?} else {
    /*override fun renderBackground(guiGraphics: GuiGraphics) {
        super.renderBackground(guiGraphics)
    *///?}
        guiGraphics.fill(0, 0, width, height, BACKGROUND_DIM_COLOR)
    }

    //? if <1.20.5 {
    /*// Before 1.20.5 Screen.render draws no background: draw it under the widgets.
    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        renderBackground(guiGraphics)
        super.render(guiGraphics, mouseX, mouseY, partialTick)
    }
    *///?}

    companion object {
        const val BACKGROUND_DIM_COLOR: Int = 0x88000000.toInt()
    }
}

/** A vanilla yes/no question with the same darkened background as [PermaLanScreen]. */
class PermaLanConfirmScreen(
    callback: it.unimi.dsi.fastutil.booleans.BooleanConsumer,
    title: Component,
    message: Component,
    yes: Component,
    no: Component,
) : net.minecraft.client.gui.screens.ConfirmScreen(callback, title, message, yes, no) {
    //? if >=1.20.5 {
    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick)
    //?} else {
    /*override fun renderBackground(guiGraphics: GuiGraphics) {
        super.renderBackground(guiGraphics)
    *///?}
        guiGraphics.fill(0, 0, width, height, PermaLanScreen.BACKGROUND_DIM_COLOR)
    }

    //? if <1.20.5 {
    /*override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        renderBackground(guiGraphics)
        super.render(guiGraphics, mouseX, mouseY, partialTick)
    }
    *///?}
}
