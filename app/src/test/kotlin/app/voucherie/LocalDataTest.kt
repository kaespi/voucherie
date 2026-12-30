package app.voucherie

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Looper
import app.voucherie.core.CouponData
import app.voucherie.core.Crypto
import app.voucherie.core.ItemRecord
import app.voucherie.core.ReminderSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
open class LocalDataTest {
    private val app = RuntimeEnvironment.getApplication() as TestApp

    @Test
    fun `store keeps data and rolls back failed transactions`() {
        val store = SqliteStore(app)
        val item = ItemRecord("a", "v", draft = "secret")
        store.putItem(item)
        store.putValue("k", "1")
        store.writeFile("i", byteArrayOf(1, 2))
        runCatching {
            store.transaction {
                store.removeItem("a")
                store.putValue("k", "2")
                error("crash")
            }
        }
        store.close()
        val again = SqliteStore(app)
        assertEquals(listOf(item), again.loadItems())
        assertEquals("1", again.getValue("k"))
        assertArrayEquals(byteArrayOf(1, 2), again.readFile("i"))
        assertEquals(setOf("i"), again.fileIds())
        again.deleteFile("i")
        assertNull(again.readFile("i"))
    }

    @Test
    fun `the database of version 1_4 can be opened`() {
        // Must never be changed: this is what users have on their phones.
        app.noBackupFilesDir.mkdirs()
        app.openOrCreateDatabase(java.io.File(app.noBackupFilesDir, "voucherie.db").path, 0, null).use { db ->
            db.execSQL("CREATE TABLE items(id TEXT PRIMARY KEY, record TEXT NOT NULL)")
            db.execSQL("CREATE TABLE settings(name TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("INSERT INTO items VALUES('a', '{\"id\":\"a\",\"vaultId\":\"v\",\"draft\":\"secret\"}')")
            db.execSQL("INSERT INTO settings VALUES('account', 'x')")
            db.version = 1
        }
        val store = SqliteStore(app)
        assertEquals(listOf(ItemRecord("a", "v", draft = "secret")), store.loadItems())
        assertEquals("x", store.getValue("account"))
    }

    @Test
    fun `the chosen language is kept when the phone gets a newer Android`() {
        val settings = Settings(app)
        settings.language = "de"
        Language.handOver(app)
        assertEquals("de", Language.chosen(app))
        assertEquals(if (android.os.Build.VERSION.SDK_INT >= 33) null else "de", settings.language)
    }

    @Test
    fun `no coupon text in any file of the app`() = runBlocking {
        val repository = app.repository
        repository.load()
        repository.createFolder("SECRET-folder")
        repository.save(null, repository.state.value.privateVaultId, CouponData("SECRET-title", "SECRET-text", code = "SECRET-code"), "SECRET-image".toByteArray())
        val files = app.dataDir.walk().filter { it.isFile }.toList()
        assertTrue(files.any { it.name == "voucherie.db" })
        files.forEach { assertFalse(it.path, "SECRET" in it.readText(Charsets.ISO_8859_1)) }
    }

    // ---- reminders ----

    private val zone = ZoneId.systemDefault()
    private val today: LocalDate = LocalDate.of(2027, 5, 3)
    private fun at(date: LocalDate, hour: Int) = ZonedDateTime.of(date, LocalTime.of(hour, 0), zone)
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    @Test
    fun `ML Kit has no way of sending statistics to Google`() {
        val everything = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        val parts = app.packageManager.getPackageInfo(app.packageName, everything).run { listOfNotNull(services, receivers, providers).flatMap { it.toList() } }.map { it.name }
        assertTrue(parts.any { "mlkit" in it })
        assertEquals(emptyList<String>(), parts.filter { "datatransport" in it })
    }

    @Test
    fun `posts a reminder once and hides details on the lock screen`() = runBlocking {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        app.repository.load()
        val vault = app.repository.state.value.privateVaultId
        app.repository.save(null, vault, CouponData("Bookshop", expires = today.plusDays(14).toString(), code = "TOPSECRET"))
        app.repository.save(null, vault, CouponData("Later", expires = today.plusDays(15).toString()))
        app.reminders.check(at(today, 8))
        assertEquals("not before the chosen time", 0, notifications.size)
        app.reminders.check(at(today, 9))
        app.reminders.check(at(today, 10))
        val posted = notifications.single()
        assertEquals("Bookshop", posted.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(posted.extras.getString(Notification.EXTRA_TEXT)!!.contains("14 days"))
        assertFalse(posted.extras.toString().contains("TOPSECRET"))
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertEquals("A coupon is about to expire", posted.publicVersion.extras.getString(Notification.EXTRA_TITLE))
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(app.repository.state.value.coupons.first { it.data.title == "Bookshop" }.id, intent.getStringExtra(MainActivity.EXTRA_COUPON))
        app.reminders.check(at(today.plusDays(1), 9))
        assertEquals(2, notifications.size)
    }

    @Test
    fun `sets the alarm for the chosen time, again after a restart, and not when disabled`() {
        val alarms = shadowOf(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
        app.settings.reminders = ReminderSettings(time = LocalTime.of(18, 30))
        app.reminders.scheduleNext(at(today, 12))
        assertEquals(at(today, 18).plusMinutes(30).toInstant().toEpochMilli(), alarms.scheduledAlarms.single().triggerAtMs)

        app.settings.reminders = ReminderSettings(enabled = false)
        app.reminders.scheduleNext()
        assertEquals(0, alarms.scheduledAlarms.size)

        app.settings.reminders = ReminderSettings()
        // Robolectric does not deliver broadcasts to receivers from the manifest, so check the entry and register it by hand.
        assertEquals(1, app.packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(app.packageName), 0).size)
        app.registerReceiver(ReminderReceiver(), IntentFilter(Intent.ACTION_BOOT_COMPLETED))
        app.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, alarms.scheduledAlarms.size)
    }

    @Test
    fun `settings are kept`() {
        val value = ReminderSettings(true, setOf(30, 7, 0), LocalTime.of(7, 45))
        app.settings.reminders = value
        assertEquals(value, Settings(app).reminders)
        assertEquals(setOf(14, 2), ReminderSettings().daysBefore)
        assertEquals(32, Crypto.newId().length)
    }
}

/** The same on the oldest supported Android. */
@Config(sdk = [26], application = TestApp::class)
class LocalDataOnAndroid8Test : LocalDataTest()
