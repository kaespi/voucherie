package app.voucherie.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.voucherie.MainViewModel
import app.voucherie.R
import app.voucherie.core.CodeFormat
import app.voucherie.core.CodeMatrix
import kotlin.math.floor

private val Light = lightColorScheme(
    primary = Color(0xFF0B5D4B), onPrimary = Color.White, primaryContainer = Color(0xFFBFE9DA), onPrimaryContainer = Color(0xFF00201A),
    secondary = Color(0xFF4C635B), secondaryContainer = Color(0xFFDCE8E1), onSecondaryContainer = Color(0xFF0A1F19),
    tertiary = Color(0xFF8A5100), tertiaryContainer = Color(0xFFFFDDB8), onTertiaryContainer = Color(0xFF2C1600),
    background = Color(0xFFF6F7F4), onBackground = Color(0xFF181C1A), surface = Color(0xFFF6F7F4), onSurface = Color(0xFF181C1A),
    surfaceVariant = Color(0xFFDFE5E0), onSurfaceVariant = Color(0xFF424945),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFFFF), surfaceContainer = Color(0xFFEDF0EC),
    surfaceContainerHigh = Color(0xFFE7EBE6), surfaceContainerHighest = Color(0xFFE1E5E0), outline = Color(0xFF727974), outlineVariant = Color(0xFFC2C9C3),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FD5C0), onPrimary = Color(0xFF00382C), primaryContainer = Color(0xFF005141), onPrimaryContainer = Color(0xFFABF2DB),
    secondary = Color(0xFFB3CCC2), secondaryContainer = Color(0xFF2F413A), onSecondaryContainer = Color(0xFFCFE8DD),
    tertiary = Color(0xFFFFB960), tertiaryContainer = Color(0xFF693C00), onTertiaryContainer = Color(0xFFFFDDB8),
    background = Color(0xFF101412), onBackground = Color(0xFFE0E4E0), surface = Color(0xFF101412), onSurface = Color(0xFFE0E4E0),
    surfaceVariant = Color(0xFF424945), onSurfaceVariant = Color(0xFFC2C9C3),
    surfaceContainerLowest = Color(0xFF0B0F0D), surfaceContainerLow = Color(0xFF1B201D), surfaceContainer = Color(0xFF1D2220),
    surfaceContainerHigh = Color(0xFF272C2A), surfaceContainerHighest = Color(0xFF323734), outline = Color(0xFF8C938E), outlineVariant = Color(0xFF424945),
)

@Composable
fun VoucherieTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
    }
}

@Composable
internal fun str(id: Int, vararg args: Any) = stringResource(id, *args)

/** Standard screen with title, back button and scrolling content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: () -> Unit,
    busy: Boolean = false,
    actions: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back)) } },
                actions = { actions() },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            bottomBar()
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, dangerous: Boolean = false, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            Button(
                onClick = { onDismiss(); onConfirm() },
                colors = if (dangerous) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
    )
}

/** Fixed, so that dialogs do not change their width while something is typed. */
val INPUT_DIALOG_WIDTH = 320.dp

/** Asks for one line of text. */
@Composable
fun TextDialog(
    title: String,
    label: String,
    confirm: String,
    onDismiss: () -> Unit,
    initial: String = "",
    text: String? = null,
    password: Boolean = false,
    numeric: Boolean = false,
    valid: (String) -> Boolean = String::isNotBlank,
    supporting: @Composable (String) -> Unit = {},
    onConfirm: (String) -> Unit,
) {
    // A password must not end up in the saved state of the activity.
    var value by if (password) remember { mutableStateOf(initial) } else rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(INPUT_DIALOG_WIDTH),
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                text?.let { Text(it) }
                if (password) {
                    PasswordField(value, { value = it }, label)
                } else {
                    OutlinedTextField(
                        value, { value = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
                        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
                    )
                }
                supporting(value)
            }
        },
        confirmButton = { Button({ onDismiss(); onConfirm(value) }, enabled = valid(value)) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
    )
}

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, label: String, supporting: String? = null, isError: Boolean = false) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = isError,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        supportingText = supporting?.let { { Text(it) } },
        trailingIcon = {
            IconButton({ visible = !visible }) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, str(if (visible) R.string.hide_password else R.string.show_password))
            }
        },
    )
}

