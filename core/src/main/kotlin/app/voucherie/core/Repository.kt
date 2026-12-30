package app.voucherie.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.security.GeneralSecurityException

data class Group(val id: String, val name: String, val owned: Boolean, val members: List<Member>)
data class Invite(val vaultId: String, val groupName: String, val fromUsername: String, val safetyCode: String)

/**
 * @property signedOut the server no longer accepts our session; coupons stay usable but do not sync
 * @property email null if the server cannot reset passwords
 */
data class AccountInfo(val username: String, val serverUrl: String, val signedOut: Boolean, val publicKey: ByteArray, val email: EmailStatus?) {
    val safetyCode: String get() = Crypto.safetyCode(username, publicKey)
    val contactCode: String get() = ContactCode(username, publicKey).toString()
}

data class AppState(
    val loaded: Boolean = false,
    val coupons: List<Coupon> = emptyList(),
    val folders: List<String> = emptyList(),
    val privateVaultId: String = "",
    val groups: List<Group> = emptyList(),
    val invites: List<Invite> = emptyList(),
    val account: AccountInfo? = null,
    val resetRequest: ResetRequest? = null,
    /** Coupons that this version of the app cannot read, probably because they were saved by a newer one. They are kept. */
    val unreadable: Int = 0,
    /** Coupons with changes that exist on this phone only. */
    val unsent: Int = 0,
    val syncing: Boolean = false,
    val syncError: Exception? = null,
) {
    fun groupName(vaultId: String) = groups.find { it.id == vaultId }?.name
}

/** What the QR code on the "my code" screen contains. Scanning it proves whose key it is. */
class ContactCode(val username: String, val publicKey: ByteArray) {
    override fun toString() = "$PREFIX$username:${publicKey.b64()}"

    companion object {
        private const val PREFIX = "voucherie-contact:"
        fun parse(text: String): ContactCode? = try {
            val rest = text.removePrefix(PREFIX)
            val key = rest.substringAfterLast(':').unb64()
            if (rest == text || key.size != Crypto.KEY_SIZE) null else ContactCode(rest.substringBeforeLast(':'), key)
        } catch (_: GeneralSecurityException) {
            null
        }
    }
}

/** A user found on the server. [verified] means their key was confirmed in person (by QR code or safety code). */
data class Contact(val userId: Long, val username: String, val publicKey: ByteArray, val verified: Boolean) {
    val safetyCode: String get() = Crypto.safetyCode(username, publicKey)
}

/** Continuing would erase coupons that this version of the app cannot read. */
class UnreadableCoupons : Exception("Some coupons cannot be read")

/** The key the server gave us for someone is not the one confirmed earlier: possible attack. */
class KeyMismatch(val username: String) : Exception("Key of $username does not match")

/**
 * The heart of the app: coupons, folders, groups and the account.
 *
 * All edits are saved on the phone first and work offline; [sync] exchanges them with the server.
 * [lock] guards the local state and is only held briefly, [syncLock] is held across network calls.
 */
