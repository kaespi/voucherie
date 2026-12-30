package app.voucherie.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A version of the app that can be downloaded. [sha256] protects against damaged downloads; Android itself checks who signed the app. */
@Serializable
data class Release(val version: String, val url: String, val size: Long, val sha256: String? = null) {
    fun isNewerThan(installed: String): Boolean {
        val (a, b) = listOf(version, installed).map { it.split('.').map { part -> part.toIntOrNull() ?: 0 } }
        for (i in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (difference != 0) return difference > 0
        }
        return false
    }

    fun toJson(): String = json.encodeToString(this)

    companion object {
        fun fromJson(text: String): Release? = runCatching { json.decodeFromString<Release>(text) }.getOrNull()
    }
}

/** Finds and downloads the app's releases on GitHub. Nothing about the user or the phone is sent. */
class ReleaseSource(
    private val latest: String = "https://api.github.com/repos/$REPOSITORY/releases/latest",
    private val files: String = "https://github.com/$REPOSITORY/releases/download/",
) {
    @Serializable private class Asset(
        val name: String, val state: String, val size: Long, val digest: String? = null,
        @SerialName("browser_download_url") val url: String,
    )
    @Serializable private class Answer(@SerialName("tag_name") val tag: String, val assets: List<Asset> = emptyList())

    /** @return null if there is no release, or none with an app: the files are added some minutes after a release is created on the website */
    fun latest(): Release? = open(latest) { connection ->
        if (connection.responseCode == 404) return null
        if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
        val answer = try {
            json.decodeFromString<Answer>(connection.inputStream.use { it.readBytes() }.decodeToString())
        } catch (e: IllegalArgumentException) {
            throw IOException("Unexpected answer from GitHub", e)
        }
        val version = VERSION.matchEntire(answer.tag)?.groupValues?.get(1) ?: return null
        val app = answer.assets.find { it.name == "voucherie-$version.apk" && it.state == "uploaded" } ?: return null
        if (!app.url.startsWith(files) || app.size !in 1..MAX_SIZE) return null
        Release(version, app.url, app.size, app.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase())
    }

    /** Afterwards [target] is either complete and undamaged, or does not exist. */
    fun download(release: Release, target: File) {
        val part = File(target.path + ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            open(release.url) { connection ->
                if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
                part.outputStream().use { output ->
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            if (size > release.size) throw IOException("Larger than announced")
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (size != release.size || (release.sha256 != null && release.sha256 != sha256)) throw IOException("Damaged download")
            if (!part.renameTo(target)) throw IOException("Cannot store the download")
        } finally {
            part.delete()
        }
    }

    private inline fun <T> open(url: String, block: (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "Voucherie") // GitHub demands one
            return block(connection)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val REPOSITORY = "kaespi/voucherie"
        private const val MAX_SIZE = 300L * 1024 * 1024
        private val VERSION = Regex("""v?(\d{1,6}(?:\.\d{1,6}){1,3})""")
    }
}
