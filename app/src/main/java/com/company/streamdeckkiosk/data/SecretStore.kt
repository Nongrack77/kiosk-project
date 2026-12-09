package com.company.streamdeckkiosk.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * AI API Key를 Android Keystore(AES/GCM)로 암호화해 보관한다.
 *
 * - 암호문만 SharedPreferences에 남고, 복호화 키는 Keystore 안에 있어 앱 데이터를
 *   복사해도 키를 그대로 읽을 수 없다.
 * - Keystore를 쓸 수 없는 예외적인 기기에서는 앱 전용 저장소에 평문으로 두고
 *   [isEncrypted] 로 구분한다(README 참고).
 */
class SecretStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val isEncrypted: Boolean
        get() = prefs.getString(KEY_API, null) != null && !prefs.getBoolean(KEY_PLAIN, false)

    fun readApiKey(): String {
        val stored = prefs.getString(KEY_API, null) ?: return ""
        if (prefs.getBoolean(KEY_PLAIN, false)) return stored
        return runCatching { decrypt(stored) }.getOrElse {
            Log.w(TAG, "API Key 복호화 실패", it)
            ""
        }
    }

    fun writeApiKey(value: String) {
        if (value.isBlank()) {
            prefs.edit().remove(KEY_API).remove(KEY_PLAIN).apply()
            return
        }
        val encrypted = runCatching { encrypt(value) }.getOrNull()
        if (encrypted != null) {
            prefs.edit().putString(KEY_API, encrypted).putBoolean(KEY_PLAIN, false).apply()
        } else {
            Log.w(TAG, "Keystore 암호화에 실패해 평문으로 저장합니다.")
            prefs.edit().putString(KEY_API, value).putBoolean(KEY_PLAIN, true).apply()
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))

        val combined = ByteArray(iv.size + body.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(body, 0, combined, iv.size, body.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, IV_LENGTH)
        val body = combined.copyOfRange(IV_LENGTH, combined.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    companion object {
        private const val TAG = "SecretStore"
        private const val PREFS_NAME = "streamdeck_kiosk_secrets"
        private const val KEY_API = "ai_api_key"
        private const val KEY_PLAIN = "ai_api_key_plain"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "streamdeck_kiosk_ai_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
    }
}
