package app.voucherie.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.voucherie.AccountMode
import app.voucherie.MainViewModel
import app.voucherie.R
import app.voucherie.Screen
import app.voucherie.core.AppState
import app.voucherie.core.Coupon
import app.voucherie.core.SearchScope
import app.voucherie.core.SortBy
import app.voucherie.core.query
import app.voucherie.daysUntil
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen(model: MainViewModel, state: AppState) {
    val query = model.query
    // A folder disappears when its last coupon does; do not keep filtering by it.
    LaunchedEffect(state.folders) {
        if (query.folder != null && state.folders.none { it.equals(query.folder, ignoreCase = true) }) model.query = query.copy(folder = null)
    }
    val coupons = remember(state.coupons, state.groups, query) { state.coupons.query(query, state::groupName) }
    AskForNotifications(model, state)

    Scaffold(
        topBar = { TopBar(model, state) },
        floatingActionButton = {
            ExtendedFloatingActionButton({ Text(str(R.string.add_coupon)) }, { Icon(Icons.Default.Add, str(R.string.add_coupon)) }, { model.edit(null) })
        },
    ) { padding ->
        val update = model.updates.available.collectAsState().value
        val list: @Composable () -> Unit = {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(if (model.compact) 3.dp else 10.dp),
            ) {
                if (update != null) item { UpdateHint(model, update.version) }
                if (state.invites.isNotEmpty()) item {
                    Hint(str(R.string.invited_banner, state.invites.first().fromUsername, state.invites.first().groupName), icon = { Icon(Icons.Outlined.Group, null) }) {
                        TextButton({ model.open(Screen.Groups) }) { Text(str(R.string.view)) }
                    }
                }
                if (state.account?.signedOut == true) item {
                    Hint(str(R.string.signed_out_banner), icon = { Icon(Icons.Outlined.CloudOff, null) }) {
                        TextButton({ model.open(Screen.Account(AccountMode.SIGN_IN)) }) { Text(str(R.string.sign_in)) }
                    }
                } else if (state.syncError != null) item {
                    val waiting = state.unsent
                    Hint(
                        str(MainViewModel.errorText(state.syncError!!)) + if (waiting > 0) " " + str(R.string.waiting_upload, waiting) else "",
                        icon = { Icon(Icons.Outlined.CloudOff, null) },
                    )
                }
                if (state.account?.signedOut == false && state.account?.email?.let { it.confirmed == null } == true) item {
                    Hint(str(if (state.account?.email?.pending != null) R.string.confirm_email_banner else R.string.add_email_banner), icon = { Icon(Icons.Outlined.MailOutline, null) }) {
                        TextButton({ model.open(Screen.Settings) }) { Text(str(R.string.view)) }
                    }
                }
                if (state.unreadable > 0) item { Hint(str(R.string.unreadable_banner, state.unreadable)) }
                items(coupons, key = { it.id }) {
                    val open = { model.open(Screen.Detail(it.id)) }
                    if (model.compact) CouponRow(it, open) else CouponCard(it, state.groupName(it.vaultId), open)
                }
                if (coupons.isEmpty()) item { EmptyList(filtered = state.coupons.isNotEmpty()) }
            }
        }
        Box(Modifier.padding(padding)) {
            if (state.account?.signedOut == false) PullToRefreshBox(state.syncing, { model.refresh() }) { list() } else list()
        }
    }
}

