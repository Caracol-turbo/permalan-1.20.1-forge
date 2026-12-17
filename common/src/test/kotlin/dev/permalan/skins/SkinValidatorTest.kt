package dev.permalan.skins

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SkinValidatorTest {

    private fun png(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    @Test
    fun valid64x64And64x32() {
        assertNull(SkinValidator.validate(png(64, 64)))
        assertNull(SkinValidator.validate(png(64, 32)))
    }

    @Test
    fun wrongDimensionsAreInvalid() {
        assertEquals("permalan.skin.error.invalid", SkinValidator.validate(png(32, 32)))
        assertEquals("permalan.skin.error.invalid", SkinValidator.validate(png(128, 64)))
        assertEquals("permalan.skin.error.invalid", SkinValidator.validate(png(64, 128)))
    }

    @Test
    fun notAPngIsInvalid() {
        assertEquals("permalan.skin.error.invalid", SkinValidator.validate("not a png at all, just text".toByteArray()))
        assertEquals("permalan.skin.error.invalid", SkinValidator.validate(ByteArray(0)))
        // PNG signature but IHDR width/height replaced with an enormous value.
        val tampered = png(64, 64).copyOf()
        tampered[16] = 0x7F
        assertEquals("permalan.skin.error.invalid", SkinValidator.validate(tampered))
    }

    @Test
    fun tooBigWins() {
        val valid = png(64, 64)
        val exact = valid + ByteArray(SkinValidator.MAX_BYTES - valid.size)
        assertEquals(SkinValidator.MAX_BYTES, exact.size)
        assertNull(SkinValidator.validate(exact))

        val tooBig = valid + ByteArray(SkinValidator.MAX_BYTES - valid.size + 1)
        assertEquals("permalan.skin.error.too_big", SkinValidator.validate(tooBig))
    }

    @Test
    fun sha256HexKnownVector() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            SkinValidator.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SkinValidator.sha256Hex("abc".toByteArray()),
        )
    }
}
