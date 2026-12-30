package app.voucherie.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.voucherie.EditForm
import app.voucherie.MainViewModel
import app.voucherie.Pictures
import app.voucherie.R
import app.voucherie.core.Amounts
import app.voucherie.core.AppState
import app.voucherie.core.CodeFormat
import app.voucherie.core.Codes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Currency

/** Entering or changing a coupon, including taking and cleaning up the picture. */
@Composable
fun EditScreen(model: MainViewModel, state: AppState, form: EditForm) {
    val picture = form.rawPicture
    when {
        picture != null -> CropScreen(picture, onBack = model::back) { result ->
            form.newImage = result.image
            form.keepImage = false
            result.code?.let {
                form.code = it.text
                form.codeFormat = it.format
            }
            model.message(if (result.code != null) R.string.code_found else R.string.code_not_found)
            form.rawPicture = null
            form.takingPhoto = false
        }
        form.takingPhoto -> PhotoScreen(str(R.string.photo_hint), onBack = model::back) { form.rawPicture = it }
        form.scanning -> PhotoScreen(str(R.string.scan_hint), onBack = model::back, onPhoto = model::scanCoupon)
        else -> Form(model, state, form)
    }
}

@Composable
private fun Form(model: MainViewModel, state: AppState, form: EditForm) {
    var confirmDiscard by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.loadPicture(uri)
    }
    val changed = form.changed
    val back = { if (changed) confirmDiscard = true else model.back() }
    BackHandler { back() }

    Page(
        str(if (form.id == null) R.string.add_coupon else R.string.edit_coupon), back, busy = model.busy,
        bottomBar = {
            Button(model::saveForm, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), enabled = form.valid && !model.busy) { Text(str(R.string.save)) }
        },
    ) {
        if (form.id == null) ScanCard(model, form)
        val sentences = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
        OutlinedTextField(form.title, { form.title = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.field_title)) }, singleLine = true, keyboardOptions = sentences)
        OutlinedTextField(form.description, { form.description = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.field_description)) }, minLines = 2, keyboardOptions = sentences)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                form.amount, { form.amount = it }, Modifier.weight(1f), label = { Text(str(R.string.field_amount)) }, singleLine = true, isError = !form.amountValid,
                supportingText = if (form.amountValid) null else ({ Text(str(if (form.percentage) R.string.percentage_invalid else R.string.amount_invalid)) }),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            CurrencyField(form, Modifier.weight(0.7f))
        }
        DateField(form)

        Text(str(R.string.section_code), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        PicturePreview(model, form)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton({ form.takingPhoto = true }, Modifier.weight(1f)) {
                Icon(Icons.Outlined.PhotoCamera, null)
                Text(str(R.string.take_photo), Modifier.padding(start = 8.dp))
            }
            FilledTonalButton({
                try {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) {
                    model.message(R.string.error_no_gallery)
                }
            }, Modifier.weight(1f)) {
                Icon(Icons.Outlined.Image, null)
                Text(str(R.string.choose_picture), Modifier.padding(start = 8.dp))
            }
        }
        OutlinedTextField(
            form.code, { form.code = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.field_code)) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace), isError = !form.codeValid,
            supportingText = { Text(str(if (!form.codeValid) R.string.code_invalid else if (form.codeUncertain) R.string.code_compare else R.string.code_hint)) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
        if (form.code.isNotBlank()) {
            Choice(
                str(R.string.show_code_as), form.codeFormat?.label ?: str(R.string.plain_text),
                listOf<Pair<CodeFormat?, String>>(null to str(R.string.plain_text)) + CodeFormat.entries.map { it to it.label },
            ) { form.codeFormat = it }
            form.codeFormat?.let { format ->
                val matrix = remember(form.code, format) { Codes.draw(form.code.trim(), format) }
                if (matrix != null) Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Color.White).padding(12.dp), Alignment.Center) {
                    CodeImage(matrix, format, Modifier.fillMaxWidth(if (format.square) 0.45f else 0.8f))
                }
            }
        }

        Text(str(R.string.section_document), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        DocumentField(model, form)

        Text(str(R.string.section_place), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        FolderField(form, state.folders)
        if (state.groups.isNotEmpty()) {
            Choice(
                str(R.string.shared_with), state.groupName(form.vaultId) ?: str(R.string.only_me),
                listOf(form.privateVaultId to str(R.string.only_me)) + state.groups.map { it.id to it.name },
            ) { form.vaultId = it }
        }
    }
    if (confirmDiscard) {
        ConfirmDialog(str(R.string.discard_title), str(R.string.discard_text), str(R.string.discard), { confirmDiscard = false }, dangerous = true) { model.back() }
    }
}

