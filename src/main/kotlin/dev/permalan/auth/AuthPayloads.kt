package dev.permalan.auth

import net.minecraft.network.FriendlyByteBuf
//? if >=1.20.5 {
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
//?}

data class AuthChallengePayload(
    val cloudId: String,
    val worldName: String,
    val nonce: ByteArray,
    val hasPub: Boolean,
)
//? if >=1.20.5
    : CustomPacketPayload
{
    //? if >=1.20.5
    override fun type() = TYPE

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AuthChallengePayload) return false
        return cloudId == other.cloudId &&
            worldName == other.worldName &&
            nonce.contentEquals(other.nonce) &&
            hasPub == other.hasPub
    }

    override fun hashCode(): Int {
        var result = cloudId.hashCode()
        result = 31 * result + worldName.hashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + hasPub.hashCode()
        return result
    }

    companion object {
        @JvmField
        val ID = dev.permalan.compat.resourceId("permalan", "auth_challenge")

        @JvmStatic
        fun write(buf: FriendlyByteBuf, payload: AuthChallengePayload) {
            buf.writeUtf(payload.cloudId)
            buf.writeUtf(payload.worldName)
            buf.writeByteArray(payload.nonce)
            buf.writeBoolean(payload.hasPub)
        }

        @JvmStatic
        fun read(buf: FriendlyByteBuf) = AuthChallengePayload(
            cloudId = buf.readUtf(),
            worldName = buf.readUtf(),
            nonce = buf.readByteArray(32),
            hasPub = buf.readBoolean(),
        )

        //? if >=1.20.5 {
        @JvmField
        val TYPE = CustomPacketPayload.Type<AuthChallengePayload>(ID)

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, AuthChallengePayload> = StreamCodec.of(::write, ::read)
        //?}
    }
}

data class AuthAnswerPayload(
    val pub: ByteArray?,
    val sig: ByteArray,
    val cancelled: Boolean,
)
//? if >=1.20.5
    : CustomPacketPayload
{
    //? if >=1.20.5
    override fun type() = TYPE

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AuthAnswerPayload) return false
        return (if (pub == null) other.pub == null else pub.contentEquals(other.pub)) &&
            sig.contentEquals(other.sig) &&
            cancelled == other.cancelled
    }

    override fun hashCode(): Int {
        var result = pub?.contentHashCode() ?: 0
        result = 31 * result + sig.contentHashCode()
        result = 31 * result + cancelled.hashCode()
        return result
    }

    companion object {
        @JvmField
        val ID = dev.permalan.compat.resourceId("permalan", "auth_answer")

        @JvmStatic
        fun write(buf: FriendlyByteBuf, payload: AuthAnswerPayload) {
            val pub = payload.pub
            buf.writeBoolean(pub != null)
            if (pub != null) {
                buf.writeByteArray(pub)
            }
            buf.writeByteArray(payload.sig)
            buf.writeBoolean(payload.cancelled)
        }

        @JvmStatic
        fun read(buf: FriendlyByteBuf): AuthAnswerPayload {
            val pub = if (buf.readBoolean()) buf.readByteArray(32) else null
            return AuthAnswerPayload(pub = pub, sig = buf.readByteArray(64), cancelled = buf.readBoolean())
        }

        //? if >=1.20.5 {
        @JvmField
        val TYPE = CustomPacketPayload.Type<AuthAnswerPayload>(ID)

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, AuthAnswerPayload> = StreamCodec.of(::write, ::read)
        //?}
    }
}