class Repository(
    private val store: LocalStore,
    private val deviceKey: DeviceKey,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Entry(val record: ItemRecord, val data: CouponData, val base: CouponData?)
    private enum class FileKind(val action: String, val idField: String, val context: String, val of: (CouponData) -> String?) {
        IMAGE("getImage", "imageId", "image", CouponData::imageId),
        DOCUMENT("getDocument", "documentId", "document", { it.document?.id }),
    }
    private class Vault(val record: VaultRecord, val key: ByteArray, val name: String)

    private val lock = Mutex()
    private val syncLock = Mutex()
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state

    private lateinit var account: Account
    private var vaults = emptyMap<String, Vault>()
    private val entries = LinkedHashMap<String, Entry>()
    private val unreadable = LinkedHashMap<String, ItemRecord>()
    private var cleanUp = false
    private var ownFolders = emptyList<String>()
    private var invites = emptyList<RemoteInvite>()
    private var resetRequest: ResetRequest? = null

    // ---- loading and publishing state ------------------------------------------------------

    suspend fun load() = locked { }

    /** Last resort when the phone's key store lost our key: the local copy is unreadable, so start over. */
    suspend fun reset() = withContext(io) {
        lock.withLock {
            store.transaction { startFresh() }
            deleteUnusedFiles()
            publish()
        }
    }

    /** Runs [block] with exclusive access to loaded state, then publishes the result. */
    private suspend fun <T> locked(block: () -> T): T = withContext(io) {
        lock.withLock {
            if (!::account.isInitialized) loadFromStore()
            try {
                store.transaction(block).also { deleteUnusedFiles() }
            } catch (e: Throwable) {
                cleanUp = false
                loadFromStore() // the transaction was rolled back, so memory has to follow
                throw e
            } finally {
                publish()
            }
        }
    }

    private fun loadFromStore() {
        val stored = store.getValue(KEY_ACCOUNT)
        if (stored == null) {
            if (store.loadItems().isNotEmpty()) throw GeneralSecurityException("Coupons without their key") // never start over by itself
            store.transaction { startFresh() }
            deleteUnusedFiles()
            return
        }
        account = json.decodeFromString(Account.serializer(), deviceKey.unwrap(stored.unb64()).decodeToString())
        vaults = store.getValue(KEY_VAULTS)?.let { json.decodeFromString(ListSerializer(VaultRecord.serializer()), it) }.orEmpty()
            .associate { it.id to openVault(it) }
        ownFolders = store.getValue(KEY_FOLDERS)?.let {
            json.decodeFromString(ListSerializer(String.serializer()), deviceKey.unwrap(it.unb64()).decodeToString())
        }.orEmpty()
        resetRequest = store.getValue(KEY_RESET)?.let { json.decodeFromString(ResetRequest.serializer(), deviceKey.unwrap(it.unb64()).decodeToString()) }
        entries.clear()
        unreadable.clear()
        for (record in store.loadItems()) {
            val entry = decode(record)
            if (entry != null) entries[record.id] = entry else unreadable[record.id] = record
        }
    }

    /** A new, empty, offline account. */
    private fun startFresh() {
        store.loadItems().forEach { store.removeItem(it.id) }
        cleanFiles()
        store.putValue(KEY_TRUSTED, null)
        saveResetRequest(null)
        entries.clear()
        unreadable.clear()
        invites = emptyList()
        val vaultId = Crypto.newId()
        saveAccount(Account(Crypto.newKey().b64(), Crypto.randomBytes(Crypto.KEY_SIZE).b64(), vaultId))
        saveVaults(listOf(VaultRecord(vaultId, private = true, owned = true, wrappedKey = wrapVaultKey(vaultId, Crypto.newKey()))))
        saveFolders(emptyList())
    }

    private fun publish() {
        val coupons = entries.values.filterNot { it.record.delete }.map {
            Coupon(it.record.id, it.record.vaultId, it.data, it.record.updatedBy, pending = it.record.draft != null, needsReview = it.record.needsReview)
        }
        val folders = (ownFolders + coupons.map { it.data.folder }).filter(String::isNotBlank)
            .distinctBy(String::lowercase).sortedBy(String::lowercase)
        _state.update { old ->
            old.copy(
                loaded = true,
                coupons = coupons,
                folders = folders,
                privateVaultId = account.privateVaultId,
                groups = vaults.values.filterNot { it.record.private }.map { Group(it.record.id, it.name, it.record.owned, it.record.members) }
                    .sortedBy { it.name.lowercase() },
                invites = invites.mapNotNull { invite ->
                    openInvite(invite)?.let { (_, name) ->
                        Invite(invite.vaultId, name, invite.fromUsername, Crypto.safetyCode(invite.fromUsername, invite.fromPublicKey.unb64()))
                    }
                },
                account = account.username?.let { AccountInfo(it, account.serverUrl!!, account.signedOut, account.publicKey, account.email) },
                resetRequest = resetRequest,
                unreadable = unreadable.values.count { !it.delete },
                unsent = coupons.count { it.pending } + unreadable.values.count { it.draft != null && !it.delete },
            )
        }
    }

    // ---- coupons ---------------------------------------------------------------------------

    /**
     * Creates ([id] == null) or changes a coupon. A changed [vaultId] moves it to another group.
     *
     * @param newImage unencrypted image that replaces the current one. Without it, [data]'s imageId
     *   decides whether the existing image is kept (unchanged) or dropped (null).
     * @param newDocument likewise for the document
     * @return the coupon's id, which changes when it is moved
     */
    suspend fun save(id: String?, vaultId: String, data: CouponData, newImage: ByteArray? = null, newDocument: NewDocument? = null): String {
        // Files that have not been downloaded yet must be here before the coupon can move away from them.
        val old = id?.let { locked { entries[it] } }
        val moving = old != null && old.record.vaultId != vaultId
        val image = newImage ?: if (moving && data.imageId != null) image(old.record.id) ?: throw IOException("Image not available") else null
        val document = newDocument?.bytes
            ?: if (moving && data.document != null) document(old.record.id) ?: throw IOException("Document not available") else null
        return locked {
            val current = id?.let { entries[it] }
            val targetId = if (current == null || moving) Crypto.newId() else current.record.id
            val info = newDocument?.let { Document("", it.name, it.type, it.bytes.size) } ?: data.document
            val complete = data.copy(
                imageId = if (image != null) storeFile(FileKind.IMAGE, vaultId, targetId, image) else data.imageId,
                document = if (document != null) info?.copy(id = storeFile(FileKind.DOCUMENT, vaultId, targetId, document)) else info,
            )
            if (current != null && !moving) {
                edit(current) { complete }
            } else {
                insert(ItemRecord(targetId, vaultId, draft = encryptDraft(vaultId, targetId, complete)))
                if (current != null) markDeleted(current, after = targetId)
            }
            cleanFiles()
            targetId
        }
    }

    /** Changes a single aspect of a coupon, based on its current contents. */
    suspend fun update(id: String, change: (CouponData) -> CouponData) = locked { entries[id]?.let { edit(it, change) } }

    suspend fun markReviewed(id: String) = locked { entries[id]?.let { insert(it.record.copy(needsReview = false)) } }

    suspend fun delete(id: String) = locked {
        entries[id]?.let { markDeleted(it, after = null) }
        cleanFiles()
    }

    /** The decrypted image of a coupon, downloading it if necessary. Null if there is none or we are offline. */
    suspend fun image(id: String): ByteArray? = file(id, FileKind.IMAGE)

    /** The same for the attached document. */
    suspend fun document(id: String): ByteArray? = file(id, FileKind.DOCUMENT)

    private suspend fun file(id: String, kind: FileKind): ByteArray? = withContext(io) {
        val (record, fileId) = locked { entries[id]?.let { it.record to kind.of(it.data) } } ?: return@withContext null
        if (fileId == null) return@withContext null
        val encrypted = store.readFile(fileId) ?: download(record, kind, fileId) ?: return@withContext null
        val key = locked { vaults[record.vaultId]?.key } ?: return@withContext null
        try {
            Crypto.decrypt(key, encrypted, fileContext(kind, record.vaultId, id, fileId))
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun edit(entry: Entry, change: (CouponData) -> CouponData) {
        val data = change(entry.data)
        if (data == entry.data) return
        val r = entry.record
        insert(r.copy(draft = if (data == entry.base) null else encryptDraft(r.vaultId, r.id, data), updatedBy = account.username, needsReview = false))
    }

    private fun insert(record: ItemRecord) {
        entries[record.id] = decode(record) ?: throw GeneralSecurityException("Cannot read back coupon")
        unreadable.remove(record.id)
        store.putItem(record)
    }

    private fun remove(id: String) {
        entries.remove(id)
        unreadable.remove(id)
        store.removeItem(id)
    }

    private fun markDeleted(entry: Entry, after: String?) {
        // Even a coupon that seems never uploaded is reported once there is an account: the upload may be under way.
        if (account.username == null) remove(entry.record.id) else insert(entry.record.copy(delete = true, deleteAfter = after))
    }

    private fun storeFile(kind: FileKind, vaultId: String, itemId: String, content: ByteArray): String {
        val fileId = Crypto.newId()
        store.writeFile(fileId, Crypto.encrypt(vaults.getValue(vaultId).key, content, fileContext(kind, vaultId, itemId, fileId)))
        return fileId
    }

    /** Only once the transaction is complete: files do not come back if it is rolled back. */
    private fun cleanFiles() { cleanUp = true }

    private fun deleteUnusedFiles() {
        if (!cleanUp) return
        cleanUp = false
        if (unreadable.isNotEmpty()) return // one of the files may belong to them
        // Files of coupons being moved stay until the move has reached the server.
        val used = entries.values.flatMapTo(mutableSetOf()) { entry ->
            FileKind.entries.flatMap { kind -> listOfNotNull(kind.of(entry.data), entry.base?.let(kind.of)) }
        }
        (store.fileIds() - used).forEach(store::deleteFile)
    }

    // ---- folders ---------------------------------------------------------------------------

    suspend fun createFolder(name: String) = locked { saveFolders(ownFolders + name.trim()) }

    /** Renames a folder in all coupons. An empty or existing [newName] removes or merges it. */
    suspend fun renameFolder(name: String, newName: String) = locked {
        val target = newName.trim()
        saveFolders(ownFolders.filterNot { it.equals(name, ignoreCase = true) } + listOf(target).filter(String::isNotEmpty))
        entries.values.filter { it.data.folder.equals(name, ignoreCase = true) && !it.record.delete }
            .forEach { edit(it) { data -> data.copy(folder = target) } }
    }

    private fun saveFolders(folders: List<String>) {
        ownFolders = folders.distinctBy(String::lowercase)
        val text = json.encodeToString(ListSerializer(String.serializer()), ownFolders)
        store.putValue(KEY_FOLDERS, deviceKey.wrap(text.toByteArray()).b64())
    }

    // ---- account ---------------------------------------------------------------------------

    /**
     * Creates an account on the server; coupons entered so far are uploaded by the next [sync].
     * @return whether the mail for confirming the address could be sent
     */
    suspend fun register(serverUrl: String, registrationCode: String, email: String, password: String): Boolean = network {
        val url = ApiClient.normalizeUrl(serverUrl)
        val name = normalizeEmail(email) // the first address also becomes the user name
        val api = ApiClient(url).also { it.checkIsVoucherie(ApiClient.WITH_EMAIL) }
        val local = locked { check(account.username == null); account }
        val wrappedVaultKey = locked { vaults.getValue(local.privateVaultId).record.wrappedKey }
        val accountKey = local.accountKey.unb64()
        val credentials = newCredentials(name, password, accountKey)
        val answer = api.call("register", RegisterAnswer.serializer()) {
            put("code", registrationCode.trim())
            put("email", name)
            put("accountKey", accountKey.b64()) // the spare key, see [setEmail]
            credentials()
            put("publicKey", local.publicKey.b64())
            put("wrappedPrivateKey", Crypto.encrypt(accountKey, local.privateKey.unb64(), "private-key").b64())
            put("vaultId", local.privateVaultId)
            put("wrappedVaultKey", wrappedVaultKey)
        }
        locked {
            saveAccount(local.copy(serverUrl = url, username = name, userId = answer.userId, token = answer.token, email = EmailStatus(pending = name)))
        }
        answer.mailSent
    }

    /**
     * Signs in. Coupons entered on this phone before are added to the account.
     * @param login the e-mail address, or the user name of an account from the time before there were addresses
     */
    suspend fun signIn(serverUrl: String, login: String, password: String) = network {
        val url = ApiClient.normalizeUrl(serverUrl)
        val typed = normalizeUsername(login)
        val api = ApiClient(url).also { it.checkIsVoucherie() }
        val keys = passwordKeys(api, typed, password)
        val answer = api.call("login", LoginAnswer.serializer()) {
            put("username", typed)
            put("authKey", keys.auth.b64())
        }
        val name = answer.username ?: typed
        val accountKey = Crypto.decrypt(keys.wrap, answer.accountKeyPw.unb64(), "account-key|password|$name")
        val current = locked { account }
        if (current.username == name && current.accountKey == accountKey.b64()) {
            // Same account, only the session had ended: keep everything, including changes not yet uploaded.
            locked { saveAccount(current.copy(serverUrl = url, token = answer.token, signedOut = false)) }
            return@network
        }
        check(current.username == null) { "Sign out first" }
        if (locked { unreadable.isNotEmpty() }) throw UnreadableCoupons()
        val privateKey = Crypto.decrypt(accountKey, answer.wrappedPrivateKey.unb64(), "private-key")
        val remote = ApiClient(url, answer.token).call("sync", SyncAnswer.serializer())
        val privateVault = remote.vaults.single { it.kind == "private" }

        val existing = locked { entries.values.filterNot { it.record.delete }.map { it.record.id to it.data } }
            .map { (id, data) ->
                val image = image(id)
                val document = document(id)
                // Something is there, but cannot be read. Going on would delete it.
                fun lost(fileId: String?, content: ByteArray?) = content == null && fileId != null && store.readFile(fileId) != null
                if (lost(data.imageId, image) || lost(data.document?.id, document)) throw UnreadableCoupons()
                Triple(data, image, document)
            }
        locked {
            val folders = ownFolders
            startFresh()
            saveAccount(Account(accountKey.b64(), privateKey.b64(), privateVault.id, url, name, answer.userId, answer.token))
            saveFolders(folders)
            applyRemote(remote)
            for ((data, image, document) in existing) {
                val id = Crypto.newId()
                val copy = data.copy(
                    imageId = image?.let { storeFile(FileKind.IMAGE, privateVault.id, id, it) },
                    document = document?.let { data.document?.copy(id = storeFile(FileKind.DOCUMENT, privateVault.id, id, it)) },
                )
                insert(ItemRecord(id, privateVault.id, draft = encryptDraft(privateVault.id, id, copy)))
            }
        }
    }

    /** Has a link sent to [email], with which [resetPassword] works. Whether there is such an account is not revealed. */
    suspend fun requestReset(serverUrl: String, email: String) = withContext(io) {
        val request = ResetRequest(ApiClient.normalizeUrl(serverUrl), normalizeEmail(email))
        val api = ApiClient(request.serverUrl).also { it.checkIsVoucherie(ApiClient.WITH_EMAIL) }
        api.call("requestReset") { put("email", request.email) }
        locked { saveResetRequest(request) }
    }

    /**
     * Sets a new password with the secret from the link. All phones have to sign in again, including this one.
     *
     * The link does not say which server it belongs to: anybody could make up a link that leads to their own
     * server. The user's own input has to be used for [serverUrl] and [email].
     */
    suspend fun resetPassword(serverUrl: String, email: String, token: String, newPassword: String) = withContext(io) {
        val address = normalizeEmail(email)
        val api = ApiClient(ApiClient.normalizeUrl(serverUrl)).also { it.checkIsVoucherie(ApiClient.WITH_EMAIL) }
        val answer = api.call("openReset", ResetAnswer.serializer()) { put("token", token) }
        val current = locked { account.username }
        if (answer.email != address || (current != null && current != answer.username)) throw ApiException(200, "link_of_other_account")
        val accountKey = answer.accountKey.unb64()
        // The new password replaces the only other copy of the key. A wrong one would lock the coupons away for good.
        Crypto.decrypt(accountKey, answer.wrappedPrivateKey.unb64(), "private-key")
        val credentials = newCredentials(answer.username, newPassword, accountKey)
        api.call("finishReset") {
            put("token", token)
            credentials()
        }
        locked { saveResetRequest(null) }
    }

    private fun saveResetRequest(request: ResetRequest?) {
        resetRequest = request
        store.putValue(KEY_RESET, request?.let { deviceKey.wrap(json.encodeToString(ResetRequest.serializer(), it).toByteArray()).b64() })
    }

    /**
     * Sets the address for resetting the password; it counts once the link sent to it has been opened.
     *
     * This hands the account key to the server, which encrypts it (server/lib/Reset.php). It must therefore only
     * happen when the user asks for it, never because the server does.
     */
    suspend fun setEmail(email: String, password: String) = network {
        val account = locked { account }
        val address = normalizeEmail(email)
        val api = api(account).also { it.checkIsVoucherie(ApiClient.WITH_EMAIL) }
        val keys = passwordKeys(api, account.username!!, password)
        api.call("setEmail") {
            put("authKey", keys.auth.b64())
            put("email", address)
            put("accountKey", account.accountKey)
        }
        locked { saveAccount(this.account.copy(email = EmailStatus(this.account.email?.confirmed, address))) }
    }

    /** Sends the mail for confirming the address again. */
    suspend fun resendConfirmation() = network {
        api(locked { account }).call("resendConfirmation")
        Unit
    }

    /** Also ends the sessions of all other phones, so this is what to do when one gets lost. */
    suspend fun changePassword(oldPassword: String, newPassword: String) = network {
        val account = locked { account }
        val api = api(account)
        val old = passwordKeys(api, account.username!!, oldPassword)
        val credentials = newCredentials(account.username, newPassword, account.accountKey.unb64())
        api.call("changePassword") {
            put("oldAuthKey", old.auth.b64())
            credentials()
        }
        Unit
    }

    /** Removes everything from this phone. The account and its coupons stay on the server. */
    suspend fun signOut() = network {
        val account = locked { account }
        try {
            api(account).call("logout")
        } catch (_: IOException) {
            // Offline or already signed out. The token is wiped here in any case.
        }
        locked { startFresh() }
    }

    suspend fun deleteAccount(password: String) = network {
        val account = locked { account }
        val api = api(account)
        val keys = passwordKeys(api, account.username!!, password)
        api.call("deleteAccount") { put("authKey", keys.auth.b64()) }
        locked { startFresh() }
    }

    private fun passwordKeys(api: ApiClient, username: String, password: String): PasswordKeys {
        val answer = api.call("prelogin", PreloginAnswer.serializer()) { put("username", username) }
        return PasswordKeys.fromPassword(password, answer.salt.unb64(), KdfParams.parse(answer.kdf))
    }

    private fun newCredentials(username: String, password: String, accountKey: ByteArray): JsonObjectBuilder.() -> Unit {
        val salt = Crypto.randomBytes(16)
        val keys = PasswordKeys.fromPassword(password, salt, KdfParams.DEFAULT)
        return {
            put("salt", salt.b64())
            put("kdf", KdfParams.DEFAULT.toString())
            put("authKey", keys.auth.b64())
            put("accountKeyPw", Crypto.encrypt(keys.wrap, accountKey, "account-key|password|$username").b64())
        }
    }

    private fun normalizeUsername(name: String) = name.trim().lowercase()

    private fun normalizeEmail(email: String): String = normalizeUsername(email).also { if (!EMAIL.matches(it) || it.length > 64) throw InvalidEmail() }

    // ---- groups ----------------------------------------------------------------------------

    suspend fun createGroup(name: String) = changeGroups { api ->
        val id = Crypto.newId()
        val key = Crypto.newKey()
        api.call("createGroup") {
            put("id", id)
            put("nameBlob", encryptName(id, key, name))
            put("wrappedKey", wrapVaultKey(id, key))
        }
    }

    suspend fun renameGroup(id: String, name: String) = changeGroups { api ->
        val key = locked { vaults.getValue(id).key }
        api.call("renameGroup") {
            put("id", id)
            put("nameBlob", encryptName(id, key, name))
        }
    }

    /** Only possible while no coupons are in the group. */
    suspend fun deleteGroup(id: String) = changeGroups { api -> api.call("deleteGroup") { put("id", id) } }

    /** Finds a user by e-mail address or user name. */
    suspend fun findUser(username: String): Contact = network {
        val user = api(locked { account }).call("lookupUser", UserAnswer.serializer()) { put("username", normalizeUsername(username)) }
        val key = user.publicKey.unb64()
        val trusted = locked { trustedKeys()[user.username] }
        if (trusted != null && trusted != user.publicKey) throw KeyMismatch(user.username)
        Contact(user.userId, user.username, key, verified = trusted != null)
    }

    /** Finds the user whose contact QR code was scanned; the scan confirms their key. */
    suspend fun findUser(code: ContactCode): Contact {
        val contact = findUser(code.username)
        if (!contact.publicKey.contentEquals(code.publicKey)) throw KeyMismatch(contact.username)
        return contact.copy(verified = true)
    }

    /** Invites someone. Call only after the user has confirmed the contact; their key is remembered from now on. */
    suspend fun invite(groupId: String, contact: Contact) = changeGroups { api ->
        val (key, privateKey) = locked { vaults.getValue(groupId).key to account.privateKey.unb64() }
        api.call("invite") {
            put("vaultId", groupId)
            put("userId", contact.userId)
            put("sealedKey", Crypto.seal(key, privateKey, contact.publicKey, "invite|$groupId").b64())
        }
        locked { trust(contact.username, contact.publicKey) }
    }

    suspend fun acceptInvite(vaultId: String) = changeGroups { api ->
        val invite = locked { invites.first { it.vaultId == vaultId } }
        val (key, _) = openInvite(invite) ?: throw GeneralSecurityException("Invitation cannot be opened")
        val trusted = locked { trustedKeys()[invite.fromUsername] }
        if (trusted != null && trusted != invite.fromPublicKey) throw KeyMismatch(invite.fromUsername)
        api.call("acceptInvite") {
            put("vaultId", vaultId)
            // From now on the key is protected by our own account key; the invitation is no longer needed.
            put("wrappedKey", wrapVaultKey(vaultId, key))
        }
        locked { trust(invite.fromUsername, invite.fromPublicKey.unb64()) }
    }

    suspend fun removeMember(groupId: String, userId: Long) = changeGroups { api ->
        api.call("removeMember") {
            put("vaultId", groupId)
            put("userId", userId)
        }
    }

    suspend fun leaveGroup(groupId: String) = removeMember(groupId, locked { account.userId })

    private suspend fun changeGroups(action: suspend (ApiClient) -> Unit) = network {
        action(api(locked { account }))
        syncNow()
    }

    private fun openInvite(invite: RemoteInvite): Pair<ByteArray, String>? = try {
        val key = Crypto.openSealed(invite.sealedKey.unb64(), account.privateKey.unb64(), invite.fromPublicKey.unb64(), "invite|${invite.vaultId}")
        key to decryptName(invite.vaultId, key, invite.nameBlob)
    } catch (_: GeneralSecurityException) {
        null // forged or damaged: do not even show it
    }

    private fun trustedKeys(): Map<String, String> = store.getValue(KEY_TRUSTED)
        ?.let { json.decodeFromString(trustedSerializer, deviceKey.unwrap(it.unb64()).decodeToString()) }.orEmpty()

    private fun trust(username: String, publicKey: ByteArray) {
        val text = json.encodeToString(trustedSerializer, trustedKeys() + (username to publicKey.b64()))
        store.putValue(KEY_TRUSTED, deviceKey.wrap(text.toByteArray()).b64())
    }

    // ---- synchronisation -------------------------------------------------------------------

    /**
     * Exchanges changes with the server. Does nothing without an account.
     * Problems are reported in [AppState.syncError].
     * @return true if everything is up to date
     */
    suspend fun sync(): Boolean {
        if (locked { account.username == null || account.signedOut }) return false
        _state.update { it.copy(syncing = true) }
        var error: Exception? = null
        try {
            network { syncNow() }
        } catch (e: IOException) {
            error = e
        } catch (e: GeneralSecurityException) {
            error = e
        } finally {
            _state.update { it.copy(syncing = false, syncError = error) }
        }
        return error == null
    }

    private suspend fun syncNow() {
        val api = api(locked { account })
        pull(api)
        for (id in locked { entries.values.filter { it.record.draft != null && !it.record.delete }.map { it.record.id } }) upload(api, id)
        for (id in locked { entries.values.filter { it.record.delete }.map { it.record.id } }) uploadDeletion(api, id)
        // Fetch all files now, so that they are there when standing in a shop without reception.
        val missing = locked {
            val present = store.fileIds()
            entries.values.filter { !it.record.delete }.flatMap { entry ->
                FileKind.entries.mapNotNull { kind -> kind.of(entry.data)?.takeIf { it !in present }?.let { Triple(entry.record, kind, it) } }
            }
        }
        missing.forEach { (record, kind, fileId) -> download(record, kind, fileId, api) }
    }

    private suspend fun pull(api: ApiClient) {
        val cursors = locked { vaults.values.associate { it.record.id to it.record.seq } }
        val answer = api.call("sync", SyncAnswer.serializer()) {
            putJsonObject("cursors") { cursors.forEach { (id, seq) -> put(id, seq) } }
        }
        locked { applyRemote(answer) }
    }

    private fun applyRemote(answer: SyncAnswer) {
        if (answer.vaults.none { it.id == account.privateVaultId }) throw IOException("The server lost the private coupons")
        invites = answer.invites
        if (answer.email != account.email) saveAccount(account.copy(email = answer.email))
        // Coupons moved into a group that is gone in the meantime, but never uploaded, exist only here: keep them.
        val gone = vaults.keys - answer.vaults.map { it.id }.toSet()
        for (entry in entries.values.filter { it.record.vaultId in gone }) {
            if (entry.record.baseRev == 0 && !entry.record.delete) rescue(entry)
            remove(entry.record.id)
        }
        unreadable.values.filter { it.vaultId in gone && it.baseRev > 0 }.forEach { remove(it.id) }
        val before = vaults.mapValues { it.value.record.seq }
        val records = answer.vaults.map { VaultRecord(it.id, it.kind == "private", it.owned, it.wrappedKey, it.nameBlob, it.seq, it.members) }
        saveVaults(records)
        val notUnderstood = answer.items.filterNot(::applyRemoteItem).map { it.vaultId }.toSet()
        // Have them sent again until the app has been updated and can read them.
        if (notUnderstood.isNotEmpty()) saveVaults(records.map { if (it.id in notUnderstood) it.copy(seq = before[it.id] ?: 0) else it })
        cleanFiles()
    }

    private fun rescue(entry: Entry) {
        val target = account.privateVaultId
        val id = Crypto.newId()
        val old = entry.record
        fun copy(kind: FileKind) = kind.of(entry.data)?.let { fileId ->
            store.readFile(fileId)?.let {
                storeFile(kind, target, id, Crypto.decrypt(vaults.getValue(old.vaultId).key, it, fileContext(kind, old.vaultId, old.id, fileId)))
            }
        }
        val data = entry.data.copy(imageId = copy(FileKind.IMAGE), document = copy(FileKind.DOCUMENT)?.let { entry.data.document?.copy(id = it) })
        insert(ItemRecord(id, target, draft = encryptDraft(target, id, data)))
        entries.values.filter { it.record.deleteAfter == old.id }.forEach { insert(it.record.copy(deleteAfter = id)) }
    }

    /** @return false if the coupon could not be taken over, because this version of the app does not understand it */
    private fun applyRemoteItem(item: RemoteItem): Boolean {
        val mine = entries[item.id]
        if (item.deleted) {
            remove(item.id)
            return true
        }
        val hidden = unreadable[item.id]
        // Our own upload coming back, or a server trying to pass off an old version as new.
        if (item.rev <= ((mine?.record ?: hidden)?.baseRev ?: 0)) return true
        if (mine != null && mine.record.vaultId != item.vaultId) return true
        val base = ItemRecord(item.id, item.vaultId, item.rev, item.blob, updatedBy = item.updatedBy)
        val theirs = decode(base)?.data
        if (theirs == null || hidden?.draft != null) { // from a newer app, damaged or forged: keep what we have
            if (mine != null || hidden?.draft != null) return false
            unreadable[item.id] = base
            store.putItem(base)
            return true
        }
        if (mine == null) {
            insert(base)
            return true
        }
        if (mine.record.draft == null) {
            insert(base.copy(delete = mine.record.delete, deleteAfter = mine.record.deleteAfter, needsReview = mine.record.needsReview))
            return true
        }
        val merged = mergeCoupons(mine.base, mine.data, theirs)
        insert(
            base.copy(
                draft = if (merged.data == theirs) null else encryptDraft(item.vaultId, item.id, merged.data),
                delete = mine.record.delete,
                deleteAfter = mine.record.deleteAfter,
                needsReview = mine.record.needsReview || merged.conflict,
            ),
        )
        return true
    }

    private suspend fun upload(api: ApiClient, id: String) {
        var sentDocument: String? = null
        var documentMissing = false
        repeat(6) {
            val entry = locked { entries[id] } ?: return
            val record = entry.record
            if (record.draft == null || record.delete) return
            val rev = record.baseRev + 1
            val key = locked { vaults[record.vaultId]?.key } ?: return
            val blob = Crypto.encrypt(key, entry.data.encode(), itemContext(record.vaultId, id, rev)).b64()
            val imageId = entry.data.imageId
            val documentId = entry.data.document?.id
            try {
                if (documentId != null && documentId != sentDocument && (documentMissing || documentId != entry.base?.document?.id)) {
                    api.call("putDocument") {
                        put("vaultId", record.vaultId)
                        put("id", id)
                        put("documentId", documentId)
                        put("data", (store.readFile(documentId) ?: throw IOException("Document file missing")).b64())
                    }
                    sentDocument = documentId
                }
                api.call("putItem") {
                    put("vaultId", record.vaultId)
                    put("id", id)
                    put("rev", rev)
                    put("blob", blob)
                    if (imageId != null) put("imageId", imageId)
                    if (imageId != null && imageId != entry.base?.imageId) {
                        put("image", (store.readFile(imageId) ?: throw IOException("Image file missing")).b64())
                    }
                    put("documentId", documentId) // also if null, which tells the server that this version knows documents
                }
                locked {
                    entries[id]?.let { now ->
                        // The user may have edited again while the upload was running; that stays a draft.
                        val draft = now.record.draft.takeIf { it != record.draft }
                        insert(now.record.copy(baseRev = rev, baseBlob = blob, draft = draft))
                        cleanFiles()
                    }
                }
                return
            } catch (e: ApiException) {
                when (e.code) {
                    "conflict" -> locked {
                        val theirs = e.body["item"]
                        if (theirs != null) {
                            applyRemoteItem(json.decodeFromJsonElement(RemoteItem.serializer(), theirs))
                        } else {
                            // The server does not know this coupon (restored from an old backup?): upload it as new.
                            entries[id]?.let { insert(it.record.copy(baseRev = 0, baseBlob = null)) }
                        }
                    }
                    // Someone else attached a document in the same moment, and only one can be waiting.
                    "document_missing" -> {
                        documentMissing = true
                        sentDocument = null
                    }
                    "item_deleted" -> return locked { remove(id); cleanFiles() }
                    "forbidden" -> return // no longer in that group; the next pull cleans up
                    else -> throw e
                }
            }
        }
        throw IOException("Coupon keeps changing on the server")
    }

    private suspend fun uploadDeletion(api: ApiClient, id: String) {
        val record = locked {
            entries[id]?.record?.takeIf { r -> r.delete && r.deleteAfter?.let { entries[it] }?.let { it.record.baseRev == 0 } != true }
        } ?: return
        try {
            api.call("deleteItem") {
                put("vaultId", record.vaultId)
                put("id", id)
            }
        } catch (e: ApiException) {
            if (e.code != "forbidden") throw e // no longer in that group, so nothing left to delete
        }
        locked { remove(id); cleanFiles() }
    }

    private suspend fun download(record: ItemRecord, kind: FileKind, fileId: String, client: ApiClient? = null): ByteArray? = withContext(io) {
        val account = locked { account }
        if (client == null && (account.token == null || account.signedOut)) return@withContext null
        try {
            val data = (client ?: api(account)).call(kind.action, FileAnswer.serializer()) {
                put("id", record.id)
                put(kind.idField, fileId)
            }.data.unb64()
            // Never store something we could not show later.
            val key = locked { vaults[record.vaultId]?.key } ?: return@withContext null
            Crypto.decrypt(key, data, fileContext(kind, record.vaultId, record.id, fileId))
            locked { store.writeFile(fileId, data) }
            data
        } catch (e: ApiException) {
            if (client != null && e.code != "not_found") throw e else null
        } catch (_: GeneralSecurityException) {
            null
        } catch (e: IOException) {
            if (client != null) throw e else null
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** Runs account or sync work, one at a time, and notices when the session has ended. */
    private suspend fun <T> network(block: suspend () -> T): T = withContext(io) {
        syncLock.withLock {
            try {
                block()
            } catch (e: ApiException) {
                if (e.code == "signed_out") locked { saveAccount(account.copy(token = null, signedOut = true)) }
                throw e
            }
        }
    }

    private fun api(account: Account): ApiClient {
        val token = account.token ?: throw ApiException(403, "signed_out")
        return ApiClient(account.serverUrl!!, token)
    }

    private fun saveAccount(value: Account) {
        account = value
        store.putValue(KEY_ACCOUNT, deviceKey.wrap(json.encodeToString(Account.serializer(), value).toByteArray()).b64())
    }

    private fun saveVaults(records: List<VaultRecord>) {
        vaults = records.associate { it.id to openVault(it) }
        store.putValue(KEY_VAULTS, json.encodeToString(ListSerializer(VaultRecord.serializer()), records))
    }

    private fun openVault(record: VaultRecord): Vault {
        val key = Crypto.decrypt(account.accountKey.unb64(), record.wrappedKey.unb64(), "vault-key|${record.id}")
        val name = record.nameBlob?.let {
            try {
                decryptName(record.id, key, it)
            } catch (_: GeneralSecurityException) {
                "?"
            }
        }
        return Vault(record, key, name.orEmpty())
    }

    private fun wrapVaultKey(id: String, key: ByteArray) = Crypto.encrypt(account.accountKey.unb64(), key, "vault-key|$id").b64()
    private fun encryptName(id: String, key: ByteArray, name: String) = Crypto.encrypt(key, name.trim().toByteArray(), "vault-name|$id").b64()
    private fun decryptName(id: String, key: ByteArray, blob: String) = Crypto.decrypt(key, blob.unb64(), "vault-name|$id").decodeToString()

    private fun decode(record: ItemRecord): Entry? = try {
        val key = vaults.getValue(record.vaultId).key
        val base = record.baseBlob?.let { CouponData.decode(Crypto.decrypt(key, it.unb64(), itemContext(record.vaultId, record.id, record.baseRev))) }
        val draft = record.draft?.let {
            val bytes = Crypto.decrypt(key, it.unb64(), draftContext(record.vaultId, record.id))
            // Edited by version 1.0, which lost the document without the user knowing.
            val knowsDocuments = "document" in json.parseToJsonElement(bytes.decodeToString()).jsonObject
            CouponData.decode(bytes).let { data -> if (knowsDocuments) data else data.copy(document = base?.document) }
        }
        Entry(record, draft ?: base ?: throw GeneralSecurityException("Empty coupon"), base)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) { // valid encryption, but not a coupon we understand
        null
    } catch (_: NoSuchElementException) {
        null
    }

    private fun encryptDraft(vaultId: String, id: String, data: CouponData) =
        Crypto.encrypt(vaults.getValue(vaultId).key, data.encode(), draftContext(vaultId, id)).b64()


    // The revision is part of the context, so the server cannot present an old version as the latest.
    private fun itemContext(vaultId: String, id: String, rev: Int) = "item|$vaultId|$id|$rev"
    private fun draftContext(vaultId: String, id: String) = "draft|$vaultId|$id"
    private fun fileContext(kind: FileKind, vaultId: String, id: String, fileId: String) = "${kind.context}|$vaultId|$id|$fileId"

    private companion object {
        const val KEY_ACCOUNT = "account"
        const val KEY_VAULTS = "vaults"
        const val KEY_FOLDERS = "folders"
        const val KEY_TRUSTED = "trusted"
        const val KEY_RESET = "reset"
        val EMAIL = Regex("[a-z0-9_+][a-z0-9._+-]*@[a-z0-9-]+(\\.[a-z0-9-]+)+") // as in Api.php
        val trustedSerializer = MapSerializer(String.serializer(), String.serializer())
    }
}
