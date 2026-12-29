package app.voucherie.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.GeneralSecurityException

class CryptoTest {
    private val key = Crypto.newKey()
    private val secret = "voucher 1234".toByteArray()

    @Test
    fun `encrypts and decrypts`() {
        val data = Crypto.encrypt(key, secret, "a")
        assertArrayEquals(secret, Crypto.decrypt(key, data, "a"))
        assertFalse("same input must not give same output", data.contentEquals(Crypto.encrypt(key, secret, "a")))
    }

    @Test
    fun `detects tampering, wrong key and wrong context`() {
        val data = Crypto.encrypt(key, secret, "a")
        for (i in data.indices) {
            val changed = data.copyOf().also { it[i] = (it[i] + 1).toByte() }
            assertThrows(GeneralSecurityException::class.java) { Crypto.decrypt(key, changed, "a") }
        }
        assertThrows(GeneralSecurityException::class.java) { Crypto.decrypt(Crypto.newKey(), data, "a") }
        assertThrows(GeneralSecurityException::class.java) { Crypto.decrypt(key, data, "b") }
        assertThrows(GeneralSecurityException::class.java) { Crypto.decrypt(key, ByteArray(3), "a") }
    }

    @Test
    fun `sealed key only opens for the recipient and only with the true sender`() {
        val anna = Crypto.newKey()
        val ben = Crypto.newKey()
        val eve = Crypto.newKey()
        val sealed = Crypto.seal(secret, anna, Crypto.publicKeyOf(ben), "invite")
        assertArrayEquals(secret, Crypto.openSealed(sealed, ben, Crypto.publicKeyOf(anna), "invite"))
        assertThrows(GeneralSecurityException::class.java) { Crypto.openSealed(sealed, eve, Crypto.publicKeyOf(anna), "invite") }
        assertThrows(GeneralSecurityException::class.java) { Crypto.openSealed(sealed, ben, Crypto.publicKeyOf(eve), "invite") }
        assertThrows(GeneralSecurityException::class.java) { Crypto.seal(secret, anna, ByteArray(32), "invite") }
    }

    @Test
    fun `public keys agree with the JDK's X25519`() = repeat(5) {
        val private = Crypto.newKey()
        val curve = java.security.spec.NamedParameterSpec.X25519
        val factory = java.security.KeyFactory.getInstance("X25519")
        val basePoint = java.security.spec.XECPublicKeySpec(curve, java.math.BigInteger.valueOf(9))
        val expected = javax.crypto.KeyAgreement.getInstance("X25519").run {
            init(factory.generatePrivate(java.security.spec.XECPrivateKeySpec(curve, private)))
            doPhase(factory.generatePublic(basePoint), true)
            generateSecret()
        }
        assertArrayEquals(expected, Crypto.publicKeyOf(private))
    }

    @Test
    fun `HKDF is the standard one`() {
        // Same value as Python: HMAC(HMAC(0*32, ikm), b"voucherie/v1/x" + b"\x01")
        val mac = { k: ByteArray, d: ByteArray ->
            javax.crypto.Mac.getInstance("HmacSHA256").run { init(javax.crypto.spec.SecretKeySpec(k, "HmacSHA256")); doFinal(d) }
        }
        assertArrayEquals(mac(mac(ByteArray(32), key), "voucherie/v1/x".toByteArray() + 1), Crypto.hkdf(key, "x"))
    }

    @Test
    fun `password keys are stable, distinct and unicode-safe`() {
        val salt = ByteArray(16) { it.toByte() }
        val a = PasswordKeys.fromPassword("Zürich-2026", salt, KdfParams.DEFAULT)
        val b = PasswordKeys.fromPassword("Zu\u0308rich-2026", salt, KdfParams.DEFAULT)
        assertArrayEquals(a.auth, b.auth)
        assertArrayEquals(a.wrap, b.wrap)
        assertFalse(a.auth.contentEquals(a.wrap))
        assertFalse(a.auth.contentEquals(PasswordKeys.fromPassword("Zurich-2026", salt, KdfParams.DEFAULT).auth))
    }

    @Test
    fun `refuses weak or absurd key derivation from the server`() {
        assertEquals(KdfParams.DEFAULT, KdfParams.parse(KdfParams.DEFAULT.toString()))
        for (bad in listOf("argon2id:1024:3:1", "argon2id:65536:1:1", "argon2id:99999999:3:1", "md5:65536:3:1", "argon2id:65536:3", "")) {
            assertThrows(bad, GeneralSecurityException::class.java) { KdfParams.parse(bad) }
        }
    }

    @Test
    fun `recovery code survives handwriting`() {
        val code = RecoveryCode.generate()
        assertEquals(39, code.length)
        val sloppy = code.lowercase().replace('-', ' ').replace('0', 'o').replace('1', 'l')
        assertArrayEquals(PasswordKeys.fromRecoveryCode(code).wrap, PasswordKeys.fromRecoveryCode(sloppy).wrap)
        assertThrows(InvalidRecoveryCode::class.java) { RecoveryCode.parse(code.dropLast(1)) }
    }

    @Test
    fun `safety code depends on name and key`() {
        val k = Crypto.publicKeyOf(key)
        assertEquals(35, Crypto.safetyCode("anna", k).length)
        assertNotEquals(Crypto.safetyCode("anna", k), Crypto.safetyCode("anne", k))
        assertNotEquals(Crypto.safetyCode("anna", k), Crypto.safetyCode("anna", Crypto.newKey()))
    }
}
