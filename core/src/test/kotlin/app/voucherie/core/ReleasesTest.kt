package app.voucherie.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest

class ReleasesTest {
    private val app = ByteArray(200_000) { (it * 7).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(app).joinToString("") { "%02x".format(it) }
    private var status = 200
    private var answer = ""
    private var served = app
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/latest") { it.sendResponseHeaders(status, 0); it.responseBody.use { out -> out.write(answer.toByteArray()) } }
        // Like GitHub, which keeps the files on another server
        createContext("/files/") { it.responseHeaders.add("Location", "/store"); it.sendResponseHeaders(302, -1); it.close() }
        createContext("/store") { it.sendResponseHeaders(200, 0); it.responseBody.use { out -> out.write(served) } }
        start()
    }
    private val address = "http://127.0.0.1:${server.address.port}"
    private val source = ReleaseSource("$address/latest", "$address/files/")
    private val folder = Files.createTempDirectory("voucherie").toFile()

    @After
    fun stop() {
        server.stop(0)
        folder.deleteRecursively()
    }

    private fun answer(tag: String = "v1.10", name: String = "voucherie-1.10.apk", state: String = "uploaded", url: String = "$address/files/v1.10/$name") {
        answer = """{"tag_name":"$tag","draft":false,"assets":[
            {"name":"voucherie-server-1.10.zip","state":"uploaded","size":5,"digest":null,"browser_download_url":"$address/files/x.zip"},
            {"name":"$name","state":"$state","size":${app.size},"digest":"sha256:$sha256","browser_download_url":"$url"}]}"""
    }

    @Test
    fun `versions are compared as numbers`() {
        fun newer(a: String, b: String) = Release(a, "", 1).isNewerThan(b)
        assertTrue(newer("1.10", "1.9"))
        assertTrue(newer("1.4.1", "1.4"))
        assertTrue(newer("2.0", "1.99.9"))
        assertFalse(newer("1.4", "1.4"))
        assertFalse(newer("1.4", "1.4.0"))
        assertFalse(newer("1.3", "1.4"))
    }

    @Test
    fun `the latest release is found and downloaded`() {
        answer()
        val release = source.latest()!!
        assertEquals(Release("1.10", "$address/files/v1.10/voucherie-1.10.apk", app.size.toLong(), sha256), release)
        assertEquals(release, Release.fromJson(release.toJson()))
        val file = File(folder, "app.apk")
        source.download(release, file)
        assertArrayEquals(app, file.readBytes())
    }

    @Test
    fun `releases that cannot be installed are ignored`() {
        answer(tag = "nightly"); assertNull(source.latest())
        answer(name = "other.apk"); assertNull(source.latest())
        answer(state = "starter"); assertNull(source.latest())
        answer(url = "https://example.com/voucherie-1.10.apk"); assertNull(source.latest())
        answer = """{"tag_name":"v1.10","assets":[]}"""; assertNull(source.latest())
        status = 404; assertNull(source.latest())
        status = 403; assertThrows(IOException::class.java) { source.latest() }
        status = 200; answer = "<html>"; assertThrows(IOException::class.java) { source.latest() }
    }

    @Test
    fun `damaged downloads are thrown away`() {
        answer()
        val release = source.latest()!!
        for (bad in listOf(app.copyOf(app.size - 1), app + 0, app.copyOf().also { it[100]++ })) {
            served = bad
            assertThrows(IOException::class.java) { source.download(release, File(folder, "app.apk")) }
            assertEquals(0, folder.list()!!.size)
        }
    }
}
