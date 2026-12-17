package dev.permalan.skins

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import java.util.UUID

/** S2C play payload carrying a player's skin PNG (empty [png] = reset to the default skin). */
data class SkinPayload(
    val playerUuid: UUID,
    val model: String,
    val png: ByteArray,
) : CustomPacketPayload {
    override fun type() = TYPE

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SkinPayload) return false
        return playerUuid == other.playerUuid &&
            model == other.model &&
            png.contentEquals(other.png)
    }

    override fun hashCode(): Int {
        var result = playerUuid.hashCode()
        result = 31 * result + model.hashCode()
        result = 31 * result + png.contentHashCode()
        return result
    }

    companion object {
        @JvmField
        val TYPE = CustomPacketPayload.Type<SkinPayload>(
            ResourceLocation.fromNamespaceAndPath("permalan", "skin"),
        )

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, SkinPayload> = StreamCodec.of(
            { buf, payload ->
                buf.writeUUID(payload.playerUuid)
                buf.writeUtf(payload.model, 16)
                buf.writeByteArray(payload.png)
            },
            { buf ->
                SkinPayload(
                    playerUuid = buf.readUUID(),
                    model = buf.readUtf(16),
                    png = buf.readByteArray(65536),
                )
            },
        )
    }
}
