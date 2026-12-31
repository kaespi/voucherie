package app.voucherie.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.voucherie.AccountMode
import app.voucherie.Language
import app.voucherie.MainActivity
import app.voucherie.MainViewModel
import app.voucherie.R
import app.voucherie.Screen
import app.voucherie.core.AccountInfo
import app.voucherie.core.AppState
import app.voucherie.core.EmailStatus
import app.voucherie.core.ReminderSettings
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
fun SettingsScreen(model: MainViewModel, state: AppState) {
    Page(str(R.string.settings), model::back, busy = model.busy) {
        DisplaySection(model)
        HorizontalDivider()
        ReminderSection(model)
        HorizontalDivider()
        SecuritySection(model)
        HorizontalDivider()
        SectionTitle(str(R.string.section_account))
        val account = state.account
        if (account == null) {
            Text(str(R.string.no_account_text))
            AccountButtons(model)
        } else {
            AccountSection(model, account, unsent = state.unsent)
        }
        HorizontalDivider()
        AboutSection(model)
    }
}

@Composable
private fun DisplaySection(model: MainViewModel) {
    val activity = LocalActivity.current ?: return
    val chosen = remember { Language.chosen(activity) }
    fun name(language: String) = Locale(language).let { it.getDisplayLanguage(it) } // each in its own language
    SectionTitle(str(R.string.section_display))
    Choice(
        str(R.string.language), chosen?.let(::name) ?: str(R.string.language_of_phone),
        listOf<Pair<String?, String>>(null to str(R.string.language_of_phone)) + Language.AVAILABLE.map { it to name(it) },
    ) { if (it != chosen) Language.choose(activity, it) }
    SwitchRow(str(R.string.compact_list), model.compact, onChange = model::showCompact)
}

@Composable
private fun AboutSection(model: MainViewModel) {
    val context = LocalContext.current
    fun browse(page: String) = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, (WEBSITE + page).toUri()))
    } catch (_: ActivityNotFoundException) {
        model.message(R.string.error_no_browser)
    }
    val update by model.updates.available.collectAsState()
    var automatic by remember { mutableStateOf(model.settings.autoUpdate) }
    var allowed by remember { mutableStateOf(model.updates.canInstallSilently) }
    SectionTitle(str(R.string.section_about))
    Text(str(R.string.version, model.updates.installed))
    SwitchRow(str(R.string.auto_update), automatic) { automatic = it; model.setAutoUpdate(it) }
    Text(str(R.string.auto_update_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LifecycleResumeEffect(Unit) { // coming back from the phone's settings
        allowed = model.updates.canInstallSilently
        onPauseOrDispose {}
    }
    if (automatic && !allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Hint(str(R.string.allow_updates)) {
        TextButton({ context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())) }) { Text(str(R.string.allow)) }
    }
    update?.let { UpdateHint(model, it.version) }
        ?: OutlinedButton({ model.checkForUpdate() }, Modifier.fillMaxWidth(), enabled = !model.busy) { Text(str(R.string.check_update)) }
    OutlinedButton({ browse("blob/main/docs/privacy.md") }, Modifier.fillMaxWidth()) { Text(str(R.string.privacy_policy)) }
    OutlinedButton({ browse("blob/main/README.md#setting-up-the-server") }, Modifier.fillMaxWidth()) { Text(str(R.string.own_server)) }
}

@Composable
private fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ReminderSection(model: MainViewModel) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(model.settings.reminders) }
    var dialog by remember { mutableStateOf<String?>(null) }
    fun change(value: ReminderSettings) {
        settings = value
        model.settings.reminders = value
        model.reminders.scheduleNext()
    }

    SectionTitle(str(R.string.section_reminders))
    SwitchRow(str(R.string.reminders_enabled), settings.enabled) { change(settings.copy(enabled = it)) }
    if (!settings.enabled) return
    if (!model.reminders.canNotify()) {
        Hint(str(R.string.notifications_blocked)) {
            TextButton({ context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text(str(R.string.allow)) }
        }
    }
    Text(str(R.string.remind_me))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (days in settings.daysBefore.sortedDescending()) {
            InputChip(
                selected = true, onClick = { change(settings.copy(daysBefore = settings.daysBefore - days)) }, label = { Text(daysBefore(days)) },
                trailingIcon = { Icon(Icons.Default.Close, str(R.string.remove_reminder), Modifier.size(18.dp)) },
            )
        }
        AssistChip({ dialog = "days" }, { Text(str(R.string.add_reminder)) }, leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) })
    }
    OutlinedButton({ dialog = "time" }) { Text(str(R.string.reminder_time, settings.time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)))) }

    when (dialog) {
        "days" -> TextDialog(
            str(R.string.add_reminder), str(R.string.days_before_expiry), str(R.string.add), { dialog = null }, numeric = true,
            valid = { it.trim().toIntOrNull() in 0..365 },
        ) { change(settings.copy(daysBefore = settings.daysBefore + it.trim().toInt())) }
        "time" -> {
            val picker = rememberTimePickerState(settings.time.hour, settings.time.minute)
            AlertDialog(
                { dialog = null },
                text = { TimePicker(picker) },
                confirmButton = { Button({ change(settings.copy(time = LocalTime.of(picker.hour, picker.minute))); dialog = null }) { Text(str(R.string.ok)) } },
                dismissButton = { TextButton({ dialog = null }) { Text(str(R.string.cancel)) } },
            )
        }
    }
}

