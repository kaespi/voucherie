package app.voucherie

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.graphics.createBitmap
import app.voucherie.core.Codes
import app.voucherie.core.Coupon
import app.voucherie.core.Document
import app.voucherie.core.MAX_DOCUMENT_BYTES
import app.voucherie.core.NewDocument
import app.voucherie.core.ScannedCode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.IOException

class DocumentTooLarge : Exception()

/** Attached files. Decrypted documents are only ever kept in memory, never written to disk. */
object Documents {
    private const val UNKNOWN_TYPE = "application/octet-stream"
    private const val PAGES_SEARCHED = 5
    private val handler by lazy { Handler(HandlerThread("documents").apply { start() }.looper) }

    fun isPdf(type: String) = type == "application/pdf"
    fun isImage(type: String) = type.startsWith("image/")

    /** Reads a file chosen by the user, or returns null if that is not possible. */
    fun load(context: Context, uri: Uri): NewDocument? = try {
        val resolver = context.contentResolver
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                buffer.write(chunk, 0, count)
                if (buffer.size() > MAX_DOCUMENT_BYTES) throw DocumentTooLarge()
            }
            buffer.toByteArray()
        }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment
        val cleanName = name.orEmpty().replace(Regex("[\\p{Cntrl}/\\\\]"), " ").trim().takeLast(150).ifEmpty { "?" }
        val type = resolver.getType(uri)?.takeIf { it != UNKNOWN_TYPE }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(cleanName.substringAfterLast('.', "").lowercase()) ?: UNKNOWN_TYPE
        bytes?.takeIf { it.isNotEmpty() }?.let { NewDocument(cleanName, type, it) }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** Looks for a QR or bar code in a picture or on the first pages of a PDF. */
    fun findCode(context: Context, document: NewDocument): ScannedCode? = when {
        isImage(document.type) -> Pictures.load(document.bytes)?.let { Codes.read(Pictures.toPixels(Pictures.shrink(it, 1600))) }
        isPdf(document.type) -> PdfPages.open(context, document.bytes)?.use { pdf ->
            (0 until minOf(pdf.count, PAGES_SEARCHED)).firstNotNullOfOrNull { page -> pdf.render(page, 1600)?.let { Codes.read(Pictures.toPixels(it)) } }
        }
        else -> null
    }

    /** Lets Android read [bytes] as if they were a file. */
    fun descriptor(context: Context, bytes: ByteArray): ParcelFileDescriptor =
        context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            object : ProxyFileDescriptorCallback() {
                override fun onGetSize() = bytes.size.toLong()
                override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                    val count = minOf(size.toLong(), bytes.size - offset).toInt().coerceAtLeast(0)
                    if (count > 0) bytes.copyInto(data, 0, offset.toInt(), offset.toInt() + count)
                    return count
                }
                override fun onRelease() = Unit
            },
            handler,
        )

    /** Hands the document to another app, for this one time. */
    fun viewIntent(coupon: Coupon, document: Document): Intent {
        val uri = Uri.Builder().scheme("content").authority(DocumentProvider.AUTHORITY).appendPath(coupon.id).appendPath(document.id).build()
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, document.type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** The pages of a PDF as pictures. */
class PdfPages private constructor(private val renderer: PdfRenderer) : Closeable {
    val count = renderer.pageCount

    /** Renders a page so that its longer side has [side] pixels. Null if it is damaged, or everything is closed already. */
    @Synchronized
    fun render(page: Int, side: Int): Bitmap? = try {
        renderer.openPage(page).use {
            val scale = side.toFloat() / maxOf(it.width, it.height)
            val bitmap = createBitmap((it.width * scale).toInt().coerceAtLeast(1), (it.height * scale).toInt().coerceAtLeast(1))
            bitmap.eraseColor(Color.WHITE)
            it.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        }
    } catch (_: IllegalStateException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Waits for a page being rendered, so better not called on the main thread. */
    @Synchronized
    override fun close() = renderer.close()

    companion object {
        /** Null if the file is damaged or protected by a password. */
        fun open(context: Context, bytes: ByteArray): PdfPages? {
            val descriptor = try {
                Documents.descriptor(context, bytes)
            } catch (_: IOException) {
                return null
            }
            return try {
                PdfPages(PdfRenderer(descriptor)) // closes the descriptor together with itself
            } catch (_: IOException) {
                descriptor.close()
                null
            } catch (_: SecurityException) {
                descriptor.close()
                null
            }
        }
    }
}

/**
 * Gives another app access to a document the user opens with it. The provider is not exported:
 * only an app that was handed the address by [Documents.viewIntent] may read it.
 */
class DocumentProvider : ContentProvider() {
    override fun onCreate() = true

    private fun find(uri: Uri): Pair<Coupon, Document>? = runBlocking {
        val (couponId, documentId) = uri.pathSegments.takeIf { it.size == 2 } ?: return@runBlocking null
        val repository = context!!.voucherie.repository
        repository.load()
        val coupon = repository.state.first { it.loaded }.coupons.find { it.id == couponId }
        coupon?.data?.document?.takeIf { it.id == documentId }?.let { coupon to it }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val (coupon, _) = find(uri)?.takeIf { mode == "r" } ?: throw FileNotFoundException()
        val bytes = runBlocking { context!!.voucherie.repository.document(coupon.id) } ?: throw FileNotFoundException()
        return Documents.descriptor(context!!, bytes)
    }

    override fun getType(uri: Uri): String? = find(uri)?.second?.type

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        val document = find(uri)?.second ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(
                columns.map {
                    when (it) {
                        OpenableColumns.DISPLAY_NAME -> document.name
                        OpenableColumns.SIZE -> document.size
                        else -> null
                    }
                },
            )
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        const val AUTHORITY = "app.voucherie.documents"
    }
}
