package app.voucherie.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

/** The code types the app can read and draw again. */
enum class CodeFormat(internal val zxing: BarcodeFormat, val label: String, val square: Boolean = false) {
    QR_CODE(BarcodeFormat.QR_CODE, "QR code", square = true),
    DATA_MATRIX(BarcodeFormat.DATA_MATRIX, "Data Matrix", square = true),
    AZTEC(BarcodeFormat.AZTEC, "Aztec", square = true),
    PDF_417(BarcodeFormat.PDF_417, "PDF417"),
    EAN_13(BarcodeFormat.EAN_13, "EAN-13"),
    EAN_8(BarcodeFormat.EAN_8, "EAN-8"),
    UPC_A(BarcodeFormat.UPC_A, "UPC-A"),
    UPC_E(BarcodeFormat.UPC_E, "UPC-E"),
    CODE_128(BarcodeFormat.CODE_128, "Code 128"),
    CODE_39(BarcodeFormat.CODE_39, "Code 39"),
    CODE_93(BarcodeFormat.CODE_93, "Code 93"),
    ITF(BarcodeFormat.ITF, "ITF"),
    CODABAR(BarcodeFormat.CODABAR, "Codabar"),
    ;

    companion object {
        fun of(name: String?) = entries.find { it.name == name }
    }
}

data class ScannedCode(val text: String, val format: CodeFormat) {
    val isWebAddress get() = Regex("(https?://|www\\.).*", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matches(text)
}

/** Black/white cells of a code, [height] is 1 for bar codes. */
class CodeMatrix(val width: Int, val height: Int, private val cells: BooleanArray) {
    operator fun get(x: Int, y: Int) = cells[y * width + x]
}

object Codes {
    /** Also tries a cleaned-up version, because ZXing cannot cope with shadows across bar codes. */
    fun read(image: PixelImage): ScannedCode? = read(image.toSource(), thorough = true) ?: read(image.blackAndWhite().toSource(), thorough = true)

    private fun PixelImage.toSource() = RGBLuminanceSource(width, height, pixels)

    /** Reads from the luminance plane of a camera preview frame. */
    fun readFrame(luminance: ByteArray, rowStride: Int, width: Int, height: Int): ScannedCode? =
        read(PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false), thorough = false)

    private fun read(source: LuminanceSource, thorough: Boolean): ScannedCode? {
        val hints = buildMap<DecodeHintType, Any> {
            put(DecodeHintType.POSSIBLE_FORMATS, CodeFormat.entries.map { it.zxing })
            if (thorough) put(DecodeHintType.TRY_HARDER, true)
        }
        val candidates = if (thorough) listOf(source, source.invert()) else listOf(source)
        for (candidate in candidates) {
            for (binarizer in listOf(HybridBinarizer(candidate), GlobalHistogramBinarizer(candidate))) {
                try {
                    val result = MultiFormatReader().decode(BinaryBitmap(binarizer), hints)
                    val format = CodeFormat.entries.find { it.zxing == result.barcodeFormat } ?: continue
                    val scanned = ScannedCode(result.text, format)
                    // Codes with binary contents would come out different when drawn again. Then the photo is all we keep.
                    if (!thorough || canRedraw(scanned)) return scanned
                } catch (_: ReaderException) {
                    // nothing found this way, try the next one
                }
            }
        }
        return null
    }

    /** Draws a code, or returns null if [text] cannot be expressed in this format. */
    fun draw(text: String, format: CodeFormat): CodeMatrix? = try {
        val hints = buildMap<EncodeHintType, Any> {
            put(EncodeHintType.MARGIN, 0)
            if (text.any { it.code > 127 }) put(EncodeHintType.CHARACTER_SET, "UTF-8")
        }
        // Size 1 makes ZXing use exactly one pixel per module; scaling happens on screen, without blur.
        val bits = MultiFormatWriter().encode(text, format.zxing, 1, 1, hints)
        CodeMatrix(bits.width, bits.height, BooleanArray(bits.width * bits.height) { bits[it % bits.width, it / bits.width] })
    } catch (_: Exception) { // ZXing reports bad contents with various unchecked exceptions
        null
    }

    /** True if drawing the code and scanning the drawing gives the same text back. */
    fun canRedraw(code: ScannedCode): Boolean {
        val matrix = draw(code.text, code.format) ?: return false
        val scale = 4
        val quiet = 12
        val rows = if (matrix.height == 1) 20 else matrix.height
        val image = PixelImage.create((matrix.width + 2 * quiet) * scale, (rows + 2 * quiet) * scale) { px, py ->
            val x = px / scale - quiet
            val y = if (matrix.height == 1) (if (py / scale - quiet in 0 until rows) 0 else -1) else py / scale - quiet
            if (x in 0 until matrix.width && y in 0 until matrix.height && matrix[x, y]) BLACK else WHITE
        }
        return try {
            val bitmap = BinaryBitmap(GlobalHistogramBinarizer(image.toSource()))
            val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(code.format.zxing), DecodeHintType.TRY_HARDER to true)
            MultiFormatReader().decode(bitmap, hints).text == code.text
        } catch (_: ReaderException) {
            false
        }
    }
}
