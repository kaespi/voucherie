package app.voucherie.ui

import android.content.Intent
import android.provider.Settings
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
import app.voucherie.AccountMode
import app.voucherie.MainActivity
import app.voucherie.MainViewModel
import app.voucherie.R
import app.voucherie.Screen
import app.voucherie.core.AccountInfo
import app.voucherie.core.AppState
import app.voucherie.core.ReminderSettings
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun SettingsScreen(model: MainViewModel, state: AppState) {
    Page(str(R.string.settings), model::back, busy = model.busy) {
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
            AccountSection(model, account, unsent = state.coupons.count { it.pending })
        }
    }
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
    Text(str(R.string.signed_in_as, account.username))
    Text(account.serverUrl, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (account.signedOut) {
        Hint(str(R.string.signed_out_banner)) { TextButton({ model.open(Screen.Account(AccountMode.SIGN_IN)) }) { Text(str(R.string.sign_in)) } }
    } else {
        OutlinedButton({ dialog = "password" }, Modifier.fillMaxWidth()) { Text(str(R.string.change_password)) }
        OutlinedButton({ dialog = "recovery" }, Modifier.fillMaxWidth()) { Text(str(R.string.new_recovery_code)) }
    }
    OutlinedButton({ dialog = "signOut" }, Modifier.fillMaxWidth()) { Text(str(R.string.sign_out)) }
    if (!account.signedOut) TextButton({ dialog = "delete" }, Modifier.fillMaxWidth()) { Text(str(R.string.delete_account), color = MaterialTheme.colorScheme.error) }

    val repository = model.repository
    val close = { dialog = null }
    when (dialog) {
        "password" -> ChangePasswordDialog(close) { old, new ->
            model.run(wait = true) {
                repository.changePassword(old, new)
                model.message(R.string.password_changed)
            }
        }
        "recovery" -> TextDialog(str(R.string.new_recovery_code), str(R.string.password), str(R.string.create), close, text = str(R.string.new_recovery_text), password = true) {
            model.run(wait = true) { model.recoveryCode = repository.changeRecoveryCode(it) }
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

@Composable
private fun ChangePasswordDialog(onDismiss: () -> Unit, onChange: (old: String, new: String) -> Unit) {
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
                PasswordField(new, { new = it }, str(R.string.new_password), str(R.string.password_rule, MIN_PASSWORD))
            }
        },
        confirmButton = { Button({ onDismiss(); onChange(old, new) }, enabled = old.isNotEmpty() && new.length >= MIN_PASSWORD) { Text(str(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
    )
}

@Composable
fun AccountScreen(model: MainViewModel, mode: AccountMode, state: AppState) {
    val account = state.account // set when signing in again after the session ended
    var server by rememberSaveable { mutableStateOf(account?.serverUrl.orEmpty()) }
    var username by rememberSaveable { mutableStateOf(account?.username.orEmpty()) }
    var registrationCode by remember { mutableStateOf("") }
    var recoveryCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val registering = mode == AccountMode.REGISTER
    val newPassword = mode != AccountMode.SIGN_IN

    val title = str(when (mode) {
        AccountMode.REGISTER -> R.string.create_account
        AccountMode.SIGN_IN -> R.string.sign_in
        AccountMode.FORGOT -> R.string.forgot_password
    })
    Page(title, model::back, busy = model.busy) {
        Text(str(when (mode) {
            AccountMode.REGISTER -> R.string.register_text
            AccountMode.SIGN_IN -> R.string.sign_in_text
            AccountMode.FORGOT -> R.string.forgot_text
        }))
        val plain = KeyboardOptions(autoCorrectEnabled = false)
        OutlinedTextField(
            server, { server = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.server)) }, placeholder = { Text("example.com/voucherie") }, singleLine = true,
            enabled = account == null, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        )
        if (registering) OutlinedTextField(
            registrationCode, { registrationCode = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.registration_code)) }, singleLine = true, keyboardOptions = plain,
            supportingText = { Text(str(R.string.registration_code_hint)) },
        )
        OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.username)) }, singleLine = true, enabled = account == null, keyboardOptions = plain)
        if (mode == AccountMode.FORGOT) OutlinedTextField(
            recoveryCode, { recoveryCode = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.recovery_code)) }, keyboardOptions = plain,
        )
        PasswordField(
            password, { password = it }, str(if (mode == AccountMode.FORGOT) R.string.new_password else R.string.password),
            supporting = if (newPassword) str(R.string.password_rule, MIN_PASSWORD) else null,
        )
        val complete = server.isNotBlank() && username.isNotBlank() && password.length >= (if (newPassword) MIN_PASSWORD else 1) &&
            (!registering || registrationCode.isNotBlank()) && (mode != AccountMode.FORGOT || recoveryCode.isNotBlank())
        Button({
            when (mode) {
                AccountMode.REGISTER -> model.register(server, registrationCode, username, password)
                AccountMode.SIGN_IN -> model.signIn(server, username, password)
                AccountMode.FORGOT -> model.resetPassword(server, username, recoveryCode, password)
            }
        }, Modifier.fillMaxWidth(), enabled = complete && !model.busy) { Text(title) }
        if (mode == AccountMode.SIGN_IN) TextButton({ model.open(Screen.Account(AccountMode.FORGOT)) }) { Text(str(R.string.forgot_password)) }
    }
}
