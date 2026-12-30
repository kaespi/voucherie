package app.voucherie.ui

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.voucherie.Documents
import app.voucherie.MainViewModel
import app.voucherie.PdfPages
import app.voucherie.Pictures
import app.voucherie.R
import app.voucherie.core.Coupon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/** Name and size of a document, with a button or whatever [action] is. */
@Composable
fun DocumentCard(name: String, size: Int, onClick: (() -> Unit)? = null, action: @Composable () -> Unit = {}) {
    val content = @Composable {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(name, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                Text(Formatter.formatShortFileSize(LocalContext.current, size.toLong()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            action()
        }
    }
    if (onClick != null) OutlinedCard(onClick, Modifier.fillMaxWidth()) { content() } else OutlinedCard(Modifier.fillMaxWidth()) { content() }
}

/** What can be shown of a document. */
private sealed interface Content {
    data object Loading : Content
    data class Message(val text: Int) : Content
    class Picture(val bitmap: Bitmap) : Content
    class Pdf(val pages: PdfPages) : Content
}

/** Shows PDFs and pictures inside the app, bright like a code, because there may be one in it. */
@Composable
fun DocumentScreen(model: MainViewModel, coupon: Coupon) {
    val document = coupon.data.document
    if (document == null) { // somebody else removed it
        LaunchedEffect(Unit) { model.back() }
        return
    }
    val context = LocalContext.current
    var content by remember(document.id) { mutableStateOf<Content>(Content.Loading) }
    var page by rememberSaveable(document.id) { mutableIntStateOf(0) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    FullBrightness()
    StatusBarIcons(dark = true)

    LaunchedEffect(document.id) {
        content = withContext(Dispatchers.IO) {
            val bytes = model.repository.document(coupon.id)
            when {
                bytes == null -> Content.Message(R.string.document_unavailable)
                Documents.isPdf(document.type) -> PdfPages.open(context, bytes)?.let { Content.Pdf(it) }
                Documents.isImage(document.type) -> Pictures.load(bytes)?.let { Content.Picture(it) }
                else -> null
            } ?: Content.Message(R.string.document_no_preview)
        }
    }
    DisposableEffect(content) {
        val pdf = (content as? Content.Pdf)?.pages
        onDispose { if (pdf != null) thread { pdf.close() } }
    }

    Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::back) { Icon(Icons.Default.Close, str(R.string.back), tint = Color.Black) }
            Text(document.name, Modifier.weight(1f), Color.Black, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            IconButton({ confirm = true }) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, str(R.string.open_elsewhere), tint = Color.Black) }
        }
        when (val shown = content) {
            Content.Loading -> Box(Modifier.weight(1f), Alignment.Center) { CircularProgressIndicator() }
            is Content.Message -> Box(Modifier.weight(1f).padding(32.dp), Alignment.Center) { Text(str(shown.text), color = Color.Black, textAlign = TextAlign.Center) }
            is Content.Picture -> ZoomableImage(shown.bitmap, document.name, Modifier.weight(1f))
            is Content.Pdf -> {
                var bitmap by remember(shown) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(shown, page) {
                    // Sharper than the screen, so that small print stays readable when enlarged.
                    bitmap = withContext(Dispatchers.IO) { shown.pages.render(page, PAGE_PIXELS) }
                }
                Box(Modifier.weight(1f), Alignment.Center) {
                    bitmap?.let { ZoomableImage(it, document.name, Modifier.fillMaxSize()) } ?: CircularProgressIndicator()
                }
                if (shown.pages.count > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                    val tint = { enabled: Boolean -> if (enabled) Color.Black else Color.LightGray }
                    IconButton({ page-- }, enabled = page > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, str(R.string.previous_page), tint = tint(page > 0)) }
                    Text(str(R.string.page_of, page + 1, shown.pages.count), color = Color.Black)
                    val more = page < shown.pages.count - 1
                    IconButton({ page++ }, enabled = more) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, str(R.string.next_page), tint = tint(more)) }
                }
            }
        }
    }
    if (confirm) ConfirmDialog(str(R.string.open_elsewhere), str(R.string.open_elsewhere_text), str(R.string.open), { confirm = false }) {
        try {
            context.startActivity(Documents.viewIntent(coupon, document))
        } catch (_: ActivityNotFoundException) {
            model.message(R.string.error_no_app)
        }
    }
}

private const val PAGE_PIXELS = 3000

/** Enlarged with two fingers, moved with one. */
@Composable
private fun ZoomableImage(bitmap: Bitmap, description: String, modifier: Modifier) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var pan by remember(bitmap) { mutableStateOf(Offset.Zero) }
    Box(
        modifier.fillMaxWidth().clipToBounds().pointerInput(bitmap) {
            detectTransformGestures { centroid, drag, change, _ ->
                val before = zoom
                zoom = (zoom * change).coerceIn(1f, 6f)
                // What is between the fingers stays there.
                val center = Offset(size.width / 2f, size.height / 2f)
                val moved = (pan - (centroid - center)) * (zoom / before) + (centroid - center) + drag
                val limit = Offset(size.width, size.height) * ((zoom - 1) / 2)
                pan = Offset(moved.x.coerceIn(-limit.x, limit.x), moved.y.coerceIn(-limit.y, limit.y))
            }
        },
    ) {
        Image(
            bitmap.asImageBitmap(), description,
            Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y), contentScale = ContentScale.Fit,
        )
    }
}

private fun Offset(x: Int, y: Int) = Offset(x.toFloat(), y.toFloat())
