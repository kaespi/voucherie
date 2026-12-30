package app.voucherie.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Random

class ImageTest {
    /** Draws a code like a phone would photograph it: dim, low contrast, a shadow across, noise. */
    private fun photo(matrix: CodeMatrix, scale: Int, dark: Int = 60, light: Int = 150, noise: Int = 0): PixelImage {
        val quiet = 6
        val rows = if (matrix.height == 1) 30 else matrix.height
        val random = Random(1)
        val width = (matrix.width + 2 * quiet) * scale
        return PixelImage.create(width, (rows + 2 * quiet) * scale) { px, py ->
            val x = px / scale - quiet
            val y = py / scale - quiet
            val black = x in 0 until matrix.width && y in 0 until rows && matrix[x, if (matrix.height == 1) 0 else y]
            val shade = 1.0 - 0.6 * px / width
            val gray = (((if (black) dark else light) + random.nextInt(noise + 1)) * shade).toInt().coerceIn(0, 255)
            BLACK or (gray shl 16) or (gray shl 8) or gray
        }
    }

    private val samples = mapOf(
        CodeFormat.QR_CODE to "https://example.com/v?c=ÄÖ-123", CodeFormat.DATA_MATRIX to "DM12345", CodeFormat.AZTEC to "Aztec code",
        CodeFormat.PDF_417 to "PDF417 voucher 998877", CodeFormat.EAN_13 to "7612345678900", CodeFormat.EAN_8 to "96385074",
        CodeFormat.UPC_A to "036000291452", CodeFormat.CODE_128 to "GIFT-0042-ab", CodeFormat.CODE_39 to "ABC-123",
        CodeFormat.CODE_93 to "CODE93", CodeFormat.ITF to "12345678901231",
    )

    @Test
    fun `reads every code type it draws`() {
        for ((format, text) in samples) {
            val matrix = Codes.draw(text, format)
            assertNotNull("$format", matrix)
            assertEquals("$format", ScannedCode(text, format), Codes.read(photo(matrix!!, 4, dark = 0, light = 255)))
        }
    }

    @Test
    fun `reads codes from a poor photo after clean-up`() {
        for (format in listOf(CodeFormat.QR_CODE, CodeFormat.EAN_13, CodeFormat.CODE_128)) {
            val picture = photo(Codes.draw(samples.getValue(format), format)!!, 5, noise = 15)
            assertEquals("$format", samples.getValue(format), Codes.read(picture.blackAndWhite())?.text)
        }
    }

    @Test
    fun `black and white removes the shadow`() {
        val matrix = Codes.draw("clean me", CodeFormat.QR_CODE)!!
        val clean = photo(matrix, 6, noise = 10).blackAndWhite()
        val expected = photo(matrix, 6, dark = 0, light = 255)
        val wrong = clean.pixels.indices.count { (clean.pixels[it] == BLACK) != (PixelImage.luminance(expected.pixels[it]) < 50) }
        assert(wrong < clean.pixels.size / 100) { "$wrong of ${clean.pixels.size} pixels wrong" }
    }

    @Test
    fun `finds nothing in a picture without code, and refuses impossible contents`() {
        val random = Random(2)
        assertNull(Codes.read(PixelImage.create(200, 200) { _, _ -> BLACK or random.nextInt(0xffffff) }))
        assertNull(Codes.draw("not digits", CodeFormat.EAN_13))
        assertNull(Codes.draw("", CodeFormat.QR_CODE))
    }

    @Test
    fun `reads a camera frame with padding`() {
        val picture = photo(Codes.draw("voucherie-contact", CodeFormat.QR_CODE)!!, 6)
        val stride = picture.width + 17
        val frame = ByteArray(stride * picture.height)
        for (y in 0 until picture.height) for (x in 0 until picture.width) {
            frame[y * stride + x] = PixelImage.luminance(picture.pixels[y * picture.width + x]).toByte()
        }
        assertEquals("voucherie-contact", Codes.readFrame(frame, stride, picture.width, picture.height)?.text)
    }

    @Test
    fun `crops, rotates and adjusts`() {
        val image = PixelImage(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))
        assertArrayEquals(intArrayOf(2, 3, 5, 6), image.crop(1, 0, 2, 2).pixels)
        val turned = image.rotatedRight()
        assertEquals(2 to 3, turned.width to turned.height)
        assertArrayEquals(intArrayOf(4, 1, 5, 2, 6, 3), turned.pixels)
        assertArrayEquals(image.pixels, turned.rotatedRight().rotatedRight().rotatedRight().pixels)
        assertSame(image, image.adjusted(0f, 0f))
        val gray = PixelImage(2, 1, intArrayOf(0xff404040.toInt(), 0xffc0c0c0.toInt()))
        assertArrayEquals(intArrayOf(BLACK, WHITE), gray.adjusted(0f, 1f).pixels)
    }
}
