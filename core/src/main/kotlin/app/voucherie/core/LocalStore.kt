package app.voucherie.core

import kotlinx.serialization.Serializable

/** What a phone keeps on disk. Coupon contents, images and documents are only ever handed over encrypted. */
interface LocalStore {
    fun loadItems(): List<ItemRecord>
    fun putItem(item: ItemRecord)
    fun removeItem(id: String)

    fun getValue(key: String): String?
    fun putValue(key: String, value: String?)

    /** All changes made in [block] are saved together or not at all. */
    fun <T> transaction(block: () -> T): T

    /** Images and documents. */
    fun readFile(fileId: String): ByteArray?
    fun writeFile(fileId: String, encrypted: ByteArray)
    fun deleteFile(fileId: String)
    fun fileIds(): Set<String>
}

/** Encrypts the account secrets for storage on this phone (Android Keystore in the app). */
interface DeviceKey {
    fun wrap(plain: ByteArray): ByteArray
    fun unwrap(wrapped: ByteArray): ByteArray
}

/**
 * One coupon in local storage.
 *
 * @property baseRev last revision known from the server, 0 if it was never uploaded
 * @property baseBlob encrypted contents of that revision
 * @property draft encrypted local contents that still have to be uploaded
 * @property delete the user deleted it; the server still has to be told
 * @property deleteAfter only tell the server once that other coupon is safely uploaded (used for moving)
 */
@Serializable
data class ItemRecord(
    val id: String,
    val vaultId: String,
    val baseRev: Int = 0,
    val baseBlob: String? = null,
    val draft: String? = null,
    val delete: Boolean = false,
    val deleteAfter: String? = null,
    val updatedBy: String? = null,
    val needsReview: Boolean = false,
)

@Serializable
internal data class VaultRecord(
    val id: String,
    val private: Boolean,
    val owned: Boolean,
    val wrappedKey: String,
    val nameBlob: String? = null,
    val seq: Long = 0,
    val members: List<Member> = emptyList(),
)

@Serializable
data class Member(val userId: Long, val username: String, val publicKey: String, val owner: Boolean = false, val pending: Boolean = false) {
    val safetyCode: String get() = Crypto.safetyCode(username, publicKey.unb64())
}

/**
 * The secrets of this installation. A fresh installation has only an account key and works offline;
 * username, server and token are added when the user registers or signs in.
 */
@Serializable
internal data class Account(
    val accountKey: String,
    val privateKey: String,
    val privateVaultId: String,
    val serverUrl: String? = null,
    val username: String? = null,
    val userId: Long = 0,
    val token: String? = null,
    val signedOut: Boolean = false,
) {
    val publicKey: ByteArray get() = Crypto.publicKeyOf(privateKey.unb64())
}
