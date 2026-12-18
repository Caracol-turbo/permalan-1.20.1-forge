package dev.permalan.skins

import net.minecraft.network.FriendlyByteBuf
//? if >=1.20.5 {
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
//?}
import java.util.UUID

/** S2C play payload carrying a player's skin PNG (empty [png] = reset to the default skin). */
data class SkinPayload(
    val playerUuid: UUID,
    val model: String,
    val png: ByteArray,
)
//? if >=1.20.5
    : CustomPacketPayload
{
    fun write(buf: FriendlyByteBuf) {
        buf.writeUUID(playerUuid)
        buf.writeUtf(model, 16)
        buf.writeByteArray(png)
    }

    //? if >=1.20.5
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
        val ID = dev.permalan.compat.resourceId("permalan", "skin")

        @JvmStatic
        fun read(buf: FriendlyByteBuf) = SkinPayload(
            playerUuid = buf.readUUID(),
            model = buf.readUtf(16),
            png = buf.readByteArray(65536),
        )

        //? if >=1.20.5 {
        @JvmField
        val TYPE = CustomPacketPayload.Type<SkinPayload>(ID)

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, SkinPayload> =
            StreamCodec.of({ buf, p -> p.write(buf) }, ::read)
        //?}
    }
}
