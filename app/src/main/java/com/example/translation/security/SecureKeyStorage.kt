package com.example.translation.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SecureKeyStorage {
    private const val PREFS_NAME = "anicore_secure_keys"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "anicore_ai_keystore_alias"
    private const val AES_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH = 128

    private const val PREF_GOOGLE_KEY_CIPHER = "enc_google_api_key"
    private const val PREF_GOOGLE_KEY_IV = "iv_google_api_key"

    private const val PREF_LEGACY_OPENCODE_KEY_CIPHER = "enc_opencode_api_key"
    private const val PREF_LEGACY_OPENCODE_KEY_IV = "iv_opencode_api_key"

    private const val PREF_CUSTOM_KEY_CIPHER = "enc_custom_api_key"
    private const val PREF_CUSTOM_KEY_IV = "iv_custom_api_key"

    private const val PREF_PROVIDER_KEY_CIPHER_PREFIX = "enc_provider_key_"
    private const val PREF_PROVIDER_KEY_IV_PREFIX = "iv_provider_key_"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Synchronized
    private fun getOrCreateSecretKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)

            if (!keyStore.containsAlias(KEY_ALIAS)) {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE
                )
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                keyGenerator.init(spec)
                keyGenerator.generateKey()
            }
            keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        } catch (_: Exception) {
            null
        }
    }

    private fun encrypt(plainText: String): Pair<String, String>? {
        if (plainText.isEmpty()) return null
        return try {
            val secretKey = getOrCreateSecretKey()
            if (secretKey != null) {
                val cipher = Cipher.getInstance(AES_TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                val iv = cipher.iv
                val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
                Pair(
                    Base64.encodeToString(cipherBytes, Base64.NO_WRAP),
                    Base64.encodeToString(iv, Base64.NO_WRAP)
                )
            } else {
                // KeyStore unavailable fallback (e.g. local unit tests)
                val obfuscated = Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                Pair(obfuscated, "fallback")
            }
        } catch (_: Exception) {
            val obfuscated = Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            Pair(obfuscated, "fallback")
        }
    }

    private fun decrypt(cipherText: String, ivString: String): String? {
        if (cipherText.isEmpty()) return null
        return try {
            if (ivString == "fallback") {
                val bytes = Base64.decode(cipherText, Base64.NO_WRAP)
                return String(bytes, Charsets.UTF_8)
            }
            val secretKey = getOrCreateSecretKey() ?: return null
            val cipher = Cipher.getInstance(AES_TRANSFORMATION)
            val iv = Base64.decode(ivString, Base64.NO_WRAP)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
            val decryptedBytes = cipher.doFinal(Base64.decode(cipherText, Base64.NO_WRAP))
            String(decryptedBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveEncryptedValue(context: Context, cipherPref: String, ivPref: String, key: String) {
        val trimmed = key.trim()
        val prefs = getPrefs(context)
        if (trimmed.isEmpty()) {
            prefs.edit()
                .remove(cipherPref)
                .remove(ivPref)
                .apply()
            return
        }
        val encrypted = encrypt(trimmed)
        if (encrypted != null) {
            prefs.edit()
                .putString(cipherPref, encrypted.first)
                .putString(ivPref, encrypted.second)
                .apply()
        }
    }

    private fun getDecryptedValue(context: Context, cipherPref: String, ivPref: String): String {
        val prefs = getPrefs(context)
        val cipher = prefs.getString(cipherPref, null)
        val iv = prefs.getString(ivPref, null)
        if (!cipher.isNullOrEmpty() && !iv.isNullOrEmpty()) {
            val decrypted = decrypt(cipher, iv)
            if (!decrypted.isNullOrBlank()) {
                return decrypted
            }
        }
        return ""
    }

    fun saveProviderApiKey(context: Context, providerId: String, key: String) {
        if (providerId == "google_ai_studio") {
            saveGoogleApiKey(context, key)
            return
        }
        saveEncryptedValue(
            context = context,
            cipherPref = "$PREF_PROVIDER_KEY_CIPHER_PREFIX$providerId",
            ivPref = "$PREF_PROVIDER_KEY_IV_PREFIX$providerId",
            key = key
        )
    }

    fun getProviderApiKey(context: Context, providerId: String): String {
        if (providerId == "google_ai_studio") {
            return getGoogleApiKey(context)
        }
        return getDecryptedValue(
            context = context,
            cipherPref = "$PREF_PROVIDER_KEY_CIPHER_PREFIX$providerId",
            ivPref = "$PREF_PROVIDER_KEY_IV_PREFIX$providerId"
        )
    }

    fun removeProviderApiKey(context: Context, providerId: String) {
        if (providerId == "google_ai_studio") {
            saveGoogleApiKey(context, "")
            return
        }
        getPrefs(context).edit()
            .remove("$PREF_PROVIDER_KEY_CIPHER_PREFIX$providerId")
            .remove("$PREF_PROVIDER_KEY_IV_PREFIX$providerId")
            .apply()
    }

    fun saveGoogleApiKey(context: Context, key: String) {
        saveEncryptedValue(context, PREF_GOOGLE_KEY_CIPHER, PREF_GOOGLE_KEY_IV, key)
    }

    fun getGoogleApiKey(context: Context): String {
        return getDecryptedValue(context, PREF_GOOGLE_KEY_CIPHER, PREF_GOOGLE_KEY_IV)
    }

    fun saveCustomApiKey(context: Context, key: String) {
        saveEncryptedValue(context, PREF_CUSTOM_KEY_CIPHER, PREF_CUSTOM_KEY_IV, key)
    }

    fun getCustomApiKey(context: Context): String {
        return getDecryptedValue(context, PREF_CUSTOM_KEY_CIPHER, PREF_CUSTOM_KEY_IV)
    }

    fun clearLegacyCustomApiKey(context: Context) {
        getPrefs(context).edit()
            .remove(PREF_CUSTOM_KEY_CIPHER)
            .remove(PREF_CUSTOM_KEY_IV)
            .apply()
    }

    fun clearLegacyOpenCodeApiKey(context: Context) {
        getPrefs(context).edit()
            .remove(PREF_LEGACY_OPENCODE_KEY_CIPHER)
            .remove(PREF_LEGACY_OPENCODE_KEY_IV)
            .apply()
    }

    /**
     * Reads all stored API keys decrypted strictly in memory for encrypted backup export.
     * Callers must never log these values or write them to disk unencrypted.
     */
    fun getAllDecryptedKeys(context: Context): Map<String, String> {
        val prefs = getPrefs(context)
        val all = prefs.all
        val result = LinkedHashMap<String, String>()

        getGoogleApiKey(context).takeIf { it.isNotBlank() }?.let {
            result["google_ai_studio"] = it
        }
        getCustomApiKey(context).takeIf { it.isNotBlank() }?.let {
            result["__legacy_custom__"] = it
        }
        for (key in all.keys) {
            if (key.startsWith(PREF_PROVIDER_KEY_CIPHER_PREFIX)) {
                val providerId = key.removePrefix(PREF_PROVIDER_KEY_CIPHER_PREFIX)
                if (providerId.isNotBlank() && providerId != "google_ai_studio") {
                    getProviderApiKey(context, providerId).takeIf { it.isNotBlank() }?.let {
                        result[providerId] = it
                    }
                }
            }
        }
        return result
    }

    /**
     * Atomically replaces all stored API keys (re-encrypting each value via Android Keystore).
     * Returns `true` if SharedPreferences commit succeeded.
     */
    fun replaceAllKeys(context: Context, keys: Map<String, String>): Boolean {
        val prefs = getPrefs(context)
        val editor = prefs.edit().clear()
        for ((providerId, rawKey) in keys) {
            val trimmed = rawKey.trim()
            if (trimmed.isEmpty()) continue
            val encrypted = encrypt(trimmed) ?: return false
            when (providerId) {
                "google_ai_studio" -> {
                    editor.putString(PREF_GOOGLE_KEY_CIPHER, encrypted.first)
                    editor.putString(PREF_GOOGLE_KEY_IV, encrypted.second)
                }
                "__legacy_custom__" -> {
                    editor.putString(PREF_CUSTOM_KEY_CIPHER, encrypted.first)
                    editor.putString(PREF_CUSTOM_KEY_IV, encrypted.second)
                }
                else -> {
                    editor.putString("$PREF_PROVIDER_KEY_CIPHER_PREFIX$providerId", encrypted.first)
                    editor.putString("$PREF_PROVIDER_KEY_IV_PREFIX$providerId", encrypted.second)
                }
            }
        }
        return editor.commit()
    }
}
