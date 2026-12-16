package com.project011.lifehealthplanner.backup

import com.project011.lifehealthplanner.data.remote.BackupEnvelopeDto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object BackupCrypto {
    private const val ITERATIONS = 210_000
    private const val KEY_BITS = 256

    fun encrypt(plaintext: String, password: CharArray): BackupEnvelopeDto {
        var keyBytes: ByteArray? = null
        var key: SecretKeySpec? = null
        var plaintextBytes: ByteArray? = null
        var compressedBytes: ByteArray? = null
        try {
            require(password.size >= 10) { "恢复密码至少需要 10 个字符" }
            val salt = ByteArray(16).also(SecureRandom()::nextBytes)
            val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
            val derivedKeyBytes = deriveKeyBytes(password, salt).also { keyBytes = it }
            val aesKey = SecretKeySpec(derivedKeyBytes, "AES").also { key = it }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, nonce))
            val rawPlaintext = plaintext.toByteArray(Charsets.UTF_8).also { plaintextBytes = it }
            val gzipped = gzip(rawPlaintext).also { compressedBytes = it }
            val ciphertext = cipher.doFinal(gzipped)
            val encoded = encode(ciphertext)
            return BackupEnvelopeDto(
                createdAt = Instant.now().toString(),
                salt = encode(salt),
                nonce = encode(nonce),
                ciphertext = encoded,
                sha256 = sha256(encoded),
            )
        } finally {
            password.fill('\u0000')
            keyBytes?.fill(0)
            key?.let { runCatching { it.destroy() } }
            plaintextBytes?.fill(0)
            compressedBytes?.fill(0)
        }
    }

    fun decrypt(envelope: BackupEnvelopeDto, password: CharArray): String {
        var keyBytes: ByteArray? = null
        var key: SecretKeySpec? = null
        var decryptedBytes: ByteArray? = null
        var plaintextBytes: ByteArray? = null
        try {
            require(sha256(envelope.ciphertext) == envelope.sha256) { "备份完整性校验失败" }
            val salt = decode(envelope.salt)
            val nonce = decode(envelope.nonce)
            val ciphertext = decode(envelope.ciphertext)
            require(salt.isNotEmpty()) { "备份盐值无效" }
            require(nonce.isNotEmpty()) { "备份随机数无效" }
            val derivedKeyBytes = deriveKeyBytes(password, salt).also { keyBytes = it }
            val aesKey = SecretKeySpec(derivedKeyBytes, "AES").also { key = it }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(128, nonce))
            val decrypted: ByteArray = cipher.doFinal(ciphertext).also { decryptedBytes = it }
            val plain = gunzip(decrypted).also { plaintextBytes = it }
            return plain.toString(Charsets.UTF_8)
        } finally {
            password.fill('\u0000')
            keyBytes?.fill(0)
            key?.let { runCatching { it.destroy() } }
            decryptedBytes?.fill(0)
            plaintextBytes?.fill(0)
        }
    }

    private fun deriveKeyBytes(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        var secret: SecretKey? = null
        return try {
            val derivedSecret: SecretKey = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .also { secret = it }
            derivedSecret.encoded
        } finally {
            spec.clearPassword()
            secret?.let { runCatching { it.destroy() } }
        }
    }

    private fun gzip(input: ByteArray): ByteArray = ByteArrayOutputStream().use { output ->
        GZIPOutputStream(output).use { it.write(input) }
        output.toByteArray()
    }

    private fun gunzip(input: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(input)).use { it.readBytes() }

    private fun encode(value: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value)

    private fun decode(value: String): ByteArray = Base64.getUrlDecoder().decode(value)

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