/** Draws a code with modules of whole pixels, black on white with the margin scanners need. */
@Composable
fun CodeImage(matrix: CodeMatrix, format: CodeFormat, modifier: Modifier = Modifier) {
    val linear = matrix.height == 1
    val margin = if (linear) 10 else if (format == CodeFormat.PDF_417) 2 else 4
    val columns = matrix.width + 2 * margin
    val description = format.label
    // PDF417 rows already have the right height; bar codes get a comfortable one.
    val ratio = if (linear) 2.2f else columns.toFloat() / (matrix.height + 2 * margin)
    Canvas(modifier.fillMaxWidth().aspectRatio(ratio).semantics { contentDescription = description }) {
        drawRect(Color.White)
        val cell = floor(size.width / columns).coerceAtLeast(1f)
        val left = floor((size.width - cell * matrix.width) / 2)
        val top = if (linear) floor(size.height * 0.08f) else floor((size.height - cell * matrix.height) / 2)
        val rowHeight = if (linear) size.height - 2 * top else cell
        for (y in 0 until matrix.height) {
            var x = 0
            while (x < matrix.width) {
                if (!matrix[x, y]) { x++; continue }
                val start = x
                while (x < matrix.width && matrix[x, y]) x++ // merge neighbours, so that no hairlines appear between them
                drawRect(Color.Black, Offset(left + start * cell, top + y * rowHeight), Size((x - start) * cell, rowHeight))
            }
        }
    }
}

/** A ticket with two round notches, [stub] from the right edge. */
class TicketShape(private val stub: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        with(density) {
            val corner = CornerRadius(14.dp.toPx())
            val notch = 7.dp.toPx()
            val x = if (layoutDirection == LayoutDirection.Ltr) size.width - stub.toPx() else stub.toPx()
            val body = Path().apply {
                addRoundRect(RoundRect(Rect(Offset.Zero, size), corner))
            }
            val holes = Path().apply {
                addOval(Rect(Offset(x, 0f), notch))
                addOval(Rect(Offset(x, size.height), notch))
            }
            Outline.Generic(
                Path.combine(PathOperation.Difference, body, holes),
            )
        }
}

@Composable
fun LockScreen(onUnlock: () -> Unit) {
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary)
        Text(str(R.string.locked), style = MaterialTheme.typography.titleMedium)
        Button(onUnlock) { Text(str(R.string.unlock)) }
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, icon: @Composable (() -> Unit)? = null, action: @Composable (() -> Unit)? = null) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
        Row(
            Modifier.padding(PaddingValues(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            icon?.invoke()
            Box(Modifier.weight(1f).padding(vertical = 4.dp)) { Text(text, style = MaterialTheme.typography.bodyMedium) }
            action?.invoke()
        }
    }
}

@Composable
fun UpdateHint(model: MainViewModel, version: String) = Hint(str(R.string.update_available, version) + " " + str(R.string.update_text), icon = { Icon(Icons.Outlined.SystemUpdate, null) }) {
    TextButton({ model.installUpdate() }, enabled = !model.busy) { Text(str(R.string.install)) }
}

/** For screens that are always white or always black, whatever the theme. */
@Composable
fun StatusBarIcons(dark: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, dark) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val before = bars.isAppearanceLightStatusBars
        bars.isAppearanceLightStatusBars = dark
        onDispose { bars.isAppearanceLightStatusBars = before }
    }
}

/** Copies a code and tells Android not to show it in the clipboard preview. */
fun copySecret(context: Context, text: String) {
    val clip = ClipData.newPlainText("", text)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(if (android.os.Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
