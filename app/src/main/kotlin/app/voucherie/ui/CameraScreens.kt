package app.voucherie.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.voucherie.Pictures
import app.voucherie.R
import app.voucherie.core.Codes
import app.voucherie.core.PixelImage
import app.voucherie.core.ScannedCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Takes the picture inside the app instead of with the phone's camera app: this way the voucher
 * never lands in the gallery, from where it could be backed up to some cloud.
 */
@Composable
fun PhotoScreen(onBack: () -> Unit, onPhoto: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val controller = rememberCamera(CameraController.IMAGE_CAPTURE)
    var taking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    CameraFrame(controller, str(if (failed) R.string.photo_failed else R.string.photo_hint), onBack) {
        LargeFloatingActionButton(
            {
                if (!taking) {
                    taking = true
                    failed = false
                    takePhoto(context, controller) { photo ->
                        taking = false
                        if (photo != null) onPhoto(photo) else failed = true
                    }
                }
            },
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp),
        ) {
            if (taking) CircularProgressIndicator() else Icon(Icons.Outlined.PhotoCamera, str(R.string.take_photo), Modifier.size(36.dp))
        }
    }
}

private fun takePhoto(context: Context, controller: CameraController, onResult: (Bitmap?) -> Unit) {
    controller.takePicture(
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) = onResult(
                image.use {
                    val small = Pictures.shrink(it.toBitmap())
                    val turn = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }
                    Bitmap.createBitmap(small, 0, 0, small.width, small.height, turn, true)
                },
            )

            override fun onError(exception: ImageCaptureException) = onResult(null)
        },
    )
}

/** Scans continuously until [onCode] has been called once with something [accept]able. */
@Composable
fun ScanScreen(hint: String, onBack: () -> Unit, accept: (ScannedCode) -> Boolean, onCode: (ScannedCode) -> Unit) {
    val controller = rememberCamera(CameraController.IMAGE_ANALYSIS)
    val context = LocalContext.current
    val currentAccept by rememberUpdatedState(accept)
    val currentOnCode by rememberUpdatedState(onCode)
    DisposableEffect(controller) {
        val worker = Executors.newSingleThreadExecutor()
        var done = false
        controller.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        controller.setImageAnalysisAnalyzer(worker) { frame ->
            val code = frame.use {
                val plane = it.planes[0]
                // The last row may be shorter than the row stride, so copy into a full-size array.
                val bytes = ByteArray(plane.rowStride * it.height)
                plane.buffer.get(bytes, 0, min(plane.buffer.remaining(), bytes.size))
                Codes.readFrame(bytes, plane.rowStride, it.width, it.height)
            }
            if (code != null) ContextCompat.getMainExecutor(context).execute {
                if (!done && currentAccept(code)) {
                    done = true
                    currentOnCode(code)
                }
            }
        }
        onDispose {
            controller.clearImageAnalysisAnalyzer()
            worker.shutdown()
        }
    }
    CameraFrame(controller, hint, onBack) {}
}

@Composable
private fun rememberCamera(useCase: Int): LifecycleCameraController {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val controller = remember { LifecycleCameraController(context).apply { setEnabledUseCases(useCase) } }
    DisposableEffect(owner) {
        controller.bindToLifecycle(owner)
        onDispose { controller.unbind() }
    }
    return controller
}

@Composable
private fun CameraFrame(controller: LifecycleCameraController, hint: String, onBack: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    StatusBarIcons(dark = false)
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var torch by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) launcher.launch(Manifest.permission.CAMERA) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (allowed) {
            AndroidView({ PreviewView(it).apply { this.controller = controller } }, Modifier.fillMaxSize())
            content()
        } else {
            Column(Modifier.align(Alignment.Center).padding(32.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                Text(str(R.string.camera_needed), color = Color.White, textAlign = TextAlign.Center)
                // After two refusals Android no longer asks, then only the system settings help.
                Button({
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text(str(R.string.open_settings)) }
            }
        }
        Row(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).statusBarsPadding().padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back), tint = Color.White) }
            Text(hint, Modifier.weight(1f), Color.White, style = MaterialTheme.typography.bodyMedium)
            if (allowed) IconButton({ torch = !torch; controller.enableTorch(torch) }) {
                Icon(if (torch) Icons.Outlined.FlashOn else Icons.Outlined.FlashOff, str(R.string.light), tint = Color.White)
            }
        }
    }
}

