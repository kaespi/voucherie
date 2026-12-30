package app.voucherie.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.voucherie.MainViewModel
import app.voucherie.R
import app.voucherie.Screen
import app.voucherie.core.AppState
import app.voucherie.core.Coupon

@Composable
fun App(model: MainViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(model, resources) { model.messages.collect { snackbar.showSnackbar(resources.getString(it)) } }

    Box(Modifier.fillMaxSize()) {
        if (model.loadFailed) {
            LoadFailedScreen(model)
        } else if (state.loaded) {
            BackHandler(enabled = model.stack.size > 1) { model.back() }
            val screen = model.stack.last()
            // Keeps scroll positions while other screens are on top. A new form, however, starts at its beginning.
            val key = if (screen == Screen.Edit) "Edit ${System.identityHashCode(model.form)}" else screen.toString()
            rememberSaveableStateHolder().SaveableStateProvider(key) {
                when (screen) {
                    Screen.CouponList -> ListScreen(model, state)
                    is Screen.Detail -> CouponOrBack(model, screen.id, state) { DetailScreen(model, state, it) }
                    is Screen.Code -> CouponOrBack(model, screen.id, state) { CodeScreen(model, it) }
                    is Screen.Document -> CouponOrBack(model, screen.id, state) { DocumentScreen(model, it) }
                    Screen.Edit -> model.form?.let { EditScreen(model, state, it) }
                    Screen.Groups -> GroupsScreen(model, state)
                    is Screen.Invite -> InviteScreen(model, screen.groupId)
                    Screen.Settings -> SettingsScreen(model, state)
                    is Screen.Account -> AccountScreen(model, screen.mode, state)
                }
            }
        }
        model.recoveryCode?.let { code -> RecoveryCodeDialog(code) { model.recoveryCode = null } }
        // Above the buttons at the bottom of most screens, so that a message never blocks them.
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 72.dp))
    }
}

/** The coupon may disappear at any time, because someone else redeemed it. */
@Composable
private fun CouponOrBack(model: MainViewModel, id: String, state: AppState, content: @Composable (Coupon) -> Unit) {
    val coupon = state.coupons.find { it.id == id }
    if (coupon != null) content(coupon) else if (model.moving != id) LaunchedEffect(Unit) { model.back() }
}

@Composable
private fun LoadFailedScreen(model: MainViewModel) {
    var confirm by remember { mutableStateOf(false) }
    Page(str(R.string.app_name), onBack = {}) {
        Text(str(R.string.load_failed))
        Button({ model.onForeground() }) { Text(str(R.string.try_again)) }
        TextButton({ confirm = true }) { Text(str(R.string.reset_app), color = MaterialTheme.colorScheme.error) }
    }
    if (confirm) {
        ConfirmDialog(str(R.string.reset_app), str(R.string.reset_app_text), str(R.string.reset_app), { confirm = false }, dangerous = true) { model.resetApp() }
    }
}

@Composable
private fun RecoveryCodeDialog(code: String, onDone: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {}, // only the button closes it, nobody should tap this away by accident
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(str(R.string.recovery_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(str(R.string.recovery_text))
                SelectionContainer {
                    Text(code.chunked(20).joinToString("\n") { it.trimEnd('-') }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium)
                }
            }
        },
        confirmButton = { Button(onDone) { Text(str(R.string.recovery_done)) } },
        dismissButton = { TextButton({ copySecret(context, code) }) { Text(str(R.string.copy)) } },
    )
}
