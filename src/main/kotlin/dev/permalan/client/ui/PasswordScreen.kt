package dev.permalan.client.ui

import dev.permalan.compat.show
import dev.permalan.compat.colored
import dev.permalan.compat.drawCentered
import dev.permalan.compat.textFormatter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.network.chat.Style

class PasswordScreen(
    private val worldName: String,
    private val register: Boolean,
    private val onDone: (CharArray?) -> Unit,
    /**
     * The vanilla connecting screen this one covers. During login/configuration that screen is what ticks the
     * network connection (and notices a disconnect), so keep ticking it and go back to it when done.
     */
    private val underlying: Screen? = null,
) : PermaLanScreen(
    Component.translatable(if (register) "permalan.auth.title_create" else "permalan.auth.title_enter")
) {

    private var password: String = ""
    private var confirmation: String = ""
    private var finished: Boolean = false

    private var passwordBox: EditBox? = null
    private var confirmBox: EditBox? = null
    private var okButton: Button? = null
    private var mismatchY: Int = 0
    private var noteY: Int = 0

    override fun init() {
        val centerX = width / 2
        val boxX = centerX - BOX_WIDTH / 2
        var y = BOX_TOP

        val box = EditBox(
            font,
            boxX,
            y,
            BOX_WIDTH,
            BUTTON_HEIGHT,
            Component.translatable("permalan.auth.title_enter"),
        )
        box.setMaxLength(MAX_LENGTH)
        box.value = password
        box.textFormatter { text, _ -> FormattedCharSequence.forward("*".repeat(text.length), Style.EMPTY) }
        box.setResponder { text ->
            password = text
            refreshOk()
        }
        addRenderableWidget(box)
        passwordBox = box
        y += BUTTON_HEIGHT + 4

        if (register) {
            val confirm = EditBox(
                font,
                boxX,
                y,
                BOX_WIDTH,
                BUTTON_HEIGHT,
                Component.translatable("permalan.auth.confirm"),
            )
            confirm.setMaxLength(MAX_LENGTH)
            confirm.setHint(Component.translatable("permalan.auth.confirm"))
            confirm.value = confirmation
            confirm.textFormatter { text, _ -> FormattedCharSequence.forward("*".repeat(text.length), Style.EMPTY) }
            confirm.setResponder { text ->
                confirmation = text
                refreshOk()
            }
            addRenderableWidget(confirm)
            confirmBox = confirm
            y += BUTTON_HEIGHT + 4
            mismatchY = y
            y += 12
        } else {
            confirmBox = null
            mismatchY = 0
        }
        noteY = y

        val btnY = height - 26
        val halfW = (BOX_WIDTH - GAP) / 2
        val okBtn = Button.builder(Component.translatable("permalan.settings.list.done")) {
            finish(password.toCharArray())
        }.bounds(boxX, btnY, halfW, BUTTON_HEIGHT).build()
        okButton = okBtn
        addRenderableWidget(okBtn)

        addRenderableWidget(
            Button.builder(Component.translatable("permalan.settings.cancel")) {
                finish(null)
            }.bounds(boxX + halfW + GAP, btnY, halfW, BUTTON_HEIGHT).build()
        )
        refreshOk()
    }

    //? if >=1.21.9 {
    /*override fun keyPressed(event: net.minecraft.client.input.KeyEvent): Boolean =
        onKey(event.key(), event.scancode(), event.modifiers()) || super.keyPressed(event)
    *///?} else {
    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean =
        onKey(keyCode, scanCode, modifiers) || super.keyPressed(keyCode, scanCode, modifiers)
    //?}

    @Suppress("UNUSED_PARAMETER")
    private fun onKey(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if ((keyCode == KEY_ENTER || keyCode == KEY_KP_ENTER) && okButton?.active == true) {
            finish(password.toCharArray())
            return true
        }
        return false
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, 12, UiStyle.TEXT)
        guiGraphics.drawCenteredString(font, worldName, centerX, 24, 0xFFAAAAAA.toInt())

        if (register) {
            val a = passwordBox?.value ?: ""
            val b = confirmBox?.value ?: ""
            if (a.isNotEmpty() && b.isNotEmpty() && a != b) {
                guiGraphics.drawCenteredString(
                    font,
                    Component.translatable("permalan.auth.mismatch"),
                    centerX,
                    mismatchY,
                    COLOR_ERROR,
                )
            }
        }

        noteLabel.get(note, noteColor, BOX_WIDTH + 80) {
            MultiLineLabel.create(font, colored(note, noteColor), BOX_WIDTH + 80)
        }.drawCentered(guiGraphics, centerX, noteY, font.lineHeight + 1)
    }

    private val noteLabel = CachedLabel()
    private val note: Component = Component.translatable("permalan.auth.note")
    private val noteColor = 0xFFAAAAAA.toInt()

    override fun onClose() {
        finish(null)
    }

    override fun tick() {
        super.tick()
        underlying?.tick()
    }

    private fun refreshOk() {
        okButton?.active = password.length >= MIN_LENGTH && (!register || confirmation == password)
    }

    private fun finish(pw: CharArray?) {
        if (finished) return
        finished = true
        Minecraft.getInstance().show(underlying)
        onDone(pw)
    }

    private companion object {
        private const val BOX_WIDTH = 200
        private const val BOX_TOP = 40
        private const val BUTTON_HEIGHT = UiStyle.BUTTON_HEIGHT
        private const val GAP = 6
        private const val MAX_LENGTH = 64
        private const val MIN_LENGTH = 4
        private const val COLOR_ERROR = UiStyle.ERROR
        private const val KEY_ENTER = 257
        private const val KEY_KP_ENTER = 335
    }
}