class CropResult(val image: ByteArray, val code: ScannedCode?)

/** Cutting out the code and improving the picture. The preview is always what will be stored. */
@Composable
fun CropScreen(picture: Bitmap, onBack: () -> Unit, onDone: (CropResult) -> Unit) {
    var original by remember(picture) { mutableStateOf<PixelImage?>(null) }
    var preview by remember(picture) { mutableStateOf(picture) }
    var crop by remember(picture) { mutableStateOf(Rect(0.06f, 0.06f, 0.94f, 0.94f)) }
    var blackAndWhite by remember(picture) { mutableStateOf(false) }
    var brightness by remember(picture) { mutableFloatStateOf(0f) }
    var contrast by remember(picture) { mutableFloatStateOf(0f) }
    var working by remember(picture) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    StatusBarIcons(dark = false)

    LaunchedEffect(picture) { original = withContext(Dispatchers.Default) { Pictures.toPixels(picture) } }
    LaunchedEffect(original, blackAndWhite, brightness, contrast) {
        val image = original ?: return@LaunchedEffect
        delay(40) // while a slider moves, only its latest position is worth computing
        preview = withContext(Dispatchers.Default) {
            val small = Pictures.toPixels(Pictures.shrink(Pictures.toBitmap(image), 1000))
            Pictures.toBitmap(small.improved(blackAndWhite, brightness, contrast))
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF101412)).safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back), tint = Color.White) }
            Text(str(R.string.crop_title), Modifier.weight(1f), Color.White, style = MaterialTheme.typography.titleMedium)
            IconButton({
                original?.let { image ->
                    scope.launch {
                        original = withContext(Dispatchers.Default) { image.rotatedRight() }
                        crop = Rect(1 - crop.bottom, crop.left, 1 - crop.top, crop.right)
                    }
                }
            }) { Icon(Icons.AutoMirrored.Filled.RotateRight, str(R.string.rotate), tint = Color.White) }
        }
        CropArea(preview, crop, { crop = it }, Modifier.weight(1f).fillMaxWidth().padding(16.dp))
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, MaterialTheme.shapes.large).padding(16.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(blackAndWhite, { blackAndWhite = !blackAndWhite }, { Text(str(R.string.black_and_white)) })
            Adjust(str(R.string.brightness), brightness) { brightness = it }
            Adjust(str(R.string.contrast), contrast, enabled = !blackAndWhite) { contrast = it }
            Button(
                {
                    val image = original ?: return@Button
                    working = true
                    scope.launch {
                        val result = withContext(Dispatchers.Default) { finish(image, crop, blackAndWhite, brightness, contrast) }
                        onDone(result)
                    }
                },
                Modifier.fillMaxWidth(), enabled = original != null && !working,
            ) { if (working) CircularProgressIndicator(Modifier.size(20.dp)) else Text(str(R.string.use_picture)) }
        }
    }
}

private fun PixelImage.improved(blackAndWhite: Boolean, brightness: Float, contrast: Float) =
    if (blackAndWhite) blackAndWhite(strength = -brightness) else adjusted(brightness, contrast)

private fun finish(image: PixelImage, crop: Rect, blackAndWhite: Boolean, brightness: Float, contrast: Float): CropResult {
    val left = (crop.left * image.width).roundToInt().coerceIn(0, image.width - 1)
    val top = (crop.top * image.height).roundToInt().coerceIn(0, image.height - 1)
    val width = (crop.width * image.width).roundToInt().coerceIn(1, image.width - left)
    val height = (crop.height * image.height).roundToInt().coerceIn(1, image.height - top)
    val cut = image.crop(left, top, width, height)
    val improved = cut.improved(blackAndWhite, brightness, contrast)
    // Smaller copies are read much faster and just as well.
    fun read(source: PixelImage, side: Int) = Codes.read(Pictures.toPixels(Pictures.shrink(Pictures.toBitmap(source), side)))
    val code = read(cut, 1600)
        ?: (if (blackAndWhite || improved === cut) null else read(improved, 1600)) // reading tries black and white by itself
        ?: read(image, 1200) // if the frame was drawn too tightly, the code may still be readable in the whole picture
    return CropResult(Pictures.encode(improved, blackAndWhite), code)
}

