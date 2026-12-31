package app.voucherie.core

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

/** The server answered with an error. [code] is one of the identifiers in server/lib/Api.php. */
class ApiException(val status: Int, val code: String, val body: JsonObject = JsonObject(emptyMap())) : IOException("$status $code")

class InvalidServerAddress : Exception("Not a valid https address")
class InvalidEmail : Exception("Not a valid e-mail address")

@Serializable internal data class PreloginAnswer(val salt: String, val kdf: String)
@Serializable internal data class RegisterAnswer(val userId: Long, val token: String, val mailSent: Boolean)
@Serializable internal data class LoginAnswer(
    val token: String, val userId: Long, val wrappedPrivateKey: String, val accountKeyPw: String,
    val username: String? = null, // up to version 1.2, nobody could sign in with anything else
)
@Serializable internal data class ResetAnswer(val username: String, val email: String, val accountKey: String, val wrappedPrivateKey: String)
@Serializable internal data class FileAnswer(val data: String)
@Serializable internal data class UserAnswer(val userId: Long, val username: String, val publicKey: String)

@Serializable
internal data class RemoteItem(
    val id: String,
    val vaultId: String,
    val rev: Int,
    val deleted: Boolean,
    val blob: String? = null,
    val imageId: String? = null,
    val updatedBy: String? = null,
)

@Serializable
internal data class RemoteVault(
    val id: String,
    val kind: String,
    val nameBlob: String? = null,
    val wrappedKey: String,
    val seq: Long,
    val owned: Boolean,
    val members: List<Member>,
)

@Serializable
internal data class RemoteInvite(val vaultId: String, val sealedKey: String, val nameBlob: String, val fromUsername: String, val fromPublicKey: String)

@Serializable
internal data class SyncAnswer(
    val vaults: List<RemoteVault>,
    val items: List<RemoteItem>,
    val invites: List<RemoteInvite>,
    val email: EmailStatus? = null,
)

/** Minimal JSON-over-HTTPS client for the Voucherie server. */
internal class ApiClient(private val baseUrl: String, private val token: String? = null) {

    fun call(action: String, body: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val connection = URL("$baseUrl/index.php?a=$action").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            // A redirect would turn the POST into a GET, or leak the token to another host.
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "Voucherie")
            connection.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag()) // for the e-mails
            token?.let { connection.setRequestProperty("X-Auth-Token", it) }
            val bytes = buildJsonObject(body).toString().toByteArray()
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }

            val status = connection.responseCode
            val text = (if (status < 400) connection.inputStream else connection.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            val answer = runCatching { json.parseToJsonElement(text) as JsonObject }.getOrNull()
            if (status == 200 && answer != null) return answer
            val code = (answer?.get("error") as? JsonPrimitive)?.content ?: "not_voucherie"
            throw ApiException(status, code, answer ?: JsonObject(emptyMap()))
        } finally {
            connection.disconnect()
        }
    }

    fun <T> call(action: String, answer: DeserializationStrategy<T>, body: JsonObjectBuilder.() -> Unit = {}): T =
        parse(call(action, body), answer)

    /** @param minVersion the "api" number that the server has to state */
    fun checkIsVoucherie(minVersion: Int = 0) {
        val info = call("info")
        if (info["name"]?.jsonPrimitive?.content != "voucherie") throw ApiException(200, "not_voucherie")
        if ((info["api"]?.jsonPrimitive?.intOrNull ?: 0) < minVersion) throw ApiException(200, "server_outdated")
    }

    companion object {
        /** From this version on, passwords are reset by e-mail. */
        const val WITH_EMAIL = 3

        fun <T> parse(body: JsonObject, type: DeserializationStrategy<T>): T = try {
            json.decodeFromJsonElement(type, body)
        } catch (e: IllegalArgumentException) {
            throw IOException("Unexpected answer from the server", e)
        }

        /** Only https is accepted, except for a server on this very machine (tests). */
        fun normalizeUrl(input: String): String {
            val text = input.trim().let { if ("://" in it) it else "https://$it" }
            val uri = runCatching { URI(text) }.getOrNull()
            val local = uri?.host == "127.0.0.1"
            if (uri?.host.isNullOrEmpty() || uri.userInfo != null || uri.query != null || uri.fragment != null ||
                !(uri.scheme.equals("https", ignoreCase = true) || (local && uri.scheme == "http"))
            ) {
                throw InvalidServerAddress()
            }
            return text.trimEnd('/').removeSuffix("/index.php").trimEnd('/')
        }
    }
}
