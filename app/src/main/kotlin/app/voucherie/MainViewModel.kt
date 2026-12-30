package app.voucherie

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import app.voucherie.core.Amounts
import app.voucherie.core.ApiException
import app.voucherie.core.CodeFormat
import app.voucherie.core.Codes
import app.voucherie.core.Coupon
import app.voucherie.core.CouponData
import app.voucherie.core.InvalidEmail
import app.voucherie.core.InvalidServerAddress
import app.voucherie.core.KeyMismatch
import app.voucherie.core.ListQuery
import app.voucherie.core.NewDocument
import app.voucherie.core.SortBy
import app.voucherie.core.UnreadableCoupons
import java.io.IOException
import java.security.GeneralSecurityException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AccountMode { REGISTER, SIGN_IN, FORGOT }

sealed interface Screen {
    data object CouponList : Screen
    data class Detail(val id: String) : Screen
    data class Code(val id: String) : Screen
    data class Document(val id: String) : Screen
    data object Edit : Screen
    data object Groups : Screen
    data class Invite(val groupId: String) : Screen
    data object Settings : Screen
    data class Account(val mode: AccountMode) : Screen
}

/** The coupon being entered or changed. Kept in memory only, so half-typed codes never reach the disk. */
class EditForm(coupon: Coupon?, defaultCurrency: String, defaultFolder: String, val privateVaultId: String) {
    val id = coupon?.id
    private val original = coupon?.data
    var title by mutableStateOf(original?.title.orEmpty())
    var description by mutableStateOf(original?.description.orEmpty())
    var amount by mutableStateOf(original?.amountValue?.takeIf { original.isPercentage }?.let { Amounts.format(it, Amounts.PERCENT).removeSuffix(Amounts.PERCENT) } ?: original?.amount.orEmpty())
    var currency by mutableStateOf(original?.currency ?: defaultCurrency)
    var expires by mutableStateOf(original?.expiryDate)
    var code by mutableStateOf(original?.code.orEmpty())
    var codeFormat by mutableStateOf(CodeFormat.of(original?.codeFormat))
    var folder by mutableStateOf(original?.folder ?: defaultFolder)
    var vaultId by mutableStateOf(coupon?.vaultId ?: privateVaultId)

    var keepImage by mutableStateOf(original?.imageId != null)
    var newImage by mutableStateOf<ByteArray?>(null)

    var document by mutableStateOf(original?.document)
    var newDocument by mutableStateOf<NewDocument?>(null)

    /** Picture waiting to be cropped and cleaned up. */
    var rawPicture by mutableStateOf<Bitmap?>(null)
    var takingPhoto by mutableStateOf(false)

    /** Photographing the whole coupon, to have the form filled in. */
    var scanning by mutableStateOf(false)
    var reading by mutableStateOf(false)
    var scanned by mutableStateOf<ScannedCoupon?>(null)
        private set

    /** Takes over what was read from a picture. Only empty fields and values from an earlier picture are replaced, never what the user has entered. */
    fun fill(coupon: ScannedCoupon) {
        val new = coupon.draft
        val old = scanned?.draft
        if (title.isBlank() || title == old?.title) title = new.title
        if (description.isBlank() || description == old?.description) description = new.description
        if (expires == null || expires == old?.expires) expires = new.expires
        if (amount.isBlank() || amount == old?.amount) {
            amount = new.amount.orEmpty()
            new.currency?.let { currency = it }
        }
        if (code.isBlank() || code == old?.code) {
            code = new.code
            codeFormat = new.codeFormat
        }
        if (!keepImage && newImage === scanned?.image) newImage = coupon.image
        scanned = coupon
    }

    /** The code was recognised as text, where a Q is easily mistaken for an O. Bar and QR codes do not have that problem. */
    val codeUncertain get() = codeFormat == null && code.isNotBlank() && code == scanned?.draft?.code

    val percentage get() = currency.trim() == Amounts.PERCENT
    private val value get() = if (percentage) Amounts.parsePercentage(amount) ?: unusualPercentage() else Amounts.parse(amount)

