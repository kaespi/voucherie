package app.voucherie.core

import kotlin.math.roundToInt

internal const val BLACK = 0xff000000.toInt()
internal const val WHITE = 0xffffffff.toInt()

/** An image as plain ARGB pixels, so that the clean-up steps work and can be tested without Android. */
class PixelImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height)
    }

    fun crop(left: Int, top: Int, width: Int, height: Int) = create(width, height) { x, y -> pixels[(top + y) * this.width + left + x] }

    fun rotatedRight() = create(height, width) { x, y -> pixels[(height - 1 - x) * width + y] }

    /** @param brightness and [contrast] range from -1 to 1, 0 leaves the image unchanged */
    fun adjusted(brightness: Float, contrast: Float): PixelImage {
        if (brightness == 0f && contrast == 0f) return this
        val gain = if (contrast >= 0) 1 + 3 * contrast else 1 + contrast * 0.9f
        val table = IntArray(256) { ((it - 128) * gain + 128 + brightness * 128).roundToInt().coerceIn(0, 255) }
        return PixelImage(width, height, IntArray(pixels.size) {
            val p = pixels[it]
            BLACK or (table[p shr 16 and 255] shl 16) or (table[p shr 8 and 255] shl 8) or table[p and 255]
        })
    }

    /**
     * Pure black and white. Each pixel is compared with the average of its surroundings, which copes
     * with shadows and uneven light (Bradley's method, using an integral image).
     *
     * @param strength -1 to 1; higher values turn more of the picture black
     */
    fun blackAndWhite(strength: Float = 0f): PixelImage {
        val gray = IntArray(pixels.size) { luminance(pixels[it]) }
        val sums = LongArray((width + 1) * (height + 1))
        for (y in 0 until height) {
            var row = 0L
            for (x in 0 until width) {
                row += gray[y * width + x]
                sums[(y + 1) * (width + 1) + x + 1] = sums[y * (width + 1) + x + 1] + row
            }
        }
        // Must be clearly larger than one module of a QR code, or solid areas turn hollow.
        val radius = (maxOf(width, height) / 8).coerceAtLeast(4)
        // Large evenly dark areas are darker than the picture as a whole even if not darker than their surroundings.
        val overall = otsuThreshold(gray)
        val factor = 0.88 + 0.11 * strength
        return create(width, height) { x, y ->
            val x0 = (x - radius).coerceAtLeast(0)
            val y0 = (y - radius).coerceAtLeast(0)
            val x1 = (x + radius + 1).coerceAtMost(width)
            val y1 = (y + radius + 1).coerceAtMost(height)
            val sum = sums[y1 * (width + 1) + x1] - sums[y0 * (width + 1) + x1] - sums[y1 * (width + 1) + x0] + sums[y0 * (width + 1) + x0]
            val average = sum.toDouble() / ((x1 - x0) * (y1 - y0))
            val value = gray[y * width + x]
            if (value < average * factor || value < overall * 0.5) BLACK else WHITE
        }
    }

    /** The gray level that best separates dark from light (Otsu's method). */
    private fun otsuThreshold(gray: IntArray): Int {
        val histogram = IntArray(256)
        gray.forEach { histogram[it]++ }
        val total = gray.size.toDouble()
        val sumAll = histogram.withIndex().sumOf { (level, n) -> level.toDouble() * n }
        var below = 0.0
        var sumBelow = 0.0
        var best = 0.0
        var threshold = 128
        for (level in 0..255) {
            below += histogram[level]
            sumBelow += level.toDouble() * histogram[level]
            val above = total - below
            if (below == 0.0 || above == 0.0) continue
            val difference = sumBelow / below - (sumAll - sumBelow) / above
            val separation = below * above * difference * difference
            if (separation > best) {
                best = separation
                threshold = level
            }
        }
        return threshold
    }

    companion object {
        inline fun create(width: Int, height: Int, pixel: (x: Int, y: Int) -> Int) =
            PixelImage(width, height, IntArray(width * height).also { out ->
                for (y in 0 until height) for (x in 0 until width) out[y * width + x] = pixel(x, y)
            })

        internal fun luminance(p: Int) = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
    }
}
