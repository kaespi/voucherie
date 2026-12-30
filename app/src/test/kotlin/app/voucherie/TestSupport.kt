package app.voucherie

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.work.Configuration
import app.voucherie.core.Crypto
import app.voucherie.core.DeviceKey
import app.voucherie.core.ScannedCode
import app.voucherie.core.TextLine
import java.io.File

/** The real app, except that the Android Keystore and ML Kit (missing in the test environment) are replaced. */
class TestApp : VoucherieApp(), Configuration.Provider {
    override val workManagerConfiguration = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        settings.appLock = false // Robolectric claims to have a fingerprint sensor; the lock has its own test
    }

    /** What "is" on the next picture. */
    var texts = listOf<TextLine>()
    var codes = listOf<ScannedCode>()

    override fun createPictureReader() = object : PictureReader {
        override suspend fun texts(picture: Bitmap) = texts
        override suspend fun codes(picture: Bitmap) = codes
    }

    override fun createDeviceKey() = object : DeviceKey {
        private val key = Crypto.newKey()
        override fun wrap(plain: ByteArray) = Crypto.encrypt(key, plain, "test")
        override fun unwrap(wrapped: ByteArray) = Crypto.decrypt(key, wrapped, "test")
    }
}

/** Saves what is on screen, dialogs and menus included, if the environment variable SCREENSHOT_DIR is set. */
fun ComposeTestRule.screenshot(name: String) {
    val dir = System.getenv("SCREENSHOT_DIR") ?: return
    waitForIdle()
    val views = onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }.distinct()
    runOnUiThread {
        val screen = views.first()
        val bitmap = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (view in views) {
            canvas.save()
            if (view !== screen) {
                val at = IntArray(2).also(view::getLocationOnScreen)
                canvas.translate(at[0].toFloat(), at[1].toFloat())
            }
            view.draw(canvas)
            canvas.restore()
        }
        File(dir, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
