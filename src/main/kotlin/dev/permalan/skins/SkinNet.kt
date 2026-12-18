package dev.permalan.skins

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer

/** Host-side helpers to push [SkinPayload]s to connected players. */
object SkinNet {
    @JvmStatic
    fun send(player: ServerPlayer, p: SkinPayload) {
        dev.permalan.compat.sendCustomPayload(player, SkinPayload.ID, p, p::write)
    }

    @JvmStatic
    fun broadcast(server: MinecraftServer, p: SkinPayload) {
        server.playerList.players.forEach { send(it, p) }
    }
}