@Composable
private fun Adjust(label: String, value: Float, enabled: Boolean = true, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(96.dp))
        Slider(value, onChange, Modifier.weight(1f).semantics { contentDescription = label }, enabled, valueRange = -1f..1f)
    }
}

/** Shows [bitmap] with a frame whose corners, edges and inside can be dragged. [crop] is in fractions of the picture. */
@Composable
private fun CropArea(bitmap: Bitmap, crop: Rect, onCrop: (Rect) -> Unit, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val scale = min(constraints.maxWidth.toFloat() / bitmap.width, constraints.maxHeight.toFloat() / bitmap.height)
        val area = Size(bitmap.width * scale, bitmap.height * scale)
        val size = with(LocalDensity.current) { Modifier.size(area.width.toDp(), area.height.toDp()) }
        val current by rememberUpdatedState(crop)
        val change by rememberUpdatedState(onCrop)
        Image(bitmap.asImageBitmap(), str(R.string.photo_of_code), size, contentScale = ContentScale.FillBounds)
        Canvas(
            size.pointerInput(area) {
                val reach = 32.dp.toPx()
                val minimum = 24.dp.toPx()
                var grab = Grab.NONE
                detectDragGestures(onDragStart = { grab = Grab.at(it, current.scaled(area), reach) }) { event, drag ->
                    event.consume()
                    change(grab.apply(current, drag.x / area.width, drag.y / area.height, minimum / area.width, minimum / area.height))
                }
            },
        ) {
            val r = crop.scaled(area)
            val shade = Color.Black.copy(alpha = 0.55f)
            drawRect(shade, Offset.Zero, Size(area.width, r.top))
            drawRect(shade, Offset(0f, r.bottom), Size(area.width, area.height - r.bottom))
            drawRect(shade, Offset(0f, r.top), Size(r.left, r.height))
            drawRect(shade, Offset(r.right, r.top), Size(area.width - r.right, r.height))
            drawRect(Color.White, r.topLeft, r.size, style = Stroke(2.dp.toPx()))
            for (corner in listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight)) {
                drawCircle(Color(0xFF0B5D4B), 9.dp.toPx(), corner)
                drawCircle(Color.White, 9.dp.toPx(), corner, style = Stroke(2.dp.toPx()))
            }
        }
    }
}

private fun Rect.scaled(size: Size) = Rect(left * size.width, top * size.height, right * size.width, bottom * size.height)

/** Which sides of the frame a drag moves. */
internal data class Grab(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    fun apply(r: Rect, dx: Float, dy: Float, minWidth: Float, minHeight: Float): Rect {
        if (left && right && top && bottom) { // move the whole frame
            val x = dx.coerceIn(-r.left, 1 - r.right)
            val y = dy.coerceIn(-r.top, 1 - r.bottom)
            return r.translate(x, y)
        }
        // On pictures smaller than the minimum there is nothing to resize.
        val w = minWidth.coerceAtMost(r.width)
        val h = minHeight.coerceAtMost(r.height)
        return Rect(
            if (left) (r.left + dx).coerceIn(0f, r.right - w) else r.left,
            if (top) (r.top + dy).coerceIn(0f, r.bottom - h) else r.top,
            if (right) (r.right + dx).coerceIn(r.left + w, 1f) else r.right,
            if (bottom) (r.bottom + dy).coerceIn(r.top + h, 1f) else r.bottom,
        )
    }

    companion object {
        val NONE = Grab(left = false, top = false, right = false, bottom = false)

        fun at(p: Offset, r: Rect, reach: Float): Grab {
            fun near(a: Float, b: Float) = kotlin.math.abs(a - b) <= reach
            val inX = p.x in r.left - reach..r.right + reach
            val inY = p.y in r.top - reach..r.bottom + reach
            // On a narrow frame both sides are in reach; take the closer one.
            val left = inY && near(p.x, r.left) && p.x - r.left <= r.right - p.x
            val right = inY && !left && near(p.x, r.right)
            val top = inX && near(p.y, r.top) && p.y - r.top <= r.bottom - p.y
            val bottom = inX && !top && near(p.y, r.bottom)
            return if (!left && !right && !top && !bottom && r.contains(p)) Grab(true, true, true, true) else Grab(left, top, right, bottom)
        }
    }
}
