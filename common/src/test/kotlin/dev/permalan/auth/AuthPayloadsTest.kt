package dev.permalan.auth

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AuthPayloadsTest {
    private fun buf(): FriendlyByteBuf = FriendlyByteBuf(Unpooled.buffer())

    @Test
    fun `challenge payload round trips`() {
        for (hasPub in listOf(true, false)) {
            val original = AuthChallengePayload(
                cloudId = "cloud-123",
                worldName = "Mi mundo",
                nonce = ByteArray(32) { (it + 1).toByte() },
                hasPub = hasPub,
            )
            val buffer = buf()
            AuthChallengePayload.STREAM_CODEC.encode(buffer, original)
            val decoded = AuthChallengePayload.STREAM_CODEC.decode(buffer)
            assertEquals(original, decoded)
            assertEquals(original.hashCode(), decoded.hashCode())
            assertEquals(ResourceLocation.fromNamespaceAndPath("permalan", "auth_challenge"), decoded.type().id())
            assertArrayEquals(original.nonce, decoded.nonce)
        }
    }

    @Test
    fun `answer payload round trips with and without pub`() {
        val sig = ByteArray(64) { (it * 3).toByte() }
        val cases = listOf(
            AuthAnswerPayload(pub = null, sig = sig, cancelled = true),
            AuthAnswerPayload(pub = ByteArray(32) { (it + 7).toByte() }, sig = sig, cancelled = false),
        )
        for (original in cases) {
            val buffer = buf()
            AuthAnswerPayload.STREAM_CODEC.encode(buffer, original)
            val decoded = AuthAnswerPayload.STREAM_CODEC.decode(buffer)
            assertEquals(original, decoded)
            assertEquals(original.hashCode(), decoded.hashCode())
            assertEquals(ResourceLocation.fromNamespaceAndPath("permalan", "auth_answer"), decoded.type().id())
            assertArrayEquals(original.sig, decoded.sig)
            if (original.pub == null) {
                assertNull(decoded.pub)
            } else {
                assertArrayEquals(original.pub, decoded.pub)
            }
        }
    }
}