    /** Up to version 1.4, anything could be entered. Such a coupon can still be edited. */
    private fun unusualPercentage() = original?.takeIf { it.isPercentage }?.amountValue?.takeIf { it.compareTo(Amounts.parse(amount) ?: return null) == 0 }
    val amountValid get() = amount.isBlank() || value != null
    val codeValid get() = code.isBlank() || codeFormat?.let { Codes.draw(code.trim(), it) != null } ?: true
    val valid get() = title.isNotBlank() && amountValid && codeValid

    fun toData(): CouponData {
        val value = value?.toPlainString()
        // Based on the original, because it may contain things that only a newer version of the app knows.
        return (original ?: CouponData("")).copy(
            title = title.trim(),
            description = description.trim(),
            amount = value,
            currency = currency.trim().uppercase().takeIf { value != null && it.isNotEmpty() },
            expires = expires?.toString(),
            code = code.trim(),
            codeFormat = codeFormat?.name.takeIf { code.isNotBlank() },
            imageId = original?.imageId.takeIf { keepImage },
            folder = folder.trim(),
            document = document,
        )
    }

    private val initial = toData() to vaultId
    val changed get() = newImage != null || newDocument != null || initial != (toData() to vaultId)
}

class MainViewModel(private val app: VoucherieApp) : ViewModel() {
    val settings = app.settings
    val repository = app.repository
    val reminders = app.reminders
    val updates = app.updates
    val state = repository.state

    val stack = mutableStateListOf<Screen>(Screen.CouponList)
    var form by mutableStateOf<EditForm?>(null)
        private set
    var query by mutableStateOf(ListQuery(sortBy = settings.sortBy, descending = settings.sortDescending))

    var compact by mutableStateOf(settings.compactList)
        private set

    /** Something is running that the user has to wait for. */
    var busy by mutableStateOf(false)
        private set
    var loadFailed by mutableStateOf(false)
        private set

    /** Coupon that is about to get a new id, so its screen must not close when the old one disappears. */
    var moving by mutableStateOf<String?>(null)
        private set

    /** The secret from the link for resetting the password. */
    var resetToken by mutableStateOf<String?>(null)
        private set

    var locked by mutableStateOf(settings.appLock && MainActivity.canLock(app))
    var leftAt: Long? = null

    private val messageChannel = Channel<Int>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    init {
        updates.inUse = { busy || form != null || !Updates.awayLongEnough(leftAt) }
        updates.onFailure = { message(R.string.error_update) }
    }

    override fun onCleared() {
        updates.inUse = { false }
        updates.onFailure = {}
    }

    // ---- navigation ----

    fun open(screen: Screen) { stack += screen }

    fun back() {
        when (stack.last()) {
            Screen.CouponList -> return
            Screen.Edit -> {
                val form = form
                if (form?.rawPicture != null || form?.takingPhoto == true || form?.scanning == true) {
                    form.rawPicture = null
                    form.takingPhoto = false
                    form.scanning = false
                    return
                }
                this.form = null
            }
            else -> Unit
        }
        stack.removeAt(stack.lastIndex)
    }

