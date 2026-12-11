package com.example.sync.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts sensitive local SMS bodies, phone numbers, and contact names at rest using
 * AES-256-GCM backed by Android Keystore. Falls back safely to an app-private random
 * AES-256 key when AndroidKeyStore is unavailable (e.g., JVM Robolectric tests).
 *
 * Plaintext values are NEVER written to Logcat, crash reports, or notifications.
 */
class LocalCryptoHelper(context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "parental_safety_sync_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFIX_V1 = "v1:"
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val FALLBACK_PREFS = "parental_safety_crypto_fallback"
        private const val FALLBACK_KEY_ENTRY = "aes_fallback_k1"
    }

    private val appContext = context.applicationContext
    private val secureRandom = SecureRandom()

    @Volatile
    private var cachedKey: SecretKey? = null

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val key = try {
                loadOrCreateKeystoreKey()
            } catch (_: Exception) {
                loadOrCreateFallbackKey()
            }
            cachedKey = key
            return key
        }
    }

    private fun loadOrCreateKeystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER)
        keyStore.load(null)
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun loadOrCreateFallbackKey(): SecretKey {
        val prefs = appContext.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        val encoded = prefs.getString(FALLBACK_KEY_ENTRY, null)
        val keyBytes = if (!encoded.isNullOrBlank()) {
            Base64.decode(encoded, Base64.NO_WRAP)
        } else {
            ByteArray(32).also { bytes ->
                secureRandom.nextBytes(bytes)
                prefs.edit().putString(FALLBACK_KEY_ENTRY, Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
            }
        }
        return SecretKeySpec(keyBytes, "AES")
    }

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = getOrCreateKey()
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val ctB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            "$PREFIX_V1$ivB64:$ctB64"
        } catch (_: Exception) {
            // Secondary software fallback with explicit IV if keystore cipher fails mid-lifecycle
            val key = loadOrCreateFallbackKey()
            val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            val cipherBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val ctB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            "$PREFIX_V1$ivB64:$ctB64"
        }
    }

    fun decrypt(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX_V1)) return stored
        val payload = stored.removePrefix(PREFIX_V1)
        val sep = payload.indexOf(':')
        if (sep <= 0) return ""
        val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
        val cipherBytes = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, loadOrCreateFallbackKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            } catch (_: Exception) {
                ""
            }
        }
    }
}
