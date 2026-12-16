package com.project011.lifehealthplanner.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class DatabaseKeyManager(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val alias = KEYSTORE_ALIAS

    @SuppressLint("ApplySharedPref")
    fun getOrCreatePassphrase(): ByteArray = synchronized(KEY_LOCK) {
        val encrypted = preferences.getString(KEY_ENCRYPTED, null)
        val iv = preferences.getString(KEY_IV, null)
        if (encrypted != null && iv != null) {
            return decryptExistingPassphrase(encrypted, iv)
        }

        val databaseFile = appContext.getDatabasePath(AppDatabase.DATABASE_NAME)
        if (databaseFile.exists() && databaseFile.length() > 0L) {
            throw DatabaseKeyUnavailableException(
                "检测到现有加密数据库，但本地 Keystore 包装密钥缺失，已原地保留原数据库",
            )
        }
        if (encrypted != null || iv != null) {
            throw DatabaseKeyUnavailableException(
                "本地数据库包装密钥记录不完整，已拒绝自动覆写以保护原数据库",
            )
        }

        val passphrase = ByteArray(PASSPHRASE_LENGTH_BYTES).also(SecureRandom()::nextBytes)
        var committed = false
        try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeyForNewDatabase())
            val ciphertext = cipher.doFinal(passphrase)
            val saved = preferences.edit()
                .putString(KEY_ENCRYPTED, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .commit()
            if (!saved) {
                throw DatabaseKeyUnavailableException(
                    "无法持久化本地数据库包装密钥，已中止初始化以避免数据无法解密",
                )
            }
            committed = true
            return passphrase
        } catch (error: DatabaseKeyUnavailableException) {
            throw error
        } catch (error: GeneralSecurityException) {
            throw DatabaseKeyUnavailableException("无法使用系统 Keystore 生成或保护数据库密钥", error)
        } catch (error: ProviderException) {
            throw DatabaseKeyUnavailableException("系统 Keystore 服务暂不可用，无法创建数据库密钥", error)
        } catch (error: IOException) {
            throw DatabaseKeyUnavailableException("无法加载系统 Keystore，暂时无法创建数据库密钥", error)
        } catch (error: IllegalArgumentException) {
            throw DatabaseKeyUnavailableException("数据库密钥编码参数异常，暂时无法创建数据库密钥", error)
        } finally {
            if (!committed) {
                passphrase.fill(0)
            }
        }
    }

    private fun decryptExistingPassphrase(encrypted: String, iv: String): ByteArray {
        try {
            val key = getExistingKey()
                ?: throw DatabaseKeyUnavailableException(
                    "系统 Keystore 中的数据库包装密钥缺失或已失效，已原地保留原数据库",
                )
            val ciphertext = Base64.decode(encrypted, Base64.NO_WRAP)
            val ivBytes = Base64.decode(iv, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, ivBytes))
            return cipher.doFinal(ciphertext)
        } catch (error: DatabaseKeyUnavailableException) {
            throw error
        } catch (error: GeneralSecurityException) {
            throw DatabaseKeyUnavailableException("无法通过系统 Keystore 解密数据库密钥，已原地保留原数据库", error)
        } catch (error: ProviderException) {
            throw DatabaseKeyUnavailableException("系统 Keystore 服务暂不可用，无法解密数据库密钥", error)
        } catch (error: IOException) {
            throw DatabaseKeyUnavailableException("无法加载系统 Keystore，无法解密数据库密钥", error)
        } catch (error: IllegalArgumentException) {
            throw DatabaseKeyUnavailableException("本地数据库密钥封装格式损坏，已原地保留原数据库", error)
        }
    }

    private fun getExistingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    private fun getOrCreateKeyForNewDatabase(): SecretKey {
        getExistingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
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

    companion object {
        private const val PREFS_NAME = "database_key"
        private const val KEYSTORE_ALIAS = "life_health_database_wrap_key"
        private const val KEY_ENCRYPTED = "encrypted"
        private const val KEY_IV = "iv"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val PASSPHRASE_LENGTH_BYTES = 32
        private val KEY_LOCK = Any()
    }
}