@Composable
private fun EmptyList(filtered: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 96.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.QrCode2, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
        Text(str(if (filtered) R.string.nothing_found else R.string.empty_title), style = MaterialTheme.typography.titleMedium)
        if (!filtered) Text(str(R.string.empty_text), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TopBar(model: MainViewModel, state: AppState) {
    val query = model.query
    var dialog by remember { mutableStateOf<String?>(null) }
    Column(Modifier.statusBarsPadding().padding(top = 8.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                query.text, { model.query = query.copy(text = it) }, Modifier.weight(1f),
                placeholder = { Text(str(R.string.search)) }, singleLine = true, shape = CircleShape,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.text.isNotEmpty()) IconButton({ model.query = query.copy(text = "") }) { Icon(Icons.Default.Close, str(R.string.clear)) }
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            SortMenu(model)
            MainMenu(model, query.folder) { dialog = it }
        }
        if (query.text.isNotEmpty()) {
            ChipRow {
                for ((scope, label) in listOf(SearchScope.ALL to R.string.scope_all, SearchScope.TITLE to R.string.scope_title, SearchScope.DESCRIPTION to R.string.scope_description)) {
                    FilterChip(query.scope == scope, { model.query = query.copy(scope = scope) }, { Text(str(label)) })
                }
            }
        }
        ChipRow {
            FilterChip(query.folder == null, { model.query = query.copy(folder = null) }, { Text(str(R.string.all_folders)) })
            for (folder in state.folders) {
                val selected = folder.equals(query.folder, ignoreCase = true)
                FilterChip(selected, { model.query = query.copy(folder = if (selected) null else folder) }, { Text(folder) })
            }
            IconButton({ dialog = "new" }) { Icon(Icons.Outlined.CreateNewFolder, str(R.string.new_folder)) }
        }
    }
    val folder = query.folder.orEmpty()
    when (dialog) {
        "new" -> TextDialog(str(R.string.new_folder), str(R.string.name), str(R.string.create), { dialog = null }) { model.createFolder(it) }
        "rename" -> TextDialog(str(R.string.rename_folder), str(R.string.name), str(R.string.rename), { dialog = null }, initial = folder) { model.renameFolder(folder, it) }
        "delete" -> ConfirmDialog(str(R.string.delete_folder), str(R.string.delete_folder_text, folder), str(R.string.delete), { dialog = null }) { model.renameFolder(folder, "") }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { content() }
}

@Composable
private fun SortMenu(model: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.AutoMirrored.Outlined.Sort, str(R.string.sort)) }
        DropdownMenu(open, { open = false }) {
            for ((by, label) in listOf(SortBy.EXPIRY to R.string.sort_expiry, SortBy.NAME to R.string.sort_name, SortBy.AMOUNT to R.string.sort_amount)) {
                DropdownMenuItem(
                    { Text(str(label)) }, { model.sort(by) },
                    trailingIcon = {
                        if (model.query.sortBy == by) {
                            if (model.query.descending) Icon(Icons.Default.ArrowDownward, str(R.string.descending)) else Icon(Icons.Default.ArrowUpward, str(R.string.ascending))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun MainMenu(model: MainViewModel, folder: String?, onFolderAction: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    @Composable
    fun entry(label: Int, action: () -> Unit) = DropdownMenuItem({ Text(str(label)) }, { open = false; action() })
    Box {
        IconButton({ open = true }) { Icon(Icons.Default.MoreVert, str(R.string.more)) }
        DropdownMenu(open, { open = false }) {
            if (folder != null) {
                entry(R.string.rename_folder) { onFolderAction("rename") }
                entry(R.string.delete_folder) { onFolderAction("delete") }
                HorizontalDivider()
            }
            DropdownMenuItem(
                { Text(str(R.string.compact_list)) }, { open = false; model.showCompact(!model.compact) },
                trailingIcon = { if (model.compact) Icon(Icons.Default.Check, str(R.string.switched_on)) },
            )
            entry(R.string.groups) { model.open(Screen.Groups) }
            entry(R.string.settings) { model.open(Screen.Settings) }
        }
    }
}

@Composable
private fun CouponCard(coupon: Coupon, groupName: String?, onClick: () -> Unit) {
    val stub = 104.dp
    val data = coupon.data
    val expired = data.expiryDate?.let { daysUntil(it) < 0 } == true
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(onClick, Modifier.fillMaxWidth(), shape = TicketShape(stub), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.heightIn(min = 88.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), Arrangement.spacedBy(3.dp)) {
                Text(
                    data.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (expired) muted else MaterialTheme.colorScheme.onSurface,
                )
                if (data.description.isNotEmpty()) Text(data.description, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                data.expiryDate?.let { ExpiryText(it) }
                if (groupName != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Outlined.Group, str(R.string.shared_with), Modifier.size(16.dp), tint = muted)
                        Text(groupName, style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(Modifier.width(stub).padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val amount = data.amountValue
                if (amount != null) {
                    Text(if (data.isPercentage) data.amountText!! else amount.toPlainString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = if (expired) muted else MaterialTheme.colorScheme.primary, maxLines = 1)
                    data.currency?.takeIf { !data.isPercentage }?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = muted) }
                } else if (data.code.isNotEmpty() || data.imageId != null) {
                    Icon(Icons.Outlined.QrCode2, null, tint = MaterialTheme.colorScheme.outlineVariant)
                } else if (data.document != null) {
                    Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

/** One line per coupon: name, validity and amount in columns. */
@Composable
private fun CouponRow(coupon: Coupon, onClick: () -> Unit) {
    val data = coupon.data
    val expired = data.expiryDate?.let { daysUntil(it) < 0 } == true
    // In sp, so that the columns grow with the size of the text that the user has chosen.
    val (dateWidth, amountWidth) = with(LocalDensity.current) { 74.sp.toDp() to 92.sp.toDp() }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Text(
            data.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (expired) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        Box(Modifier.width(dateWidth), Alignment.CenterEnd) { data.expiryDate?.let { ShortExpiryText(it) } }
        Text(
            data.amountText.orEmpty(), Modifier.width(amountWidth), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.End,
            maxLines = 1, color = if (expired) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun ShortExpiryText(date: LocalDate) {
    val days = daysUntil(date)
    val text = when {
        days < 0 -> str(R.string.short_expired)
        days == 0L -> str(R.string.short_today)
        days == 1L -> str(R.string.short_tomorrow)
        days <= 14 -> str(R.string.short_days, days)
        else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))
    }
    Text(text, color = expiryColor(days), style = MaterialTheme.typography.bodyMedium, fontWeight = if (days <= 14) FontWeight.Medium else null, maxLines = 1)
}

@Composable
private fun expiryColor(days: Long) = when {
    days <= 2 -> MaterialTheme.colorScheme.error
    days <= 14 -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
fun ExpiryText(date: LocalDate, modifier: Modifier = Modifier) {
    val days = daysUntil(date)
    val formatted = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    val text = when {
        days < 0 -> str(R.string.expired_on, formatted)
        days == 0L -> str(R.string.expires_today)
        days == 1L -> str(R.string.expires_tomorrow)
        days <= 14 -> str(R.string.expires_in, days, formatted)
        else -> str(R.string.valid_until, formatted)
    }
    Text(text, modifier, color = expiryColor(days), style = MaterialTheme.typography.bodyMedium, fontWeight = if (days <= 14) FontWeight.Medium else null)
}

fun Coupon.amountText(): String? = data.amountText

/** Asks for the notification permission once there is something to remind of, not at the first start. */
@Composable
private fun AskForNotifications(model: MainViewModel, state: AppState) {
    if (Build.VERSION.SDK_INT < 33) return
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) model.onForeground() }
    LaunchedEffect(state.coupons.any { it.data.expires != null }) {
        if (state.coupons.any { it.data.expires != null } && !model.settings.askedForNotifications && !model.reminders.canNotify()) {
            model.settings.askedForNotifications = true
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
