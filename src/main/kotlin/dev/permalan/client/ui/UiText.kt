package dev.permalan.client.ui

import net.minecraft.client.gui.Font
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

private const val ELLIPSIS = "…"

/** [text] as is when it fits in [maxWidth] pixels, otherwise cut to fit with a trailing "…". */
fun Font.ellipsize(text: String, maxWidth: Int): String =
    if (width(text) <= maxWidth) {
        text
    } else {
        plainSubstrByWidth(text, (maxWidth - width(ELLIPSIS)).coerceAtLeast(0)) + ELLIPSIS
    }

/** [text] word-wrapped to [maxWidth] pixels: one entry per line, never ellipsized. Empty text has no lines. */
fun Font.wrapLines(text: Component, maxWidth: Int): List<FormattedCharSequence> =
    if (text.string.isEmpty()) emptyList() else split(text, maxWidth.coerceAtLeast(1))

/**
 * A wrapped label that screens draw every frame but only rebuild (wrap) when its text, colour or
 * width changes. The text is compared by identity: callers keep the same Component until it changes.
 */
class CachedLabel {
    private var text: net.minecraft.network.chat.Component? = null
    private var color = 0
    private var width = -1
    private var label: net.minecraft.client.gui.components.MultiLineLabel? = null

    fun get(
        text: net.minecraft.network.chat.Component,
        color: Int,
        width: Int,
        build: () -> net.minecraft.client.gui.components.MultiLineLabel,
    ): net.minecraft.client.gui.components.MultiLineLabel {
        val cached = label
        if (cached != null && text === this.text && color == this.color && width == this.width) return cached
        this.text = text
        this.color = color
        this.width = width
        return build().also { label = it }
    }
}
