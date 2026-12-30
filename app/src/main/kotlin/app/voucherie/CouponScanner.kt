package app.voucherie

import android.graphics.Bitmap
import app.voucherie.core.CodeFormat
import app.voucherie.core.Codes
import app.voucherie.core.CouponDraft
import app.voucherie.core.CouponReader
import app.voucherie.core.ScannedCode
import app.voucherie.core.TextLine
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Finds texts and codes in a picture. */
interface PictureReader {
    suspend fun texts(picture: Bitmap): List<TextLine>
    suspend fun codes(picture: Bitmap): List<ScannedCode>
}

/**
 * Google's ML Kit. Its neural networks are part of the app and run on the phone; pictures and texts are not sent anywhere.
 * The usage statistics it would send to Google are switched off in the manifest.
 */
object MlKitReader : PictureReader {
    override suspend fun texts(picture: Bitmap): List<TextLine> =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
            val lines = recognizer.process(InputImage.fromBitmap(picture, 0)).await().textBlocks.flatMap { it.lines }
            TextLine.upright(lines.mapNotNull { line -> line.cornerPoints?.takeIf { it.size == 4 }?.map { it.x.toFloat() to it.y.toFloat() }?.let { line.text to it } })
        }

    override suspend fun codes(picture: Bitmap): List<ScannedCode> =
        BarcodeScanning.getClient().use { scanner ->
            scanner.process(InputImage.fromBitmap(picture, 0)).await().mapNotNull { code ->
                val text = code.rawValue ?: return@mapNotNull null
                formats[code.format]?.let { ScannedCode(text, it) }
            }
        }

    private val formats = mapOf(
        Barcode.FORMAT_QR_CODE to CodeFormat.QR_CODE,
        Barcode.FORMAT_DATA_MATRIX to CodeFormat.DATA_MATRIX,
        Barcode.FORMAT_AZTEC to CodeFormat.AZTEC,
        Barcode.FORMAT_PDF417 to CodeFormat.PDF_417,
        Barcode.FORMAT_EAN_13 to CodeFormat.EAN_13,
        Barcode.FORMAT_EAN_8 to CodeFormat.EAN_8,
        Barcode.FORMAT_UPC_A to CodeFormat.UPC_A,
        Barcode.FORMAT_UPC_E to CodeFormat.UPC_E,
        Barcode.FORMAT_CODE_128 to CodeFormat.CODE_128,
        Barcode.FORMAT_CODE_39 to CodeFormat.CODE_39,
        Barcode.FORMAT_CODE_93 to CodeFormat.CODE_93,
        Barcode.FORMAT_ITF to CodeFormat.ITF,
        Barcode.FORMAT_CODABAR to CodeFormat.CODABAR,
    )

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { waiting ->
        addOnSuccessListener { waiting.resume(it) }
        addOnFailureListener { waiting.resumeWithException(it) }
    }
}

/** What was read from the picture of a coupon, and the picture itself as it is stored. */
class ScannedCoupon(val draft: CouponDraft, val image: ByteArray)

class CouponScanner(private val reader: PictureReader) {
    suspend fun scan(picture: Bitmap, knownTitles: Collection<String>): ScannedCoupon = withContext(Dispatchers.Default) {
        val image = async { Pictures.encode(Pictures.toPixels(picture), blackAndWhite = false) }
        val texts = async { reader.texts(picture) }
        // Codes that would come out different when drawn again are left to the photo.
        val codes = reader.codes(picture).distinct().filter(Codes::canRedraw)
        val draft = CouponReader.read(texts.await(), codes, LocalDate.now(), knownTitles, monthFirst = Locale.getDefault().country == "US")
        ScannedCoupon(draft, image.await())
    }
}
