package com.project011.lifehealthplanner.backup

import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {
    @Test
    fun encryptedBackupRoundTripsWithoutPlaintext() {
        val plaintext = "{\"health\":\"private-test-value\"}"
        val encryptPassword = "correct horse battery".toCharArray()
        val envelope = BackupCrypto.encrypt(plaintext, encryptPassword)
        assertWiped(encryptPassword)
        assertNotEquals(plaintext, envelope.ciphertext)

        val decryptPassword = "correct horse battery".toCharArray()
        assertEquals(plaintext, BackupCrypto.decrypt(envelope, decryptPassword))
        assertWiped(decryptPassword)
    }

    @Test
    fun shortPasswordIsRejectedAndWiped() {
        val shortPassword = "short1234".toCharArray()
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.encrypt("private", shortPassword)
        }
        assertWiped(shortPassword)
    }

    @Test
    fun tamperedBackupIsRejected() {
        val encryptPassword = "correct horse battery".toCharArray()
        val envelope = BackupCrypto.encrypt("private", encryptPassword)
        assertWiped(encryptPassword)

        val decryptPassword = "correct horse battery".toCharArray()
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(
                envelope.copy(ciphertext = envelope.ciphertext + "A"),
                decryptPassword,
            )
        }
        assertWiped(decryptPassword)
    }

    @Test
    fun wrongPasswordFailsAuthenticationAndWipesPassword() {
        val encryptPassword = "correct horse battery".toCharArray()
        val envelope = BackupCrypto.encrypt("private", encryptPassword)
        assertWiped(encryptPassword)

        val wrongPassword = "wrong horse battery!!".toCharArray()
        assertThrows(AEADBadTagException::class.java) {
            BackupCrypto.decrypt(envelope, wrongPassword)
        }
        assertWiped(wrongPassword)
    }

    @Test
    fun invalidSaltIsRejectedAndWipesPassword() {
        val envelope = BackupCrypto.encrypt("private", "correct horse battery".toCharArray())

        for (badSalt in listOf("!!!invalid-salt!!!", "")) {
            val password = "correct horse battery".toCharArray()
            assertThrows(IllegalArgumentException::class.java) {
                BackupCrypto.decrypt(envelope.copy(salt = badSalt), password)
            }
            assertWiped(password)
        }
    }

    @Test
    fun invalidNonceIsRejectedAndWipesPassword() {
        val envelope = BackupCrypto.encrypt("private", "correct horse battery".toCharArray())

        for (badNonce in listOf("!!!invalid-nonce!!!", "")) {
            val password = "correct horse battery".toCharArray()
            assertThrows(IllegalArgumentException::class.java) {
                BackupCrypto.decrypt(envelope.copy(nonce = badNonce), password)
            }
            assertWiped(password)
        }
    }

    @Test
    fun invalidBase64CiphertextWithMatchingSha256IsRejectedAndWipesPassword() {
        val envelope = BackupCrypto.encrypt("private", "correct horse battery".toCharArray())
        val malformedCiphertext = "!!!not-valid-base64!!!"
        val malformedEnvelope = envelope.copy(
            ciphertext = malformedCiphertext,
            sha256 = sha256(malformedCiphertext),
        )

        val password = "correct horse battery".toCharArray()
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(malformedEnvelope, password)
        }
        assertWiped(password)
    }

    private fun assertWiped(password: CharArray) {
        assertTrue(
            "Expected password array to be zeroed out",
            password.all { it == '\u0000' },
        )
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
