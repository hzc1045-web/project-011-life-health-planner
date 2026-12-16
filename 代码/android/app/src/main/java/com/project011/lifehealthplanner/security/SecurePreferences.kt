package com.project011.lifehealthplanner.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class CompanionCredentials(
    val serverUrl: String,
    val deviceId: String,
    val token: String,
)

class SecurePreferences(context: Context) {
    private val preferences = context.getSharedPreferences("secure_companion", Context.MODE_PRIVATE)
    private val alias = "life_health_companion_credentials"

    fun getOrCreateDeviceId(): String {
        preferences.getString("device_id", null)?.let { return it }
        val value = "android-${UUID.randomUUID()}"
        preferences.edit().putString("device_id", value).apply()
        return value
    }

    fun saveCompanion(serverUrl: String, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), SecureRandom())
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        preferences.edit()
            .putString("server_url", serverUrl.trimEnd('/'))
            .putString("token", encode(encrypted))
            .putString("token_iv", encode(cipher.iv))
            .apply()
    }

    fun credentials(): CompanionCredentials? {
        val server = preferences.getString("server_url", null) ?: return null
        val encrypted = preferences.getString("token", null) ?: return null
        val iv = preferences.getString("token_iv", null) ?: return null
        return try {
            val secretKey = getExistingKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, decode(iv)))
            val decrypted = cipher.doFinal(decode(encrypted))
            try {
                val token = decrypted.toString(Charsets.UTF_8)
                CompanionCredentials(server, getOrCreateDeviceId(), token)
            } finally {
                decrypted.fill(0)
            }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: ProviderException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    fun clearCompanion() {
        preferences.edit().remove("server_url").remove("token").remove("token_iv").apply()
    }

    private fun getExistingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey {
        getExistingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)

    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)
}
