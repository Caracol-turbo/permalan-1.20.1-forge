package dev.permalan.join

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation

/**
 * Host → guest, on join: "this server is the permanent world [cloudId]". No cloud credentials: a
 * guest can only use it if it already has an account for that world (it joined with the invite
 * before, or hosted it). Lets a guest who came in through the vanilla LAN list still get the
 * "keep playing?" handoff when the host leaves.
 */
data class WorldInfoPayload(val cloudId: String, val worldName: String) : CustomPacketPayload {
    override fun type() = TYPE

    companion object {
        @JvmField
        val TYPE = CustomPacketPayload.Type<WorldInfoPayload>(
            ResourceLocation.fromNamespaceAndPath("permalan", "world_info"),
        )

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, WorldInfoPayload> = StreamCodec.of(
            { buf, p ->
                buf.writeUtf(p.cloudId)
                buf.writeUtf(p.worldName)
            },
            { buf -> WorldInfoPayload(buf.readUtf(), buf.readUtf()) },
        )
    }
}
