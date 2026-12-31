package app.voucherie.ui

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.voucherie.MainViewModel
import app.voucherie.Pictures
import app.voucherie.R
import app.voucherie.Screen
import app.voucherie.core.Amounts
import app.voucherie.core.AppState
import app.voucherie.core.CodeFormat
import app.voucherie.core.CodeMatrix
import app.voucherie.core.Codes
import app.voucherie.core.Coupon
import java.math.BigDecimal

/** The ways a coupon's code can be shown. */
private class CodeViews(val matrix: CodeMatrix?, val format: CodeFormat?, val image: Bitmap?)

@Composable
private fun rememberCodeViews(model: MainViewModel, coupon: Coupon): CodeViews {
    val format = CodeFormat.of(coupon.data.codeFormat)
    val matrix = remember(coupon.data.code, format) { format?.let { Codes.draw(coupon.data.code, it) } }
    var image by remember(coupon.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(coupon.id, coupon.data.imageId) { image = model.repository.image(coupon.id)?.let(Pictures::decode) }
    return CodeViews(matrix, format, image)
}

@Composable
fun DetailScreen(model: MainViewModel, state: AppState, coupon: Coupon) {
    val data = coupon.data
    val views = rememberCodeViews(model, coupon)
    val context = LocalContext.current
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val group = state.groupName(coupon.vaultId)

    Page(
        title = data.title, onBack = model::back,
        actions = {
            IconButton({ dialog = "share" }) { Icon(Icons.Outlined.Group, str(R.string.share_with_group)) }
            IconButton({ model.edit(coupon) }) { Icon(Icons.Outlined.Edit, str(R.string.edit)) }
            IconButton({ dialog = "delete" }) { Icon(Icons.Outlined.Delete, str(R.string.delete)) }
        },
    ) {
        if (coupon.needsReview) {
            Hint(str(R.string.needs_review)) { TextButton({ model.markReviewed(coupon) }) { Text(str(R.string.ok)) } }
        }
        coupon.amountText()?.let { Text(it, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
        data.expiryDate?.let { ExpiryText(it) }
        if (data.description.isNotEmpty()) SelectionContainer { Text(data.description, style = MaterialTheme.typography.bodyLarge) }

        if (views.matrix != null || views.image != null) {
            Surface(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(role = Role.Button) { model.open(Screen.Code(coupon.id)) },
                color = Color.White, shape = MaterialTheme.shapes.large,
            ) {
                Box(Modifier.padding(16.dp).heightIn(max = 260.dp), contentAlignment = Alignment.Center) {
                    CodeView(views, showImage = views.matrix == null, scale = 0.7f)
                }
            }
            Button({ model.open(Screen.Code(coupon.id)) }, Modifier.fillMaxWidth()) { Text(str(R.string.show_at_checkout)) }
        }
        if (data.code.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectionContainer(Modifier.weight(1f)) { Text(data.code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleLarge) }
                IconButton({ copySecret(context, data.code); model.message(R.string.copied) }) { Icon(Icons.Outlined.ContentCopy, str(R.string.copy)) }
            }
        }
        data.document?.let { DocumentCard(it.name, it.size, onClick = { model.open(Screen.Document(coupon.id)) }) }
        if (data.folder.isNotEmpty()) Fact(Icons.Outlined.Folder, data.folder)
        if (group != null) Fact(Icons.Outlined.Group, str(R.string.shared_in, group)) else Fact(Icons.Outlined.Lock, str(R.string.only_me))
        if (group != null && coupon.updatedBy != null) {
            Text(str(R.string.changed_by, coupon.updatedBy!!), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (data.amountValue != null && !data.isPercentage) FilledTonalButton({ dialog = "redeem" }, Modifier.fillMaxWidth()) { Text(str(R.string.redeem_part)) }
        OutlinedButton({ dialog = "delete" }, Modifier.fillMaxWidth()) { Text(str(R.string.redeemed_delete)) }
    }

    when (dialog) {
        "delete" -> ConfirmDialog(
            str(R.string.delete_title, data.title), str(if (group != null) R.string.delete_text_group else R.string.delete_text),
            str(R.string.delete), { dialog = null }, dangerous = true,
        ) { model.delete(coupon) }
        "redeem" -> RedeemDialog(coupon, { dialog = null }) { rest ->
            model.setAmount(coupon, rest.toPlainString())
            if (rest.signum() == 0) dialog = "delete"
        }
        "share" -> ShareDialog(state, coupon.vaultId, { dialog = null }, { model.open(Screen.Groups) }) { model.move(coupon, it) }
    }
}

@Composable
private fun Fact(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text)
    }
}

/** Asks for the amount used and works out what is left. */
@Composable
private fun RedeemDialog(coupon: Coupon, onDismiss: () -> Unit, onRedeem: (rest: BigDecimal) -> Unit) {
    val before = coupon.data.amountValue ?: return
    fun rest(text: String) = Amounts.parse(text)?.let { before - it }?.takeIf { it.signum() >= 0 && it < before }
    TextDialog(
        str(R.string.redeem_part), str(R.string.amount_used), str(R.string.save), onDismiss, numeric = true, valid = { rest(it) != null },
        supporting = { text ->
            val rest = rest(text)
            Text(
                when {
                    rest != null -> str(R.string.amount_left, Amounts.format(rest, coupon.data.currency))
                    else -> str(R.string.amount_available, Amounts.format(before, coupon.data.currency))
                },
            )
        },
    ) { text -> rest(text)?.let(onRedeem) }
}

@Composable
private fun ShareDialog(state: AppState, current: String, onDismiss: () -> Unit, onManage: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.share_with_group)) },
        text = {
            Column {
                if (state.groups.isEmpty()) Text(str(R.string.no_groups_yet))
                for ((id, name) in listOf(state.privateVaultId to str(R.string.only_me)) + state.groups.map { it.id to it.name }) {
                    Row(
                        Modifier.fillMaxWidth().selectable(id == current, role = Role.RadioButton) { onDismiss(); if (id != current) onSelect(id) }.padding(vertical = 10.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        RadioButton(id == current, null)
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
        dismissButton = { TextButton({ onDismiss(); onManage() }) { Text(str(R.string.manage_groups)) } },
    )
}

@Composable
private fun CodeView(views: CodeViews, showImage: Boolean, scale: Float, modifier: Modifier = Modifier) {
    if (!showImage && views.matrix != null && views.format != null) {
        CodeImage(views.matrix, views.format, modifier.fillMaxWidth(scale))
    } else if (views.image != null) {
        Image(views.image.asImageBitmap(), str(R.string.photo_of_code), modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
    }
}

/** What the cashier scans: white, full brightness, screen stays on, size adjustable. */
@Composable
fun CodeScreen(model: MainViewModel, coupon: Coupon) {
    val views = rememberCodeViews(model, coupon)
    var showImage by rememberSaveable { mutableStateOf(false) }
    var size by remember { mutableFloatStateOf(model.settings.codeSize) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val image = showImage || views.matrix == null
    // A photo may be enlarged beyond the screen, a drawn code would only become unreadable.
    val range = if (image) 0.3f..3f else 0.3f..1f
    FullBrightness()
    StatusBarIcons(dark = true)

    Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::back) { Icon(Icons.Default.Close, str(R.string.back), tint = Color.Black) }
            Text(coupon.data.title, Modifier.weight(1f), Color.Black, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            coupon.amountText()?.let { Text(it, color = Color.Black, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
        }
        if (views.matrix != null && views.image != null) {
            SingleChoiceSegmentedButtonRow(Modifier.padding(top = 8.dp)) {
                for ((index, label) in listOf(R.string.drawn_code, R.string.photo).withIndex()) {
                    SegmentedButton(showImage == (index == 1), { showImage = index == 1; pan = Offset.Zero }, SegmentedButtonDefaults.itemShape(index, 2)) { Text(str(label)) }
                }
            }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(image) {
                detectTransformGestures { _, drag, zoom, _ ->
                    size = (size * zoom).coerceIn(range)
                    pan = if (image && size > 1f) pan + drag else Offset.Zero
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            if (image) {
                val shown = size.coerceIn(range)
                CodeView(views, true, 1f, Modifier.graphicsLayer(scaleX = shown, scaleY = shown, translationX = pan.x, translationY = pan.y))
            } else {
                CodeView(views, false, size.coerceIn(range))
            }
        }
        if (coupon.data.code.isNotEmpty()) {
            Text(coupon.data.code, Modifier.padding(8.dp), Color.Black, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 3)
        }
        val sizeLabel = str(R.string.size)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(sizeLabel, color = Color.Black)
            Slider(
                size.coerceIn(range), { size = it; if (it <= 1f) pan = Offset.Zero }, Modifier.weight(1f).semantics { contentDescription = sizeLabel }, valueRange = range,
                onValueChangeFinished = { model.settings.codeSize = size },
                colors = SliderDefaults.colors(thumbColor = Color(0xFF0B5D4B), activeTrackColor = Color(0xFF0B5D4B), inactiveTrackColor = Color(0xFFDCE8E1)),
            )
        }
    }
}

@Composable
internal fun FullBrightness() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        fun setBrightness(value: Float) { window.attributes = window.attributes.apply { screenBrightness = value } }
        setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
