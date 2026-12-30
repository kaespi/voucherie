package app.voucherie

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.voucherie.core.CodeFormat
import app.voucherie.core.Codes
import app.voucherie.core.CouponData
import app.voucherie.core.MAX_DOCUMENT_BYTES
import app.voucherie.core.ScannedCode
import app.voucherie.core.TextLine
import app.voucherie.ui.Grab
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.time.Duration
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.ShadowSystemClock

/** Uses the app like a person would. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w411dp-h891dp-420dpi")
class AppTest {
    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>()

    private val model by lazy { ViewModelProvider(ui.activity)[MainViewModel::class.java] }
    private val repository get() = ui.activity.voucherie.repository
    private val today = LocalDate.now()

    private fun waitFor(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitUntilDone() = ui.waitUntil(20_000) { ui.waitForIdle(); !model.busy }
    private fun tap(text: String) = ui.onNodeWithText(text).performClick()
    private fun tapIcon(label: String) = ui.onNodeWithContentDescription(label).performClick()

    private fun fillDialog(field: String, text: String, confirm: String, before: () -> Unit = {}) {
        ui.onNodeWithText(field).performTextInput(text)
        before()
        ui.onNode(hasText(confirm) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
    }

    private fun add(vararg coupons: CouponData) = runBlocking {
        repository.load()
        coupons.forEach { repository.save(null, repository.state.value.privateVaultId, it) }
    }

    private fun samples() = add(
        CouponData("Bäckerei Sonne", "Coffee and croissant for two", "18.50", "CHF", today.plusDays(2).toString(), "7612345678900", "EAN_13", folder = "Food"),
        CouponData("Corner Books", "Birthday present from Mum", "100.00", "CHF", today.plusDays(13).toString(), "GIFT-2291-AXQ7", "QR_CODE", folder = "Gifts"),
        CouponData("Moonlight Cinema", "2 tickets, any film", expires = today.plusDays(140).toString(), code = "MOON-44-81", folder = "Fun"),
        CouponData("Garden Centre", "10% off everything", expires = today.minusDays(4).toString()),
    )

    /** Makes the file that is downloaded look like version 9.0 of this app. */
    private fun releaseUpdate() {
        FakeGitHub.version = "9.0"
        val info = PackageInfo().apply { packageName = ui.activity.packageName; versionName = "9.0"; longVersionCode = 900 }
        val file = File(ui.activity.cacheDir, "update/voucherie-9.0.apk").path
        shadowOf(ui.activity.packageManager).setPackageArchiveInfo(file, info)
        @Suppress("DEPRECATION")
        val wifi = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(ui.activity.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(wifi)
    }

    private fun installInBackground(): Boolean {
        val updates = model.updates
        val done = CoroutineScope(Dispatchers.IO).async { updates.installInBackground() }
        ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); done.isCompleted }
        return runBlocking { done.await() }
    }

    @Test
    fun `updates are offered and can be switched off`() {
        FakeGitHub.version = "1.0"
        shadowOf(ui.activity.packageManager).setCanRequestPackageInstalls(false)
        tapIcon("More"); tap("Settings")
        ui.onNodeWithText("Check for updates").performScrollTo().performClick()
        waitUntilDone()
        waitFor("You have the latest version")

        releaseUpdate()
        ui.onNodeWithText("Check for updates").performScrollTo().performClick()
        waitFor("Voucherie 9.0 is available.")
        ui.onNodeWithText("Android asks you before every update", substring = true).assertExists()
        ui.onNodeWithText("Install").performScrollTo()
        ui.screenshot("21-update-settings")
        tap("Install updates automatically")
        assertFalse(ui.activity.voucherie.settings.autoUpdate)

        tapIcon("Back")
        waitFor("Voucherie 9.0 is available.")
        ui.screenshot("22-update-list")
        tap("Install")
        val installer = ui.activity.packageManager.packageInstaller
        ui.waitUntil(10_000) { ui.waitForIdle(); installer.mySessions.isNotEmpty() }
        waitUntilDone()

        // If it is no newer version of this app after all, nothing is installed.
        installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
        val file = File(ui.activity.cacheDir, "update/voucherie-9.0.apk")
        shadowOf(ui.activity.packageManager).setPackageArchiveInfo(file.path, PackageInfo().apply { packageName = "com.example.other"; longVersionCode = 900 })
        tap("Install")
        waitFor("The update could not be installed")
        assertFalse(file.exists())
        assertTrue(installer.mySessions.isEmpty())
    }

    @Test
    fun `an update does not close the app while it is in use`() {
        releaseUpdate()
        shadowOf(ui.activity.packageManager).setCanRequestPackageInstalls(true)
        val installer = ui.activity.packageManager.packageInstaller
        assertFalse(installInBackground())
        assertTrue(installer.mySessions.isEmpty())

        // Away for long, but a coupon is being entered
        tapIcon("Add coupon")
        ui.onNodeWithText("Store or place").performTextInput("Half typed")
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        assertFalse(installInBackground())
        assertTrue(installer.mySessions.isEmpty())

        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.runOnUiThread { model.back() }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse("just left", installInBackground())
        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        assertTrue(installInBackground())
        assertEquals(1, installer.mySessions.size)
    }

    @Test
    @Config(sdk = [30])
    fun `older phones are told once about an update`() {
        shadowOf(ui.activity.application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        releaseUpdate()
        val notifications = shadowOf(ui.activity.getSystemService(NotificationManager::class.java))
        assertTrue(installInBackground())
        val notification = notifications.allNotifications.single()
        assertEquals("Voucherie 9.0 is available.", notification.extras.getString("android.title"))
        ui.activity.getSystemService(NotificationManager::class.java).cancelAll()
        assertTrue(installInBackground())
        assertTrue(notifications.allNotifications.isEmpty())
    }

    @Test
    fun `without permission to install apps, the user is told about an update`() {
        shadowOf(ui.activity.packageManager).setCanRequestPackageInstalls(false)
        shadowOf(ui.activity.application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        releaseUpdate()
        assertTrue(installInBackground())
        assertTrue(ui.activity.packageManager.packageInstaller.mySessions.isEmpty())
        assertEquals(1, shadowOf(ui.activity.getSystemService(NotificationManager::class.java)).allNotifications.size)
    }

    @Test
    fun `enter a coupon, find it, redeem part of it, delete it`() {
        waitFor("No coupons yet")
        ui.screenshot("01-empty")
        tapIcon("Add coupon")
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("Store or place").performTextInput("Corner Books")
        ui.onNodeWithText("What is it for?").performTextInput("Birthday present")
        ui.onNodeWithText("Amount (optional)").performTextInput("abc")
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("abc").performTextReplacement("100")
        ui.onNodeWithText("Currency").performTextReplacement("CHF")
        ui.onNodeWithText("Code or password").performScrollTo().performTextInput("GIFT-2291")
        ui.onNodeWithText("Folder (optional)").performScrollTo().performTextInput("Gifts")
        ui.screenshot("02-edit")
        ui.onNodeWithText("Save").assertIsEnabled().performClick()
        waitFor("Redeem part of it")
        ui.onNodeWithText("CHF 100.00").assertIsDisplayed()
        ui.onNodeWithText("GIFT-2291").assertIsDisplayed()

        tap("Redeem part of it")
        fillDialog("Amount used", "30,5", "Save") { ui.onNodeWithText("Left: CHF 69.50").assertIsDisplayed() }
        waitFor("CHF 69.50")

        tapIcon("Back")
        waitFor("69.50")
        ui.onNodeWithText("Search coupons").performTextInput("gift-22")
        ui.onNodeWithText("Corner Books").assertIsDisplayed()
        tap("Names")
        waitFor("Nothing found")
        tapIcon("Clear")
        tap("Corner Books")
        ui.onNodeWithText("Redeemed – delete").performScrollTo().performClick()
        tap("Delete")
        waitFor("No coupons yet")
        assertTrue(repository.state.value.coupons.isEmpty())
    }

    @Test
    fun `list shows, filters and sorts coupons`() {
        samples()
        waitFor("Moonlight Cinema")
        ui.screenshot("03-list")
        ui.onNodeWithText("Last day today").assertDoesNotExist()
        tap("Food")
        ui.onNodeWithText("Moonlight Cinema").assertDoesNotExist()
        ui.onNodeWithText("Bäckerei Sonne").assertIsDisplayed()
        tap("All")
        tapIcon("Sort")
        ui.screenshot("04-sort")
        tap("Name")
        assertEquals("NAME", ui.activity.voucherie.settings.sortBy.name)
    }

    @Test
    fun `currencies and percent are offered, anything else can be typed`() {
        waitFor("No coupons yet")
        val usual = ui.activity.voucherie.settings.currency
        tapIcon("Add coupon")
        ui.onNodeWithText("Store or place").performTextInput("Shoe Shop")
        ui.onNodeWithText("Amount (optional)").performTextInput("12.5")
        ui.onNodeWithText("Currency").performClick()
        waitFor("Swiss Franc")
        ui.screenshot("05-currency")
        tap("Percent")
        ui.onNodeWithText("Whole number from 1 to 100").assertIsDisplayed()
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("12.5").performTextReplacement("20")
        ui.onNodeWithText("Save").assertIsEnabled().performClick()
        waitFor("20%")
        ui.onNodeWithText("20%").assertIsDisplayed()
        ui.onNodeWithText("Redeem part of it").assertDoesNotExist()
        assertEquals("a percentage is no usual currency", usual, ui.activity.voucherie.settings.currency)

        tapIcon("Edit")
        ui.onNodeWithText("20").assertIsDisplayed()
        ui.onNodeWithText("Currency").performTextReplacement("pln")
        ui.onNodeWithText("Save").performClick()
        waitFor("PLN 20.00")
        assertEquals("PLN", ui.activity.voucherie.settings.currency)
    }

    @Test
    fun `an unusual percentage from an older version can still be edited`() {
        add(CouponData("Shoe Shop", amount = "12.50", currency = "%"))
        waitFor("12.5%")
        tap("Shoe Shop")
        tapIcon("Edit")
        ui.onNodeWithText("What is it for?").performTextInput("Sale")
        ui.onNodeWithText("Save").assertIsEnabled().performClick()
        waitFor("Sale")
        assertEquals("12.50", repository.state.value.coupons.single().data.amount)
    }

    @Test
    fun `the compact list has one line per coupon`() {
        samples()
        add(
            CouponData("A shop with a really long name that does not fit", "x", "1234.50", "CHF", today.plusDays(300).toString()),
            CouponData("Shoe Shop", amount = "20.00", currency = "%", expires = today.toString()),
        )
        waitFor("Coffee and croissant for two")
        tapIcon("More")
        tap("Compact list")
        ui.onNodeWithText("Coffee and croissant for two").assertDoesNotExist()
        for (text in listOf("Bäckerei Sonne", "CHF 18.50", "2 days", "20%", "Today", "Expired", "CHF 1234.50")) ui.onNodeWithText(text).assertIsDisplayed()
        ui.screenshot("06-compact")
        assertTrue(ui.activity.voucherie.settings.compactList)
        tap("Shoe Shop")
        waitFor("Redeemed – delete")
        tapIcon("Back")
        tapIcon("More")
        tap("Compact list")
        waitFor("Coffee and croissant for two")
    }

    @Test
    @Config(qualifiers = "de-rCH-w411dp-h891dp-420dpi")
    fun `the app speaks the language of the phone`() {
        samples()
        waitFor("Gutscheine suchen")
        ui.onNodeWithText("Läuft in", substring = true).assertDoesNotExist()
        ui.screenshot("de-list")
        tap("Bäckerei Sonne")
        waitFor("Teil davon einlösen")
        ui.screenshot("de-detail")
        tapIcon("Bearbeiten")
        waitFor("Geschäft oder Ort")
        ui.screenshot("de-edit")
        tapIcon("Zurück")
        tapIcon("Zurück")
        tapIcon("Mehr")
        ui.screenshot("de-menu")
        tap("Einstellungen")
        waitFor("Wie das Telefon")
        ui.screenshot("de-settings")
    }

    @Test
    @Config(sdk = [30])
    fun `another language can be chosen, and what is being typed is kept`() {
        waitFor("No coupons yet")
        tapIcon("Add coupon")
        ui.onNodeWithText("Store or place").performTextInput("Corner Books")
        ui.runOnUiThread { Language.choose(ui.activity, "de") }
        waitFor("Geschäft oder Ort")
        ui.onNodeWithText("Corner Books").assertIsDisplayed()
        assertEquals("de", java.util.Locale.getDefault().language)
        assertEquals("Ablaufende Gutscheine", ui.activity.voucherie.localized().getString(R.string.channel_expiry))
        assertEquals("Ablaufende Gutscheine", ui.activity.getSystemService(NotificationManager::class.java).notificationChannels.single { it.name.startsWith("Abl") }.name)

        ui.runOnUiThread { Language.choose(ui.activity, null) }
        waitFor("Store or place")
        assertEquals("en", java.util.Locale.getDefault().language)

        tapIcon("Back")
        tap("Discard")
        tapIcon("More")
        tap("Settings")
        tap("Same as the phone")
        tap("Deutsch")
        waitFor("Einstellungen")
        ui.onNodeWithText("Deutsch").assertIsDisplayed()
    }

    @Test
    fun `code is shown at full brightness, afterwards brightness is normal again`() {
        samples()
        waitFor("Corner Books")
        tap("Corner Books")
        waitFor("Show at checkout")
        ui.screenshot("05-detail")
        val window = ui.activity.window
        assertNotEquals(1f, window.attributes.screenBrightness)
        tap("Show at checkout")
        waitFor("Size")
        ui.screenshot("06-code")
        assertEquals(1f, window.attributes.screenBrightness)
        assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        tapIcon("Back")
        waitFor("Show at checkout")
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, window.attributes.screenBrightness)
        assertTrue("screenshots must be blocked", window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test
    fun `a photographed bar code is cropped, cleaned and recognised`() {
        waitFor("No coupons yet")
        tapIcon("Add coupon")
        ui.onNodeWithText("Store or place").performTextInput("Bäckerei Sonne")
        val matrix = Codes.draw("7612345678900", CodeFormat.EAN_13)!!
        // A receipt on a dark table, with a shadow across it.
        val photo = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(1200 * 900) { i ->
            val x = i % 1200
            val y = i / 1200
            val paper = x in 150..1050 && y in 150..750
            val cell = (x - 315) / 6
            val black = y in 300..600 && x >= 315 && cell < matrix.width && matrix[cell, 0]
            val gray = ((if (!paper) 70 else if (black) 45 else 200) * (1.0 - 0.45 * x / 1200)).toInt()
            0xff000000.toInt() or gray * 0x10101
        }
        photo.setPixels(pixels, 0, 1200, 0, 0, 1200, 900)
        ui.runOnUiThread { model.form!!.rawPicture = photo }
        waitFor("Drag the frame")
        ui.screenshot("07-crop")
        tap("Black and white")
        Thread.sleep(500)
        ui.screenshot("08-crop-bw")
        ui.waitUntil(10_000) { runCatching { ui.onNodeWithText("Use picture").assertIsEnabled() }.isSuccess }
        tap("Use picture")
        waitFor("Code recognised")
        ui.onNodeWithText("7612345678900").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("EAN-13").assertExists()
        ui.screenshot("09-recognised")
        tap("Save")
        waitFor("Show at checkout")
        val id = repository.state.value.coupons.single().id
        assertTrue(runBlocking { repository.image(id) }!!.size > 1000)
        tap("Show at checkout")
        waitFor("Photo")
        tap("Photo")
        ui.waitForIdle()
        ui.screenshot("10-photo")
    }

    @Test
    fun `gallery can be opened and the camera permission is requested`() {
        tapIcon("Add coupon")
        ui.onNodeWithText("From gallery").performScrollTo().performClick()
        assertEquals("image/*", shadowOf(ui.activity).nextStartedActivityForResult.intent.type)
        tap("Take photo")
        waitFor("needs the camera")
        assertEquals(listOf(Manifest.permission.CAMERA), shadowOf(ui.activity).lastRequestedPermission.requestedPermissions.toList())
    }

    @Test
    fun `a chosen picture is still loaded if the app locks meanwhile`() {
        // Robolectric cannot open pictures this way, but the message shows as well that loading went on.
        tapIcon("Add coupon")
        ui.onNodeWithText("From gallery").performScrollTo().performClick()
        val request = shadowOf(ui.activity).nextStartedActivityForResult.intent
        ui.runOnUiThread {
            shadowOf(ui.activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(Uri.parse("file:///missing.jpg")))
            model.locked = true
        }
        waitFor("Voucherie is locked")
        ui.runOnUiThread { model.locked = false }
        waitFor("This picture cannot be opened")
    }

    private fun attach(name: String, type: String, content: ByteArray) {
        val button = if (model.form?.run { newDocument ?: document } == null) "Add PDF, picture or other file" else "Replace document"
        ui.onNodeWithText(button).performScrollTo().performClick()
        val request = shadowOf(ui.activity).nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
        files.contents["/$name"] = type to content
        ui.runOnUiThread { shadowOf(ui.activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(Uri.parse("content://files/$name"))) }
        waitUntilDone()
    }

    private val files = object : ContentProvider() {
        val contents = mutableMapOf<String, Pair<String, ByteArray>>()
        override fun onCreate() = true
        override fun getType(uri: Uri) = contents.getValue(uri.path!!).first
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = File.createTempFile("content", null).apply { writeBytes(contents.getValue(uri.path!!).second); deleteOnExit() }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    }.also {
        it.attachInfo(RuntimeEnvironment.getApplication(), ProviderInfo().apply { authority = "files"; exported = true })
        ShadowContentResolver.registerProviderInternal("files", it)
    }

    @Test
    fun `a document is attached, shown, replaced and removed`() {
        tapIcon("Add coupon")
        ui.onNodeWithText("Store or place").performTextInput("Hotel Post")
        // Its code is recognised, just as in a photo.
        val matrix = Codes.draw("HOTEL-77", CodeFormat.QR_CODE)!!
        val picture = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            for (y in 0 until 400) for (x in 0 until 400) if (matrix[x * matrix.width / 400, y * matrix.height / 400]) setPixel(x + 100, y + 100, android.graphics.Color.BLACK)
        }
        val png = java.io.ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        attach("voucher.png", "image/png", png)
        assertEquals("HOTEL-77", model.form!!.code)
        ui.onNodeWithText("voucher.png").performScrollTo()
        ui.screenshot("16-document-edit")
        tap("Save")
        waitFor("Show at checkout")
        ui.onNodeWithText("voucher.png").performScrollTo()
        ui.screenshot("17-document-detail")
        ui.onNodeWithText("voucher.png").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("voucher.png").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL, ui.activity.window.attributes.screenBrightness, 0f)
        ui.onNodeWithContentDescription("voucher.png").performTouchInput { pinch(center, center + Offset(-50f, 0f), center, center + Offset(150f, 0f)) }
        ui.screenshot("18-document")
        tapIcon("Back")

        // Something the app cannot show can be opened elsewhere, but only after a warning.
        tapIcon("Edit")
        attach("terms.docx", "application/msword", "Dear guest".toByteArray())
        assertEquals("a recognised code is not replaced", "HOTEL-77", model.form!!.code)
        tap("Save")
        waitFor("Show at checkout")
        ui.onNodeWithText("terms.docx").performScrollTo().performClick()
        waitFor("cannot show this file")
        shadowOf(ui.activity).clearNextStartedActivities()
        tapIcon("Open in another app")
        assertEquals(null, shadowOf(ui.activity).nextStartedActivity)
        tap("Open")
        val intent = shadowOf(ui.activity).nextStartedActivity
        assertEquals("application/msword", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        ui.activity.contentResolver.query(intent.data!!, null, null, null, null)!!.use {
            it.moveToFirst()
            assertEquals("terms.docx" to 10, it.getString(0) to it.getInt(1))
        }
        tapIcon("Back")

        tapIcon("Edit")
        attach("huge.pdf", "application/pdf", ByteArray(MAX_DOCUMENT_BYTES + 1))
        waitFor("This file is too large")
        ui.onNodeWithContentDescription("Remove document").performScrollTo().performClick()
        tap("Save")
        waitFor("Show at checkout")
        ui.onNodeWithText("terms.docx").assertDoesNotExist()
        assertEquals(null, repository.state.value.coupons.single().data.document)
    }

    @Test
    fun `the form is filled in from a picture, and what the user typed is kept`() {
        val app = RuntimeEnvironment.getApplication() as TestApp
        fun show(vararg texts: String, code: ScannedCode? = null) {
            app.texts = texts.mapIndexed { i, text -> TextLine(text, 50f, i * 60f, 400f, i * 60f + if (i == 0) 50 else 25) }
            app.codes = listOfNotNull(code)
            // As the camera screen does it, because Robolectric has neither a camera nor a gallery.
            ui.runOnUiThread { model.scanCoupon(Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)) }
            waitUntilDone()
        }
        val lastDay = today.plusDays(200)

        tapIcon("Add coupon")
        ui.screenshot("19-scan-offer")
        ui.onNodeWithText("What is it for?").performScrollTo().performTextInput("From Grandma")
        show("Hotel Post", "Brunch for two", "Valid until 2020-13-45", "Code: HP-77O1")
        waitFor("Please check everything")
        waitFor("character by character")
        assertEquals("Hotel Post" to null, model.form!!.run { title to expires })

        // The first picture was blurred, so what it gave is replaced, but not what was typed.
        show("Hotel Post Bern", "Brunch for two", "Valid until $lastDay", "EUR 80.00", code = ScannedCode("7612345678900", CodeFormat.EAN_13))
        ui.onNodeWithText("Hotel Post Bern").performScrollTo()
        ui.screenshot("20-scan-filled")
        model.form!!.run {
            assertEquals(listOf("Hotel Post Bern", "From Grandma", lastDay, "80.00", "EUR"), listOf(title, description, expires, amount, currency))
            assertEquals("7612345678900" to CodeFormat.EAN_13, code to codeFormat)
        }
        ui.onNodeWithText("Hotel Post Bern").performTextReplacement("Hotel Bern")
        ui.onNodeWithText("Folder (optional)").performScrollTo()
        tap("Save")
        waitFor("Show at checkout")
        val saved = repository.state.value.coupons.single()
        assertEquals("Hotel Bern" to lastDay.toString(), saved.data.title to saved.data.expires)
        assertTrue("the picture is kept", runBlocking { repository.image(saved.id) } != null)

        // Nothing readable: the form says so and stays as it is.
        tapIcon("Back")
        tapIcon("Add coupon")
        ui.onNodeWithText("Scan coupon").assertIsDisplayed() // the new form does not start where the last one was left
        show("")
        waitFor("Nothing could be read")
        ui.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun `leaving a half-filled form asks first`() {
        waitFor("No coupons yet")
        tapIcon("Add coupon")
        ui.onNodeWithText("Store or place").performTextInput("X")
        tapIcon("Back")
        waitFor("Discard changes?")
        tap("Cancel")
        ui.onNodeWithText("Store or place").assertIsDisplayed()
        tapIcon("Back")
        tap("Discard")
        waitFor("No coupons yet")
    }

    @Test
    fun `nothing is visible while the app is locked`() {
        samples()
        waitFor("Moonlight Cinema")
        ui.activity.voucherie.settings.appLock = true
        shadowOf(ui.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        ui.runOnUiThread { model.locked = true }
        waitFor("Voucherie is locked")
        ui.onNodeWithText("Moonlight Cinema").assertDoesNotExist()
        // Coming back after a short while does not ask again, after a longer one it does.
        ui.runOnUiThread { model.locked = false }
        for ((minutes, locked) in listOf(0L to false, 5L to true)) {
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(minutes))
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            assertEquals("after $minutes minutes", locked, model.locked)
        }
    }

    @Test
    fun `save button stays clear of navigation bar and keyboard`() {
        waitFor("No coupons yet")
        tapIcon("Add coupon")
        fun bottomOfSave() = ui.onNode(hasText("Save") and hasClickAction()).fetchSemanticsNode().boundsInWindow.bottom
        fun insets(keyboard: Int) = ui.runOnUiThread {
            val bars = Insets.of(0, 80, 0, 126)
            val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), bars)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard)).setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0).build()
            ViewCompat.dispatchApplyWindowInsets(ui.activity.window.decorView, insets)
        }
        val height = ui.activity.window.decorView.height
        for (keyboard in listOf(0, 900, 0)) {
            insets(keyboard)
            ui.waitForIdle()
            val limit = height - maxOf(126, keyboard)
            assertTrue("keyboard $keyboard: ${bottomOfSave()} should be just above $limit", bottomOfSave() in limit - 60f..limit.toFloat())
            assertTrue(ui.onNodeWithText("Add coupon").fetchSemanticsNode().boundsInWindow.top >= 80)
        }
    }

    @Test
    fun `reminders can be configured`() {
        waitFor("No coupons yet")
        tapIcon("More")
        tap("Settings")
        ui.screenshot("11-settings")
        tap("Add reminder")
        fillDialog("Days before expiration", "30", "Add")
        ui.onNodeWithText("2 weeks before").performClick()
        assertEquals(setOf(30, 2), ui.activity.voucherie.settings.reminders.daysBefore)
    }

    // ---- with a real server ----

    private var server: Process? = null
    private val dir: File by lazy { Files.createTempDirectory("voucherie-app-test").toFile() }

    private fun startServer(): String {
        val port = ServerSocket(0).use { it.localPort }
        val config = File(dir, "config.php")
        config.writeText("<?php return ['db_dsn' => 'sqlite:$dir/db.sqlite', 'registration_code' => 'family', 'allow_insecure_http' => true, " +
            "'url' => 'http://127.0.0.1:$port', 'mail_from' => 'voucherie@example.com', 'reset_key' => '${"k".repeat(32)}'];")
        File(dir, "sendmail").writeText("cat >> $dir/mails")
        server = ProcessBuilder("php", "-d", "sendmail_path=sh $dir/sendmail", "-S", "127.0.0.1:$port", "-t", System.getenv("VOUCHERIE_SERVER_DIR"))
            .apply { environment()["VOUCHERIE_CONFIG"] = config.path }.redirectErrorStream(true).redirectOutput(File(dir, "log")).start()
        repeat(100) {
            if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return "http://127.0.0.1:$port"
            Thread.sleep(50)
        }
        error("PHP server did not start")
    }

    @After
    fun stopServer() {
        server?.destroy()
        dir.deleteRecursively()
    }

    private fun createAccount(url: String) {
        tapIcon("More")
        tap("Groups")
        tap("Create account")
        ui.onNodeWithText("Server address").performTextInput(url)
        ui.onNodeWithText("Registration code").performTextInput("family")
        ui.onNodeWithText("E-mail address").performTextInput("Anna@example.com")
        ui.onNodeWithText("Password").performTextInput("too short")
        ui.screenshot("12-register")
        ui.onNode(hasText("Create account") and hasClickAction()).assertIsNotEnabled()
        ui.onNodeWithText("Password").performTextReplacement("correct horse battery")
        ui.onNode(hasText("Create account") and hasClickAction()).performScrollTo().performClick()
        waitFor("New group")
        waitUntilDone()
    }

    @Test
    fun `reset a forgotten password with the link from the e-mail`() {
        val url = startServer()
        createAccount(url)
        tapIcon("Back")
        waitFor("Please confirm your e-mail address")
        ui.screenshot("13-confirm")
        runBlocking {
            repository.save(null, repository.state.value.privateVaultId, CouponData("Kept"))
            assertTrue(repository.sync())
            repository.signOut()
        }
        ui.onNodeWithText("Kept").assertDoesNotExist()
        tapIcon("More")
        tap("Groups")
        tap("Sign in")
        tap("Forgot password")
        ui.onNodeWithText("Server address").performTextInput(url)
        ui.onNodeWithText("E-mail address").performTextInput("anna@example.com")
        tap("Send link")
        waitFor("If there is an account for anna@example.com")
        ui.screenshot("16-link-requested")
        ui.waitUntil(5000) { "page=reset#" in File(dir, "mails").readText() }
        val token = File(dir, "mails").readText().substringAfter("page=reset#").take(64)
        val link = Intent.parseUri("intent://reset/$token#Intent;scheme=voucherie;package=app.voucherie;end", Intent.URI_INTENT_SCHEME) // as in page.php
        assertNotNull(ui.activity.packageManager.resolveActivity(link.addCategory(Intent.CATEGORY_BROWSABLE), 0))
        ui.runOnUiThread { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(ui.activity, link) }
        waitFor("New password")
        ui.onNodeWithText("New password").performTextInput("new password 1")
        ui.screenshot("17-new-password")
        tap("Set password")
        waitFor("Kept")
        waitUntilDone()
        ui.onNodeWithText("Please confirm your e-mail address", substring = true).assertDoesNotExist()
        tapIcon("More")
        tap("Settings")
        ui.onNodeWithText("Links to reset your password go to anna@example.com.").performScrollTo()
        ui.screenshot("18-account")
        ui.onNodeWithText("Privacy policy").performScrollTo().performClick()
        assertEquals("https://github.com/kaespi/voucherie/blob/main/docs/privacy.md", shadowOf(ui.activity).nextStartedActivity.dataString)
    }

    @Test
    fun `create an account and share a coupon with a group`() {
        val url = startServer()
        samples()
        waitFor("Moonlight Cinema")
        createAccount(url)
        tap("New group")
        fillDialog("Name", "Family", "Create")
        waitFor("anna@example.com (you)")
        waitUntilDone()
        ui.screenshot("14-groups")
        tapIcon("Back")
        tap("Corner Books")
        tapIcon("Share with a group")
        tap("Family")
        waitFor("Shared with “Family”")
        ui.screenshot("15-shared")
        assertTrue(runBlocking { repository.sync() })
        assertTrue(repository.state.value.coupons.none { it.pending })
    }

    @Test
    fun `crop frame can be moved and resized but not turned inside out`() {
        val r = Rect(100f, 100f, 300f, 200f)
        assertEquals(Grab(left = true, top = true, right = false, bottom = false), Grab.at(Offset(105f, 95f), r, 20f))
        assertEquals(Grab(left = false, top = false, right = true, bottom = false), Grab.at(Offset(310f, 150f), r, 20f))
        assertEquals(Grab(left = true, top = true, right = true, bottom = true), Grab.at(Offset(200f, 150f), r, 20f))
        assertEquals(Grab.NONE, Grab.at(Offset(500f, 500f), r, 20f))
        val unit = Rect(0.2f, 0.2f, 0.8f, 0.8f)
        val left = Grab(left = true, top = false, right = false, bottom = false)
        assertEquals(0.7f, left.apply(unit, 5f, 0f, 0.1f, 0.1f).left, 0.001f)
        assertEquals(0f, left.apply(unit, -5f, 0f, 0.1f, 0.1f).left, 0.001f)
        val moved = Grab(left = true, top = true, right = true, bottom = true).apply(unit, 5f, 0.1f, 0.1f, 0.1f)
        assertArrayEquals(floatArrayOf(0.4f, 0.3f, 1f, 0.9f), floatArrayOf(moved.left, moved.top, moved.right, moved.bottom), 0.001f)
    }
}
