package dev.permalan.client

import dev.permalan.compat.hostServer
import dev.permalan.compat.isOwner
import dev.permalan.PermaLan
import dev.permalan.join.WorldInfoPayload
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.server.level.ServerPlayer

/**
 * Links a guest to the permanent world it is playing, however it connected: through PermaLAN
 * (invite, server list) or through the vanilla "LAN World" entry. Without it, a guest who used the
 * LAN entry only saw "Connection Lost" when the host left, instead of the handoff.
 */
object GuestLink {
    /** Host side: tell a guest which permanent world this is. */
    @JvmStatic
    fun onPlayerJoined(player: ServerPlayer) {
        val server = player.hostServer as? IntegratedServer ?: return
        if (!PermaLanClient.isPermanentWorld(server)) return
        if (isOwner(server, player)) return
        val cloudId = HostController.settingsContext().cloudId ?: return
        val worldName = server.worldData.levelName.ifBlank { cloudId }
        player.connection.send(ClientboundCustomPayloadPacket(WorldInfoPayload(cloudId, worldName)))
    }

    /** Guest side: register the session as a PermaLAN guest if it was not already. */
    @JvmStatic
    fun onWorldInfo(p: WorldInfoPayload) {
        val mc = Minecraft.getInstance()
        mc.execute {
            if (ActiveJoin.current() != null) return@execute
            val accountId = PermaLanClient.store.accountForCloud(p.cloudId)
            if (accountId == null) {
                PermaLan.LOG.info("Joined permanent world '{}' without its invite on this PC: no handoff", p.worldName)
                return@execute
            }
            ActiveJoin.set(
                cloudId = p.cloudId,
                accountId = accountId,
                worldName = p.worldName,
                selfName = mc.user.name,
                role = ActiveJoin.ROLE_GUEST,
            )
            PermaLan.LOG.info("Joined permanent world '{}' from outside PermaLAN: handoff enabled", p.worldName)
        }
    }
}
