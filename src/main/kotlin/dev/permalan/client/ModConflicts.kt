package dev.permalan.client

import dev.permalan.compat.toastSink
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component

/**
 * Other installed mods that do not mix well with PermaLAN. Players may install whatever they like:
 * this only tells them once per launch, on the title screen, what to expect and what to remove.
 */
object ModConflicts {
    /** Mods that also open the world to other players (LAN settings, own relay or friends hosting). */
    private val LAN_MANAGERS = linkedMapOf(
        "customlan" to "Custom LAN",
        "mcwifipnp" to "LAN World Plug-n-Play",
        "world-host" to "World Host",
        "essential-container" to "Essential",
    )

    /** Pairs that crash the game when a world opens (both mods replace the same vanilla call). */
    private val CRASH_PAIRS = listOf(
        Triple("e4mc", "krypton", "e4mc + Krypton"),
        Triple("e4mc", "customlan", "e4mc + Custom LAN"),
    )

    fun lanManagers(ids: Set<String>): List<String> = LAN_MANAGERS.filterKeys { it in ids }.values.toList()

    fun crashPairs(ids: Set<String>): List<String> =
        CRASH_PAIRS.filter { (a, b, _) -> a in ids && b in ids }.map { it.third }

    private fun installedIds(): Set<String> = try {
        PermaLan.modListProvider().map { it.substringBefore('@') }.toSet()
    } catch (_: Exception) {
        emptySet()
    }

    private var shown = false

    /** Called every client tick; shows the warnings the first time the title screen is up. */
    fun tick(mc: Minecraft) {
        if (shown || mc.screen !is TitleScreen) return
        shown = true
        val ids = installedIds()
        val crashes = crashPairs(ids)
        val managers = lanManagers(ids)
        if (crashes.isNotEmpty()) {
            PermaLan.LOG.warn("Mods that crash the game together are installed: {}", crashes)
            mc.toastSink.addToast(
                SystemToast.multiline(
                    mc,
                    SystemToast.SystemToastId.UNSECURE_SERVER_WARNING,
                    Component.translatable("permalan.conflicts.crash.title"),
                    Component.translatable("permalan.conflicts.crash.body", crashes.joinToString(", ")),
                ),
            )
        }
        if (managers.isNotEmpty()) {
            PermaLan.LOG.warn("Other mods that open the world to other players are installed: {}", managers)
            mc.toastSink.addToast(
                SystemToast.multiline(
                    mc,
                    SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                    Component.translatable("permalan.conflicts.lan.title"),
                    Component.translatable("permalan.conflicts.lan.body", managers.joinToString(", ")),
                ),
            )
        }
    }
}
