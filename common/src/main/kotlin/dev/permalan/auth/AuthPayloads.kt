package dev.permalan.auth

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation

data class AuthChallengePayload(
    val cloudId: String,
    val worldName: String,
    val nonce: ByteArray,
    val hasPub: Boolean,
) : CustomPacketPayload {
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
        val TYPE = CustomPacketPayload.Type<AuthChallengePayload>(
            ResourceLocation.fromNamespaceAndPath("permalan", "auth_challenge"),
        )

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, AuthChallengePayload> = StreamCodec.of(
            { buf, payload ->
                buf.writeUtf(payload.cloudId)
                buf.writeUtf(payload.worldName)
                buf.writeByteArray(payload.nonce)
                buf.writeBoolean(payload.hasPub)
            },
            { buf ->
                AuthChallengePayload(
                    cloudId = buf.readUtf(),
                    worldName = buf.readUtf(),
                    nonce = buf.readByteArray(32),
                    hasPub = buf.readBoolean(),
                )
            },
        )
    }
}

data class AuthAnswerPayload(
    val pub: ByteArray?,
    val sig: ByteArray,
    val cancelled: Boolean,
) : CustomPacketPayload {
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
        val TYPE = CustomPacketPayload.Type<AuthAnswerPayload>(
            ResourceLocation.fromNamespaceAndPath("permalan", "auth_answer"),
        )

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, AuthAnswerPayload> = StreamCodec.of(
            { buf, payload ->
                val pub = payload.pub
                buf.writeBoolean(pub != null)
                if (pub != null) {
                    buf.writeByteArray(pub)
                }
                buf.writeByteArray(payload.sig)
                buf.writeBoolean(payload.cancelled)
            },
            { buf ->
                val pub = if (buf.readBoolean()) buf.readByteArray(32) else null
                AuthAnswerPayload(
                    pub = pub,
                    sig = buf.readByteArray(64),
                    cancelled = buf.readBoolean(),
                )
            },
        )
    }
}