@Composable
private fun daysBefore(days: Int): String = when {
    days == 0 -> str(R.string.on_last_day)
    days == 1 -> str(R.string.one_day_before)
    days % 7 == 0 && days > 7 -> str(R.string.weeks_before, days / 7)
    else -> str(R.string.days_before, days)
}

@Composable
private fun SecuritySection(model: MainViewModel) {
    val possible = MainActivity.canLock(LocalContext.current)
    var enabled by remember { mutableStateOf(model.settings.appLock) }
    SectionTitle(str(R.string.section_security))
    SwitchRow(str(R.string.app_lock), enabled && possible, possible) {
        enabled = it
        model.settings.appLock = it
    }
    Text(str(if (possible) R.string.app_lock_text else R.string.app_lock_impossible), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch, onValueChange = onChange).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, null, enabled = enabled)
    }
}

@Composable
private fun AccountSection(model: MainViewModel, account: AccountInfo, unsent: Int) {
    var dialog by remember { mutableStateOf<String?>(null) }
    val repository = model.repository
    Text(str(R.string.signed_in_as, account.username))
    Text(account.serverUrl, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (account.signedOut) {
        Hint(str(R.string.signed_out_banner)) { TextButton({ model.open(Screen.Account(AccountMode.SIGN_IN)) }) { Text(str(R.string.sign_in)) } }
    } else {
        OutlinedButton({ dialog = "password" }, Modifier.fillMaxWidth()) { Text(str(R.string.change_password)) }
        account.email?.let { email ->
            email.confirmed?.let { Text(str(R.string.email_confirmed, it)) }
            email.pending?.let { Text(str(R.string.email_pending, it)) }
            if (email.pending != null) {
                OutlinedButton({
                    model.run(wait = true) {
                        repository.resendConfirmation()
                        model.message(R.string.confirmation_sent)
                    }
                }, Modifier.fillMaxWidth(), enabled = !model.busy) { Text(str(R.string.send_again)) }
            }
            OutlinedButton({ dialog = "email" }, Modifier.fillMaxWidth()) {
                Text(str(if (email == EmailStatus()) R.string.add_email else R.string.change_email))
            }
        }
    }
    OutlinedButton({ dialog = "signOut" }, Modifier.fillMaxWidth()) { Text(str(R.string.sign_out)) }
    if (!account.signedOut) TextButton({ dialog = "delete" }, Modifier.fillMaxWidth()) { Text(str(R.string.delete_account), color = MaterialTheme.colorScheme.error) }

    val close = { dialog = null }
    when (dialog) {
        "password" -> ChangePasswordDialog(close, { model.open(Screen.Account(AccountMode.FORGOT)) }) { old, new ->
            model.run(wait = true) {
                repository.changePassword(old, new)
                model.message(R.string.password_changed)
            }
        }
        "email" -> EmailDialog(close) { email, password ->
            model.run(wait = true) {
                repository.setEmail(email, password)
                model.message(R.string.confirmation_sent)
            }
        }
        "signOut" -> ConfirmDialog(
            str(R.string.sign_out), if (unsent > 0) str(R.string.sign_out_unsent, unsent) else str(R.string.sign_out_text), str(R.string.sign_out), close, dangerous = unsent > 0,
        ) { model.run(wait = true) { repository.signOut() } }
        "delete" -> TextDialog(str(R.string.delete_account), str(R.string.password), str(R.string.delete), close, text = str(R.string.delete_account_text), password = true) {
            model.run(wait = true) { repository.deleteAccount(it) }
        }
    }
}

private const val MIN_PASSWORD = 10
private const val WEBSITE = "https://github.com/kaespi/voucherie/"

@Composable
private fun ChangePasswordDialog(onDismiss: () -> Unit, onForgot: () -> Unit, onChange: (old: String, new: String) -> Unit) {
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(INPUT_DIALOG_WIDTH),
        title = { Text(str(R.string.change_password)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(str(R.string.change_password_text))
                PasswordField(old, { old = it }, str(R.string.current_password))
                TextButton({ onDismiss(); onForgot() }) { Text(str(R.string.forgot_password)) }
                PasswordField(new, { new = it }, str(R.string.new_password), str(R.string.password_rule, MIN_PASSWORD))
            }
        },
        confirmButton = { Button({ onDismiss(); onChange(old, new) }, enabled = old.isNotEmpty() && new.length >= MIN_PASSWORD) { Text(str(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
    )
}

@Composable
private fun EmailDialog(onDismiss: () -> Unit, onSet: (email: String, password: String) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(INPUT_DIALOG_WIDTH),
        title = { Text(str(R.string.email)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(str(R.string.email_text))
                EmailField(email, { email = it })
                PasswordField(password, { password = it }, str(R.string.password))
            }
        },
        confirmButton = { Button({ onDismiss(); onSet(email, password) }, enabled = email.isNotBlank() && password.isNotEmpty()) { Text(str(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
    )
}

@Composable
private fun EmailField(value: String, onChange: (String) -> Unit, label: String = str(R.string.email), enabled: Boolean = true) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, enabled = enabled,
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email),
)

@Composable
private fun ServerField(value: String, onChange: (String) -> Unit, enabled: Boolean) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(str(R.string.server)) }, placeholder = { Text("example.com/voucherie") }, singleLine = true,
    enabled = enabled, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
)

@Composable
fun AccountScreen(model: MainViewModel, mode: AccountMode, state: AppState) {
    val account = state.account // set when signing in again after the session ended
    var server by rememberSaveable { mutableStateOf(account?.serverUrl ?: state.resetRequest?.serverUrl.orEmpty()) }
    var login by rememberSaveable { mutableStateOf(account?.username ?: state.resetRequest?.email.orEmpty()) }
    var registrationCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val registering = mode == AccountMode.REGISTER
    val title = str(if (registering) R.string.create_account else R.string.sign_in)
    Page(title, model::back, busy = model.busy) {
        Text(str(if (registering) R.string.register_text else R.string.sign_in_text))
        ServerField(server, { server = it }, enabled = account == null)
        if (registering) OutlinedTextField(
            registrationCode, { registrationCode = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.registration_code)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), supportingText = { Text(str(R.string.registration_code_hint)) },
        )
        EmailField(login, { login = it }, str(if (registering) R.string.email else R.string.login), enabled = account == null)
        PasswordField(password, { password = it }, str(R.string.password), supporting = if (registering) str(R.string.password_rule, MIN_PASSWORD) else null)
        if (registering) Text(str(R.string.email_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val complete = server.isNotBlank() && login.isNotBlank() && password.length >= (if (registering) MIN_PASSWORD else 1) &&
            (!registering || registrationCode.isNotBlank())
        Button({
            if (registering) model.register(server, registrationCode, login, password) else model.signIn(server, login, password)
        }, Modifier.fillMaxWidth(), enabled = complete && !model.busy) { Text(title) }
        if (!registering) TextButton({ model.open(Screen.Account(AccountMode.FORGOT)) }) { Text(str(R.string.forgot_password)) }
    }
}

/** First has the link sent, and once it was opened, asks for the new password. */
@Composable
fun ForgotPasswordScreen(model: MainViewModel, state: AppState) {
    val account = state.account
    val request = state.resetRequest
    var server by rememberSaveable { mutableStateOf(account?.serverUrl ?: request?.serverUrl.orEmpty()) }
    var email by rememberSaveable {
        mutableStateOf(request?.email ?: account?.email?.run { confirmed ?: pending } ?: account?.username?.takeIf { '@' in it }.orEmpty())
    }
    var password by remember { mutableStateOf("") }
    val linkOpened = model.resetToken != null
    val complete = server.isNotBlank() && email.isNotBlank()
    Page(str(R.string.forgot_password), model::back, busy = model.busy) {
        Text(str(if (linkOpened) R.string.reset_text else R.string.forgot_text))
        ServerField(server, { server = it }, enabled = account == null)
        EmailField(email, { email = it })
        if (linkOpened) {
            PasswordField(password, { password = it }, str(R.string.new_password), str(R.string.password_rule, MIN_PASSWORD))
            Button({ model.resetPassword(server, email, password) }, Modifier.fillMaxWidth(), enabled = complete && password.length >= MIN_PASSWORD && !model.busy) {
                Text(str(R.string.set_password))
            }
        } else {
            Button({ model.requestReset(server, email) }, Modifier.fillMaxWidth(), enabled = complete && !model.busy) { Text(str(R.string.send_link)) }
            if (request != null) {
                Text(str(R.string.reset_requested, request.email))
                // Not every browser can open the app.
                var link by remember { mutableStateOf("") }
                OutlinedTextField(
                    link, { link = if (model.openResetLink(it)) "" else it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.paste_link)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                )
            }
        }
    }
}
