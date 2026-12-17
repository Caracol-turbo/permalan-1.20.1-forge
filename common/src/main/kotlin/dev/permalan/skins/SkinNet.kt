package dev.permalan.skins

import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer

/** Host-side helpers to push [SkinPayload]s to connected players. */
object SkinNet {
    @JvmStatic
    fun send(player: ServerPlayer, p: SkinPayload) {
        player.connection.send(ClientboundCustomPayloadPacket(p))
    }

    @JvmStatic
    fun broadcast(server: MinecraftServer, p: SkinPayload) {
        server.playerList.players.forEach { send(it, p) }
    }
}
