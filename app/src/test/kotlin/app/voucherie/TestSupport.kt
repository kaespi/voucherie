package app.voucherie

import app.voucherie.core.ReleaseSource
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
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

    override fun createReleaseSource() = ReleaseSource("${FakeGitHub.address}/latest", "${FakeGitHub.address}/files/")

    override fun createDeviceKey() = object : DeviceKey {
        private val key = Crypto.newKey()
        override fun wrap(plain: ByteArray) = Crypto.encrypt(key, plain, "test")
        override fun unwrap(wrapped: ByteArray) = Crypto.decrypt(key, wrapped, "test")
    }
}

/** Offers a release like the API of GitHub does. */
object FakeGitHub {
    var version = "1.0"
    private val app = "not really an app".toByteArray()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val address = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) server.accept().use { socket ->
                val lines = socket.getInputStream().bufferedReader()
                val request = lines.readLine() ?: return@use
                while (!lines.readLine().isNullOrEmpty()) Unit // headers
                val answer = if ("/files/" in request) app else """{"tag_name":"v$version","assets":[{"name":"voucherie-$version.apk","state":"uploaded",
                    "size":${app.size},"browser_download_url":"$address/files/voucherie-$version.apk"}]}""".toByteArray()
                socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${answer.size}\r\n\r\n".toByteArray() + answer); flush() }
            }
        }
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
