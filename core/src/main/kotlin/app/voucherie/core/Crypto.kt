package app.voucherie.core

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The cryptographic building blocks. See docs/SECURITY.md for how they fit together.
 *
 * Every ciphertext is bound to its purpose and place ("context", used as AES-GCM associated data),
 * so the server cannot swap one encrypted value for another.
 */
object Crypto {
    const val KEY_SIZE = 32
    private const val VERSION: Byte = 1
    private const val NONCE_SIZE = 12
    private val random = SecureRandom()

    fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    fun newKey() = randomBytes(KEY_SIZE)
    fun newId(): String = randomBytes(16).joinToString("") { "%02x".format(it) }

    fun encrypt(key: ByteArray, plain: ByteArray, context: String): ByteArray {
        val nonce = randomBytes(NONCE_SIZE)
        return byteArrayOf(VERSION) + nonce + gcm(Cipher.ENCRYPT_MODE, key, nonce, context).doFinal(plain)
    }

    /** @throws GeneralSecurityException if the data was tampered with, or the key or context is wrong */
    fun decrypt(key: ByteArray, data: ByteArray, context: String): ByteArray {
        if (data.size < 1 + NONCE_SIZE + 16 || data[0] != VERSION) throw GeneralSecurityException("Unknown ciphertext format")
        val nonce = data.copyOfRange(1, 1 + NONCE_SIZE)
        return gcm(Cipher.DECRYPT_MODE, key, nonce, context).doFinal(data, 1 + NONCE_SIZE, data.size - 1 - NONCE_SIZE)
    }

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, context: String): Cipher {
        require(key.size == KEY_SIZE)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD("voucherie/v1/$context".toByteArray())
        }
    }

    fun hkdf(secret: ByteArray, info: String, salt: ByteArray? = null) = ByteArray(KEY_SIZE).also {
        HKDFBytesGenerator(SHA256Digest()).run {
            init(HKDFParameters(secret, salt, "voucherie/v1/$info".toByteArray()))
            generateBytes(it, 0, it.size)
        }
    }

    // ---- X25519: handing a group key to another person ------------------------------------

    fun publicKeyOf(privateKey: ByteArray): ByteArray = X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded

    /**
     * Encrypts [secret] so that only the owner of [recipientPublic] can read it, and so that they
     * can tell it really came from the owner of [senderPrivate].
     */
    fun seal(secret: ByteArray, senderPrivate: ByteArray, recipientPublic: ByteArray, context: String): ByteArray {
        val ephemeral = randomBytes(KEY_SIZE)
        val ephemeralPublic = publicKeyOf(ephemeral)
        val shared = agree(ephemeral, recipientPublic) + agree(senderPrivate, recipientPublic)
        val key = sealKey(shared, ephemeralPublic, publicKeyOf(senderPrivate), recipientPublic)
        return ephemeralPublic + encrypt(key, secret, context)
    }

    fun openSealed(sealed: ByteArray, recipientPrivate: ByteArray, senderPublic: ByteArray, context: String): ByteArray {
        if (sealed.size <= KEY_SIZE) throw GeneralSecurityException("Sealed box too short")
        val ephemeralPublic = sealed.copyOf(KEY_SIZE)
        val shared = agree(recipientPrivate, ephemeralPublic) + agree(recipientPrivate, senderPublic)
        val key = sealKey(shared, ephemeralPublic, senderPublic, publicKeyOf(recipientPrivate))
        return decrypt(key, sealed.copyOfRange(KEY_SIZE, sealed.size), context)
    }

    private fun sealKey(shared: ByteArray, ephemeral: ByteArray, sender: ByteArray, recipient: ByteArray) =
        hkdf(shared, "seal", salt = ephemeral + sender + recipient)

    private fun agree(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        if (publicKey.size != KEY_SIZE) throw GeneralSecurityException("Bad public key")
        val out = ByteArray(KEY_SIZE)
        try {
            X25519PrivateKeyParameters(privateKey, 0).generateSecret(X25519PublicKeyParameters(publicKey, 0), out, 0)
        } catch (e: IllegalStateException) { // all-zero result from a malicious key
            throw GeneralSecurityException("Bad public key", e)
        }
        return out
    }

    /** 30 digits two people can compare to be sure the server did not swap a key. */
    fun safetyCode(username: String, publicKey: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest("voucherie/v1/safety|$username|".toByteArray() + publicKey)
        return (0 until 6).joinToString(" ") { group ->
            val number = (0 until 5).fold(0L) { acc, i -> (acc shl 8) or (hash[group * 5 + i].toLong() and 0xff) }
            "%05d".format(number % 100_000)
        }
    }
}

