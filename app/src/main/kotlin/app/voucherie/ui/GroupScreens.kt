package app.voucherie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.voucherie.AccountMode
import app.voucherie.MainViewModel
import app.voucherie.R
import app.voucherie.Screen
import app.voucherie.core.AccountInfo
import app.voucherie.core.AppState
import app.voucherie.core.CodeFormat
import app.voucherie.core.Codes
import app.voucherie.core.Contact
import app.voucherie.core.ContactCode
import app.voucherie.core.Group
import app.voucherie.core.Invite
import app.voucherie.core.Member

@Composable
fun GroupsScreen(model: MainViewModel, state: AppState) {
    var creating by remember { mutableStateOf(false) }
    Page(str(R.string.groups), model::back, busy = model.busy) {
        val account = state.account
        if (account == null) {
            Text(str(R.string.groups_need_account))
            AccountButtons(model)
            return@Page
        }
        state.invites.forEach { InviteCard(model, it) }
        if (state.groups.isEmpty()) Text(str(R.string.groups_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.groups.forEach { GroupCard(model, state, it) }
        Button({ creating = true }, enabled = !model.busy) { Text(str(R.string.new_group)) }
        MyCode(account)
    }
    if (creating) {
        TextDialog(str(R.string.new_group), str(R.string.name), str(R.string.create), { creating = false }) { name -> model.run(wait = true) { model.repository.createGroup(name) } }
    }
}

@Composable
fun AccountButtons(model: MainViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button({ model.open(Screen.Account(AccountMode.REGISTER)) }) { Text(str(R.string.create_account)) }
        OutlinedButton({ model.open(Screen.Account(AccountMode.SIGN_IN)) }) { Text(str(R.string.sign_in)) }
    }
}

@Composable
private fun InviteCard(model: MainViewModel, invite: Invite) {
    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(str(R.string.invited_banner, invite.fromUsername, invite.groupName), style = MaterialTheme.typography.titleMedium)
            Text(str(R.string.invite_check, invite.fromUsername), style = MaterialTheme.typography.bodyMedium)
            SafetyCode(invite.safetyCode)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ model.run(wait = true) { model.repository.acceptInvite(invite.vaultId) } }, enabled = !model.busy) { Text(str(R.string.accept)) }
                TextButton({ model.run(wait = true) { model.repository.leaveGroup(invite.vaultId) } }, enabled = !model.busy) { Text(str(R.string.decline)) }
            }
        }
    }
}

@Composable
private fun GroupCard(model: MainViewModel, state: AppState, group: Group) {
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Member?>(null) }
    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(group.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, str(R.string.more)) }
                    DropdownMenu(menu, { menu = false }) {
                        @Composable
                        fun entry(label: Int, action: String) = DropdownMenuItem({ Text(str(label)) }, { menu = false; dialog = action })
                        if (group.owned) {
                            entry(R.string.rename, "rename")
                            entry(R.string.delete_group, "delete")
                        } else {
                            entry(R.string.leave_group, "leave")
                        }
                    }
                }
            }
            for (member in group.members) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(if (member.username == state.account?.username) str(R.string.you, member.username) else member.username)
                        if (member.owner || member.pending) {
                            Text(str(if (member.owner) R.string.owner else R.string.invited), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (group.owned && !member.owner) IconButton({ removing = member }) { Icon(Icons.Outlined.PersonRemove, str(R.string.remove_member)) }
                }
            }
            if (group.owned) FilledTonalButton({ model.open(Screen.Invite(group.id)) }) {
                Icon(Icons.Outlined.PersonAdd, null)
                Text(str(R.string.invite), Modifier.padding(start = 8.dp))
            }
        }
    }
    val repository = model.repository
    when (dialog) {
        "rename" -> TextDialog(str(R.string.rename), str(R.string.name), str(R.string.rename), { dialog = null }, initial = group.name) { name -> model.run(wait = true) { repository.renameGroup(group.id, name) } }
        "delete" -> ConfirmDialog(str(R.string.delete_group), str(R.string.delete_group_text), str(R.string.delete), { dialog = null }, dangerous = true) { model.run(wait = true) { repository.deleteGroup(group.id) } }
        "leave" -> ConfirmDialog(str(R.string.leave_group), str(R.string.leave_group_text), str(R.string.leave_group), { dialog = null }, dangerous = true) { model.run(wait = true) { repository.leaveGroup(group.id) } }
    }
    removing?.let { member ->
        ConfirmDialog(str(R.string.remove_member), str(R.string.remove_member_text, member.username), str(R.string.remove_member), { removing = null }, dangerous = true) {
            model.run(wait = true) { repository.removeMember(group.id, member.userId) }
        }
    }
}

@Composable
private fun MyCode(account: AccountInfo) {
    val matrix = remember(account.contactCode) { Codes.draw(account.contactCode, CodeFormat.QR_CODE) } ?: return
    Text(str(R.string.my_code), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
    Text(str(R.string.my_code_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(Color.White).padding(16.dp), Alignment.Center) {
        CodeImage(matrix, CodeFormat.QR_CODE, Modifier.fillMaxWidth(0.7f))
    }
    Text(str(R.string.signed_in_as, account.username))
    SafetyCode(account.safetyCode)
}

@Composable
private fun SafetyCode(code: String) = Text(
    str(R.string.safety_code) + "\n" + code.chunked(18).joinToString("\n") { it.trim() }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
)

@Composable
fun InviteScreen(model: MainViewModel, groupId: String) {
    var scanning by rememberSaveable { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var contact by remember { mutableStateOf<Contact?>(null) }

    if (scanning) {
        androidx.activity.compose.BackHandler { scanning = false }
        ScanScreen(str(R.string.scan_contact_hint), { scanning = false }, accept = { ContactCode.parse(it.text) != null }) { scanned ->
            scanning = false
            model.run(wait = true) { contact = model.repository.findUser(ContactCode.parse(scanned.text)!!) }
        }
        return
    }
    Page(str(R.string.invite), model::back, busy = model.busy) {
        val found = contact
        if (found == null) {
            Text(str(R.string.invite_text))
            Button({ scanning = true }, Modifier.fillMaxWidth(), enabled = !model.busy) {
                Icon(Icons.Outlined.QrCodeScanner, null)
                Text(str(R.string.scan_contact), Modifier.padding(start = 8.dp))
            }
            Text(str(R.string.invite_by_name), Modifier.padding(top = 16.dp))
            OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.username)) }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            OutlinedButton({ model.run(wait = true) { contact = model.repository.findUser(username) } }, enabled = username.isNotBlank() && !model.busy) { Text(str(R.string.find)) }
        } else {
            Text(found.username, style = MaterialTheme.typography.headlineSmall)
            if (found.verified) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.VerifiedUser, null, tint = MaterialTheme.colorScheme.primary)
                    Text(str(R.string.contact_verified))
                }
            } else {
                Text(str(R.string.compare_code, found.username))
                SafetyCode(found.safetyCode)
            }
            Text(str(R.string.invite_effect))
            Button({
                model.run(wait = true) {
                    model.repository.invite(groupId, found)
                    model.message(R.string.invite_sent)
                    if (model.stack.last() is Screen.Invite) model.back()
                }
            }, Modifier.fillMaxWidth(), enabled = !model.busy) { Text(str(if (found.verified) R.string.invite else R.string.codes_match)) }
            TextButton({ contact = null }) { Text(str(R.string.cancel)) }
        }
    }
}