/** Offers to fill in the form from a picture of the coupon. */
@Composable
private fun ScanCard(model: MainViewModel, form: EditForm) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) model.scanCoupon(uri) }
    val scanned = form.scanned
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.AutoAwesome, null)
                Text(
                    str(
                        when {
                            form.reading -> R.string.scan_running
                            scanned == null -> R.string.scan_offer
                            scanned.draft.isEmpty -> R.string.scan_nothing
                            else -> R.string.scan_check
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ form.scanning = true }, Modifier.weight(1f), enabled = !model.busy) { Text(str(if (scanned == null) R.string.scan else R.string.scan_again)) }
                OutlinedButton({
                    try {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        model.message(R.string.error_no_gallery)
                    }
                }, Modifier.weight(1f), enabled = !model.busy) { Text(str(R.string.scan_choose)) }
            }
        }
    }
}

@Composable
private fun PicturePreview(model: MainViewModel, form: EditForm) {
    val bytes by produceState(form.newImage, form.newImage, form.keepImage) {
        value = form.newImage ?: form.id?.takeIf { form.keepImage }?.let { model.repository.image(it) }
    }
    val bitmap = remember(bytes) { bytes?.let(Pictures::decode) } ?: return
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Color.White)) {
        Image(bitmap.asImageBitmap(), str(R.string.photo_of_code), Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(8.dp))
        IconButton({ form.newImage = null; form.keepImage = false }, Modifier.align(Alignment.TopEnd)) {
            Icon(Icons.Default.Close, str(R.string.remove_picture), tint = Color.Black)
        }
    }
}

@Composable
private fun DocumentField(model: MainViewModel, form: EditForm) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.loadDocument(uri) }
    val new = form.newDocument
    val old = form.document
    if (new != null || old != null) {
        DocumentCard(new?.name ?: old!!.name, new?.bytes?.size ?: old!!.size) {
            IconButton({ form.newDocument = null; form.document = null }) { Icon(Icons.Default.Close, str(R.string.remove_document)) }
        }
    }
    FilledTonalButton({
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            model.message(R.string.error_no_files)
        }
    }, Modifier.fillMaxWidth(), enabled = !model.busy) {
        Icon(Icons.Outlined.AttachFile, null)
        Text(str(if (new == null && old == null) R.string.add_document else R.string.replace_document), Modifier.padding(start = 8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateField(form: EditForm) {
    var open by rememberSaveable { mutableStateOf(false) }
    val text = form.expires?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)).orEmpty()
    OutlinedTextField(
        text, {}, Modifier.fillMaxWidth(), readOnly = true, singleLine = true,
        label = { Text(str(R.string.field_expires)) }, placeholder = { Text(str(R.string.no_expiry)) },
        trailingIcon = {
            Row {
                if (form.expires != null) IconButton({ form.expires = null }) { Icon(Icons.Default.Close, str(R.string.no_expiry)) }
                IconButton({ open = true }) { Icon(Icons.Outlined.Event, str(R.string.choose_date)) }
            }
        },
        interactionSource = remember { MutableInteractionSource() }.also { source ->
            LaunchedEffect(source) { source.interactions.collect { if (it is PressInteraction.Release) open = true } }
        },
    )
    if (open) {
        // The date picker works in UTC, whatever the time zone of the phone.
        val picker = rememberDatePickerState((form.expires ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            { open = false },
            confirmButton = {
                TextButton({
                    form.expires = picker.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    open = false
                }) { Text(str(R.string.ok)) }
            },
            dismissButton = { TextButton({ open = false }) { Text(str(R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}

/** Free text with the existing folders as suggestions, so a new folder needs no extra step. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderField(form: EditForm, folders: List<String>) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(
            form.folder, { form.folder = it; open = true }, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            label = { Text(str(R.string.field_folder)) }, singleLine = true, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        val exact = folders.any { it.equals(form.folder, ignoreCase = true) }
        val matching = if (exact) folders else folders.filter { it.contains(form.folder.trim(), ignoreCase = true) }
        if (matching.isNotEmpty()) ExposedDropdownMenu(open, { open = false }) {
            matching.forEach { DropdownMenuItem({ Text(it) }, { form.folder = it; open = false }) }
        }
    }
}

/** Offers the most common currencies and %; anything else can be typed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CurrencyField(form: EditForm, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }, modifier) {
        OutlinedTextField(
            form.currency, { form.currency = it.take(5); open = false }, Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            label = { Text(str(R.string.field_currency), maxLines = 1) }, singleLine = true, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        )
        ExposedDropdownMenu(open, { open = false }, matchAnchorWidth = false) {
            val percent = str(R.string.percent)
            for (code in listOf(Amounts.PERCENT) + Amounts.CURRENCIES) {
                val name = if (code == Amounts.PERCENT) percent else Currency.getInstance(code).displayName
                DropdownMenuItem(
                    { Text(name) }, { form.currency = code; open = false },
                    leadingIcon = { Text(code, Modifier.width(40.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Choice(label: String, current: String, options: List<Pair<T, String>>, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(
            current, {}, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable), readOnly = true, singleLine = true,
            label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { (value, name) -> DropdownMenuItem({ Text(name) }, { onSelect(value); open = false }) }
        }
    }
}
