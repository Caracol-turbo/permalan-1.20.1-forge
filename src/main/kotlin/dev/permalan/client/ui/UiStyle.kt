package dev.permalan.client.ui

/** Colours (0xFFRRGGBB ARGB ints) and layout sizes shared by several PermaLAN screens. */
object UiStyle {
    /** Normal text: titles, values, info status. */
    const val TEXT = 0xFFFFFFFF.toInt()

    /** Secondary text: labels, subtitles, second lines. */
    const val MUTED = 0xFFA0A0A0.toInt()

    /** Inactive or pending items, image borders. */
    const val GRAY = 0xFF808080.toInt()

    /** Image captions. */
    const val CAPTION = 0xFFC0C0C0.toInt()

    /** Errors and failed states. */
    const val ERROR = 0xFFFF5555.toInt()

    /** Warnings and notes. */
    const val WARN = 0xFFFFFF55.toInt()

    /** Success messages. */
    const val SUCCESS = 0xFF55FF55.toInt()

    /** Healthy or completed state (status and join progress). */
    const val GOOD = 0xFF55DD55.toInt()

    /** In-progress or degraded state (status and join progress). */
    const val AMBER = 0xFFFFCC44.toInt()

    /** Approaching expiry or retention warnings. */
    const val ORANGE = 0xFFFFAA00.toInt()

    /** Blocking problems in mod mismatch screens. */
    const val BLOCK = 0xFFFF8080.toInt()

    /** Border of the dark content panels. */
    const val PANEL_BORDER = 0xFF4A4A4A.toInt()

    /** Height of a standard button. */
    const val BUTTON_HEIGHT = 20
}
