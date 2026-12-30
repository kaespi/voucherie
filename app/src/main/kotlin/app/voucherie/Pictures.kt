package app.voucherie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.core.graphics.scale
import app.voucherie.core.PixelImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/** Everything about bitmaps that is not specific to a screen. */
object Pictures {
    private const val MAX_INPUT_SIDE = 2400
    private const val MAX_STORED_SIDE = 1600
    private const val MAX_STORED_BYTES = 2_500_000

    /** Loads a picture chosen by the user, or returns null if it is not readable. */
    fun load(context: Context, uri: Uri): Bitmap? = load(
        bytes = { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException() },
        source = { ImageDecoder.createSource(context.contentResolver, uri) },
    )

    /** The same for a picture in memory. */
    fun load(bytes: ByteArray): Bitmap? = load({ bytes }, { ImageDecoder.createSource(ByteBuffer.wrap(bytes)) })

    private fun load(bytes: () -> ByteArray, source: () -> ImageDecoder.Source): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(source()) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // we need to read the pixels
                val largest = maxOf(info.size.width, info.size.height)
                if (largest > MAX_INPUT_SIDE) {
                    val factor = MAX_INPUT_SIDE.toFloat() / largest
                    decoder.setTargetSize((info.size.width * factor).toInt().coerceAtLeast(1), (info.size.height * factor).toInt().coerceAtLeast(1))
                }
            }
        } else {
            val content = bytes()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(content, 0, content.size, options)
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > MAX_INPUT_SIDE * 1.5) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(content, 0, content.size, options)
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    fun shrink(bitmap: Bitmap, maxSide: Int = MAX_INPUT_SIDE): Bitmap {
        val largest = maxOf(bitmap.width, bitmap.height)
        if (largest <= maxSide) return bitmap
        val factor = maxSide.toFloat() / largest
        return bitmap.scale((bitmap.width * factor).toInt().coerceAtLeast(1), (bitmap.height * factor).toInt().coerceAtLeast(1))
    }

    fun toPixels(bitmap: Bitmap): PixelImage {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return PixelImage(bitmap.width, bitmap.height, pixels)
    }

    fun toBitmap(image: PixelImage): Bitmap = Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888)

    /** Encoding anew also strips location and other metadata of the original photo. */
    fun encode(image: PixelImage, blackAndWhite: Boolean): ByteArray {
        val bitmap = shrink(toBitmap(image), MAX_STORED_SIDE)
        fun compress(format: Bitmap.CompressFormat, quality: Int) =
            ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()
        // PNG keeps the edges of black and white images perfectly sharp.
        if (blackAndWhite) compress(Bitmap.CompressFormat.PNG, 100).takeIf { it.size <= MAX_STORED_BYTES }?.let { return it }
        return listOf(90, 75, 50).firstNotNullOfOrNull { quality -> compress(Bitmap.CompressFormat.JPEG, quality).takeIf { it.size <= MAX_STORED_BYTES } }
            ?: compress(Bitmap.CompressFormat.JPEG, 25)
    }
}