    private fun showOnly(screen: Screen) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (screen != Screen.CouponList) stack += screen
    }

    fun openFromNotification(id: String) {
        if (form == null) showOnly(Screen.Detail(id)) // do not throw away something being typed
    }

    fun showUpdate() {
        if (form == null) showOnly(Screen.CouponList)
    }

    /** @return whether [link] is one for resetting the password; it may also be the address of the page in the browser */
    fun openResetLink(link: String): Boolean {
        resetToken = RESET_LINK.find(link.trim())?.groupValues?.get(1) ?: return false
        val screen = Screen.Account(AccountMode.FORGOT)
        if (stack.last() != screen) open(screen)
        return true
    }

    // ---- running things ----

    fun message(@StringRes text: Int) { messageChannel.trySend(text) }

    /** Runs [block] to the end even if the screen is closed; problems are shown to the user. */
    fun run(wait: Boolean = false, onError: ((Exception) -> Unit)? = null, block: suspend () -> Unit) {
        if (wait) {
            if (busy) return
            busy = true
        }
        app.scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError?.invoke(e) ?: message(errorText(e))
            } finally {
                if (wait) busy = false
            }
        }
    }

    /** Like [run], for changes to coupons: afterwards they are uploaded as soon as possible. */
    private fun change(block: suspend () -> Unit) = run {
        block()
        if (state.value.account != null) SyncWorker.requestNow(app)
    }

    fun onForeground() {
        app.scope.launch {
            try {
                repository.load()
                loadFailed = false
            } catch (_: Exception) {
                loadFailed = true
                return@launch
            }
            reminders.scheduleNext()
            reminders.check()
            repository.sync()
        }
    }

    fun refresh() = run { repository.sync() }

    fun resetApp() = run(wait = true) {
        repository.reset()
        loadFailed = false
    }

    // ---- updates ----

    fun setAutoUpdate(enabled: Boolean) {
        settings.autoUpdate = enabled
        updates.schedule()
    }

    fun checkForUpdate() = run(wait = true) { if (updates.check() == null) message(R.string.up_to_date) }
    fun installUpdate() = run(wait = true) { updates.installNow() }

    // ---- coupons ----

    fun sort(by: SortBy) {
        // Tapping the current order again turns it around.
        query = query.copy(sortBy = by, descending = by == query.sortBy && !query.descending)
        settings.sortBy = by
        settings.sortDescending = query.descending
    }

    fun showCompact(compact: Boolean) {
        this.compact = compact
        settings.compactList = compact
    }

    fun edit(coupon: Coupon?) {
        form = EditForm(coupon, settings.currency, query.folder.orEmpty(), state.value.privateVaultId)
        open(Screen.Edit)
    }

    /** Not tied to the form's screen: after a long search in the gallery, the lock screen takes its place. */
    fun loadPicture(uri: Uri) {
        val form = form ?: return
        run {
            val picture = withContext(Dispatchers.IO) { Pictures.load(app, uri) }
            if (picture != null) form.rawPicture = picture else message(R.string.error_picture)
        }
    }

    fun scanCoupon(uri: Uri) = scanCoupon { withContext(Dispatchers.IO) { Pictures.load(app, uri) } }
    fun scanCoupon(photo: Bitmap) = scanCoupon { photo }

    /** Reads the whole coupon on the phone itself and fills in the form. */
    private fun scanCoupon(load: suspend () -> Bitmap?) {
        val form = form ?: return
        form.scanning = false
        run(wait = true) {
            form.reading = true
            try {
                val picture = load() ?: return@run message(R.string.error_picture)
                form.fill(app.scanner.scan(picture, state.value.coupons.map { it.data.title }.distinct()))
            } finally {
                form.reading = false
            }
        }
    }

    /** If the coupon has no code yet, it is taken from the document. */
    fun loadDocument(uri: Uri) {
        val form = form ?: return
        run(wait = true) {
            val document = withContext(Dispatchers.IO) { Documents.load(app, uri) } ?: return@run message(R.string.error_document)
            form.newDocument = document
            if (form.code.isNotBlank() || form.newImage != null || form.keepImage) return@run
            val code = withContext(Dispatchers.Default) { Documents.findCode(app, document) } ?: return@run
            if (form.code.isNotBlank()) return@run // typed in the meantime
            form.code = code.text
            form.codeFormat = code.format
            message(R.string.code_found)
        }
    }

    fun saveForm() {
        val form = form ?: return
        if (!form.valid) return
        run(wait = true) {
            val data = form.toData()
            val id = repository.save(form.id, form.vaultId, data, form.newImage, form.newDocument)
            data.currency?.takeIf { it != Amounts.PERCENT }?.let { settings.currency = it }
            this.form = null
            showOnly(Screen.Detail(id))
            if (state.value.account != null) SyncWorker.requestNow(app)
        }
    }

    fun move(coupon: Coupon, vaultId: String) = change {
        moving = coupon.id
        try {
            val id = repository.save(coupon.id, vaultId, coupon.data)
            val index = stack.indexOf(Screen.Detail(coupon.id))
            if (index >= 0) stack[index] = Screen.Detail(id)
        } finally {
            moving = null
        }
    }

    fun setAmount(coupon: Coupon, amount: String) = change { repository.update(coupon.id) { it.copy(amount = amount) } }
    fun markReviewed(coupon: Coupon) = change { repository.markReviewed(coupon.id) }

    fun delete(coupon: Coupon) {
        showOnly(Screen.CouponList)
        change { repository.delete(coupon.id) }
        message(R.string.deleted)
    }

    fun createFolder(name: String) = change {
        repository.createFolder(name)
        query = query.copy(folder = name.trim())
    }

    fun renameFolder(name: String, newName: String) = change {
        repository.renameFolder(name, newName)
        query = query.copy(folder = newName.trim().ifEmpty { null })
    }

    // ---- account ----

    fun register(server: String, code: String, email: String, password: String) = run(wait = true) {
        val mailSent = repository.register(server, code, email, password)
        showOnly(Screen.Groups)
        message(if (mailSent) R.string.confirmation_sent else R.string.error_mail_failed)
        repository.sync()
    }

    fun signIn(server: String, login: String, password: String) = run(wait = true) {
        repository.signIn(server, login, password)
        showOnly(Screen.CouponList)
        repository.sync()
    }

    fun requestReset(server: String, email: String) = run(wait = true) { repository.requestReset(server, email) }

    fun resetPassword(server: String, email: String, password: String) {
        val token = resetToken ?: return
        run(wait = true) {
            try {
                repository.resetPassword(server, email, token, password)
            } catch (e: ApiException) {
                if (e.code == "bad_link") resetToken = null // a new one has to be requested
                throw e
            }
            resetToken = null
            showOnly(Screen.Account(AccountMode.SIGN_IN)) // in case the connection fails now
            repository.signIn(server, email, password)
            showOnly(Screen.CouponList)
            message(R.string.password_changed)
            repository.sync()
        }
    }

    companion object {
        private val RESET_LINK = Regex("[/#]([a-f0-9]{64})$")

        @StringRes
        fun errorText(e: Exception): Int = when (e) {
            is ApiException -> when (e.code) {
                "wrong_credentials" -> R.string.error_wrong_credentials
                "bad_registration_code" -> R.string.error_registration_code
                "email_taken" -> R.string.error_email_taken
                "bad_username" -> R.string.error_no_such_user
                "bad_email" -> R.string.error_bad_email
                "mail_not_configured" -> R.string.error_mail_not_configured
                "mail_failed" -> R.string.error_mail_failed
                "bad_link" -> R.string.error_bad_link
                "link_of_other_account" -> R.string.error_link_of_other_account
                "too_many_attempts" -> R.string.error_too_many_attempts
                "no_such_user" -> R.string.error_no_such_user
                "already_member" -> R.string.error_already_member
                "group_not_empty" -> R.string.error_group_not_empty
                "owns_groups" -> R.string.error_owns_groups
                "signed_out" -> R.string.error_signed_out
                "not_voucherie" -> R.string.error_not_voucherie
                "not_configured" -> R.string.error_not_configured
                "https_required" -> R.string.error_https_required
                "unknown_action", "server_outdated" -> R.string.error_server_outdated
                "database_newer" -> R.string.error_database_newer
                "vault_full", "too_large" -> R.string.error_too_large
                else -> R.string.error_server
            }
            is UnreadableCoupons -> R.string.error_unreadable
            is KeyMismatch -> R.string.error_key_mismatch
            is InvalidServerAddress -> R.string.error_server_address
            is InvalidEmail -> R.string.error_bad_email
            is UpdateFailed -> R.string.error_update
            is DocumentTooLarge -> R.string.error_document_too_large
            is javax.net.ssl.SSLException -> R.string.error_tls
            is IOException -> R.string.error_offline
            is GeneralSecurityException -> R.string.error_crypto
            else -> R.string.error_unknown
        }
    }
}

fun daysUntil(date: LocalDate): Long = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), date)
