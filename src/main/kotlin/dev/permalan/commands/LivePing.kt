package dev.permalan.commands

import dev.permalan.compat.hostServer
import net.minecraft.server.level.ServerPlayer
//? if >=1.20.2 {
import net.minecraft.network.protocol.common.ClientboundPingPacket
//?} else
/*import net.minecraft.network.protocol.game.ClientboundPingPacket*/
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Measures a player's round trip right now: the server sends a vanilla ping packet and times the
 * client's pong. Minecraft's own latency is a slow moving average refreshed every 15 seconds, so
 * it keeps showing a spike for minutes after it is over.
 */
object LivePing {
    private const val TIMEOUT_MS = 5_000L

    // Ids in our own range, so pongs for other mods' pings are left alone.
    private const val ID_TAG = 0x5E000000
    private val nextId = AtomicInteger(0)

    private class Pending(val sentNs: Long, val done: (Int?) -> Unit)

    private val pending = ConcurrentHashMap<Int, Pending>()

    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "PermaLAN-Ping").apply { isDaemon = true }
    }

    /** Calls [done] on the server thread with the round trip in ms, or null after 5 s without a reply. */
    fun measure(player: ServerPlayer, done: (Int?) -> Unit) {
        val server = player.hostServer
        val id = ID_TAG or (nextId.incrementAndGet() and 0x00FFFFFF)
        val finish: (Int?) -> Unit = { ms -> server.execute { done(ms) } }
        pending[id] = Pending(System.nanoTime(), finish)
        timer.schedule({ pending.remove(id)?.done?.invoke(null) }, TIMEOUT_MS, TimeUnit.MILLISECONDS)
        player.connection.send(ClientboundPingPacket(id))
    }

    /** Called for every pong the server receives; true when it answered one of our pings. */
    @JvmStatic
    fun onPong(id: Int): Boolean {
        if ((id and 0x7F000000) != ID_TAG) return false
        val p = pending.remove(id) ?: return true
        p.done(((System.nanoTime() - p.sentNs) / 1_000_000L).toInt())
        return true
    }
}
