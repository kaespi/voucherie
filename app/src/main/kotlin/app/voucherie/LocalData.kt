package app.voucherie

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import app.voucherie.core.DeviceKey
import app.voucherie.core.ItemRecord
import app.voucherie.core.LocalStore
import app.voucherie.core.Release
import app.voucherie.core.ReminderSettings
import app.voucherie.core.SortBy
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.time.LocalTime
import java.util.Currency
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Local storage in the app's private folder. Everything sensitive arrives here already encrypted. */
class SqliteStore(context: Context) :
    SQLiteOpenHelper(context, File(context.noBackupFilesDir, "voucherie.db").path, null, 1), LocalStore {

    /** Images, and since version 1.1 also documents. */
    private val files = File(context.noBackupFilesDir, "images").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE items (id TEXT PRIMARY KEY, record TEXT NOT NULL)")
        db.execSQL("CREATE TABLE settings (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    /** For future versions: only add things or translate data, never drop a table. Android runs this in a transaction. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun loadItems(): List<ItemRecord> = readableDatabase.rawQuery("SELECT record FROM items", null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(json.decodeFromString(ItemRecord.serializer(), cursor.getString(0))) }
    }

    override fun putItem(item: ItemRecord) = replace("items", "id" to item.id, "record" to json.encodeToString(ItemRecord.serializer(), item))
    override fun removeItem(id: String) { writableDatabase.delete("items", "id = ?", arrayOf(id)) }

    override fun getValue(key: String): String? = readableDatabase.rawQuery("SELECT value FROM settings WHERE name = ?", arrayOf(key))
        .use { if (it.moveToFirst()) it.getString(0) else null }

    override fun putValue(key: String, value: String?) {
        if (value == null) writableDatabase.delete("settings", "name = ?", arrayOf(key)) else replace("settings", "name" to key, "value" to value)
    }

    private fun replace(table: String, vararg values: Pair<String, String>) {
        val row = ContentValues().apply { values.forEach { (k, v) -> put(k, v) } }
        writableDatabase.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
    }

    override fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    override fun readFile(fileId: String): ByteArray? = File(files, fileId).takeIf(File::exists)?.readBytes()

    override fun writeFile(fileId: String, encrypted: ByteArray) {
        // Write next to it and rename, so that a crash never leaves half a file under the real name.
        val temp = File(files, "$fileId.tmp")
        temp.outputStream().use {
            it.write(encrypted)
            it.fd.sync()
        }
        if (!temp.renameTo(File(files, fileId))) throw IOException("Cannot save file")
    }

    override fun deleteFile(fileId: String) { File(files, fileId).delete() }
    override fun fileIds(): Set<String> = files.list().orEmpty().filterNot { it.endsWith(".tmp") }.toSet()
}

/** An AES key that lives in the phone's secure hardware and cannot be exported from it. */
class KeystoreKey : DeviceKey {
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(ALIAS, null) as SecretKey? ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    override fun wrap(plain: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.ENCRYPT_MODE, key) // the key store insists on choosing the nonce itself
        iv + doFinal(plain)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        if (wrapped.size < NONCE_SIZE) throw GeneralSecurityException("Too short")
        return Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 0, NONCE_SIZE))
            doFinal(wrapped, NONCE_SIZE, wrapped.size - NONCE_SIZE)
        }
    }

    private companion object {
        /** Must never change: everything on the phone would become unreadable. */
        const val ALIAS = "voucherie-device-key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_SIZE = 12
    }
}

/** Preferences of this phone. Nothing in here is confidential. */
/** The names and meanings of the values must not change, or users lose their settings with an update. */
class Settings(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var reminders: ReminderSettings
        get() = ReminderSettings(
            enabled = prefs.getBoolean("reminders", true),
            daysBefore = prefs.getStringSet("daysBefore", null)?.mapNotNull(String::toIntOrNull)?.toSet() ?: ReminderSettings().daysBefore,
            time = LocalTime.ofSecondOfDay(prefs.getInt("reminderTime", ReminderSettings().time.toSecondOfDay()).toLong()),
        )
        set(value) = prefs.edit {
            putBoolean("reminders", value.enabled)
            putStringSet("daysBefore", value.daysBefore.map(Int::toString).toSet())
            putInt("reminderTime", value.time.toSecondOfDay())
        }

    var handledReminders: Set<String>
        get() = prefs.getStringSet("handledReminders", null)?.toSet().orEmpty()
        set(value) = prefs.edit { putStringSet("handledReminders", value) }

    var appLock: Boolean
        get() = prefs.getBoolean("appLock", true)
        set(value) = prefs.edit { putBoolean("appLock", value) }

    var sortBy: SortBy
        get() = SortBy.entries.find { it.name == prefs.getString("sortBy", null) } ?: SortBy.EXPIRY
        set(value) = prefs.edit { putString("sortBy", value.name) }

    var sortDescending: Boolean
        get() = prefs.getBoolean("sortDescending", false)
        set(value) = prefs.edit { putBoolean("sortDescending", value) }

    /** Only used up to Android 12, see [Language]. */
    var language: String?
        get() = prefs.getString("language", null)
        set(value) = prefs.edit { putString("language", value) }

    var compactList: Boolean
        get() = prefs.getBoolean("compactList", false)
        set(value) = prefs.edit { putBoolean("compactList", value) }

    /** The one used last, at first that of the country. */
    var currency: String
        get() = prefs.getString("currency", null)
            ?: runCatching { Currency.getInstance(Language.ofPhone(context)).currencyCode }.getOrDefault("CHF")
        set(value) = prefs.edit { putString("currency", value) }

    var askedForNotifications: Boolean
        get() = prefs.getBoolean("askedForNotifications", false)
        set(value) = prefs.edit { putBoolean("askedForNotifications", value) }

    var autoUpdate: Boolean
        get() = prefs.getBoolean("autoUpdate", true)
        set(value) = prefs.edit { putBoolean("autoUpdate", value) }

    var availableUpdate: Release?
        get() = prefs.getString("availableUpdate", null)?.let(Release::fromJson)
        set(value) = prefs.edit { putString("availableUpdate", value?.toJson()) }

    var notifiedUpdate: String?
        get() = prefs.getString("notifiedUpdate", null)
        set(value) = prefs.edit { putString("notifiedUpdate", value) }

    /** How large codes were last shown, 0..1. Whatever suited the last scanner probably suits the next one. */
    var codeSize: Float
        get() = prefs.getFloat("codeSize", 0.8f)
        set(value) = prefs.edit { putFloat("codeSize", value) }
}