/** How a password is turned into keys. Stored as "argon2id:memoryKiB:iterations:parallelism". */
data class KdfParams(val memoryKib: Int, val iterations: Int, val parallelism: Int) {
    override fun toString() = "argon2id:$memoryKib:$iterations:$parallelism"

    companion object {
        val DEFAULT = KdfParams(memoryKib = 65536, iterations = 3, parallelism = 1)

        /** Refuses anything weaker than our default, so a hacked server cannot talk the app into a crackable hash. */
        fun parse(text: String): KdfParams {
            val parts = text.split(":")
            val numbers = parts.drop(1).mapNotNull(String::toIntOrNull)
            if (parts.first() != "argon2id" || numbers.size != 3 || parts.size != 4) throw GeneralSecurityException("Unknown key derivation")
            val params = KdfParams(numbers[0], numbers[1], numbers[2])
            if (params.memoryKib !in DEFAULT.memoryKib..262_144 || params.iterations !in DEFAULT.iterations..10 || params.parallelism !in 1..4) {
                throw GeneralSecurityException("Unacceptable key derivation parameters")
            }
            return params
        }
    }
}

/** [auth] proves the password to the server; [wrap] encrypts the account key and never leaves the phone. */
class PasswordKeys private constructor(val auth: ByteArray, val wrap: ByteArray) {
    companion object {
        fun fromPassword(password: String, salt: ByteArray, params: KdfParams): PasswordKeys {
            if (salt.size < 16) throw GeneralSecurityException("Salt too short")
            val normalized = Normalizer.normalize(password, Normalizer.Form.NFKC).toByteArray()
            val master = ByteArray(Crypto.KEY_SIZE)
            Argon2BytesGenerator().run {
                init(
                    Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                        .withMemoryAsKB(params.memoryKib).withIterations(params.iterations).withParallelism(params.parallelism)
                        .withSalt(salt).build(),
                )
                generateBytes(normalized, master)
            }
            return PasswordKeys(Crypto.hkdf(master, "password-auth"), Crypto.hkdf(master, "password-wrap"))
        }

        /** The recovery code is random and long, so it needs no slow hashing. */
        fun fromRecoveryCode(code: String): PasswordKeys {
            val secret = RecoveryCode.parse(code)
            return PasswordKeys(Crypto.hkdf(secret, "recovery-auth"), Crypto.hkdf(secret, "recovery-wrap"))
        }
    }
}

/** 160 random bits written as 32 easily readable characters (no I, L, O, U). */
object RecoveryCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val LENGTH = 32

    fun generate(): String = Crypto.randomBytes(LENGTH)
        .map { ALPHABET[it.toInt() and 31] }.joinToString("").chunked(4).joinToString("-")

    fun parse(code: String): ByteArray {
        val clean = code.uppercase().filterNot { it == '-' || it.isWhitespace() }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        if (clean.length != LENGTH || clean.any { it !in ALPHABET }) throw InvalidRecoveryCode()
        return clean.toByteArray()
    }
}

class InvalidRecoveryCode : Exception("Not a valid recovery code")

fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)
fun String.unb64(): ByteArray = try {
    Base64.getDecoder().decode(this)
} catch (e: IllegalArgumentException) {
    throw GeneralSecurityException("Bad base64", e)
}
