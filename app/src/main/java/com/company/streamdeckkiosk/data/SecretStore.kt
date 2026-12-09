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
 * - AI 프로필 id 별로 따로 저장한다(프로필마다 다른 API Key 사용 가능).
 * - 암호문만 SharedPreferences에 남고, 복호화 키는 Keystore 안에 있어 앱 데이터를
 *   복사해도 키를 그대로 읽을 수 없다.
 * - Keystore를 쓸 수 없는 예외적인 기기에서는 앱 전용 저장소에 평문으로 두고
 *   [isEncrypted] 로 구분한다(README 참고).
 * - 예전(단일 AI) 버전에서 저장한 키는 프로필 id 가 [LEGACY_ID] 일 때 그대로 읽어 온다.
 */
class SecretStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEncrypted(profileId: String = LEGACY_ID): Boolean {
        val key = keyName(profileId)
        val plainKey = plainName(profileId)
        return prefs.getString(key, null) != null && !prefs.getBoolean(plainKey, false)
    }

    fun readApiKey(profileId: String = LEGACY_ID): String {
        val primary = prefs.getString(keyName(profileId), null)
        val legacy = if (profileId == LEGACY_ID) prefs.getString(LEGACY_KEY_API, null) else null
        val stored = primary ?: legacy ?: return ""
        if (prefs.getBoolean(plainName(profileId), false)) return stored
        return runCatching { decrypt(stored) }.getOrElse {
            Log.w(TAG, "API Key 복호화 실패", it)
            ""
        }
    }

    fun writeApiKey(profileId: String, value: String) {
        val key = keyName(profileId)
        val plainKey = plainName(profileId)
        // 예전 단일 AI 키는 프로필 저장소로 옮기고 나면 지운다.
        if (profileId == LEGACY_ID) {
            prefs.edit().remove(LEGACY_KEY_API).remove(LEGACY_KEY_PLAIN).apply()
        }
        if (value.isBlank()) {
            prefs.edit().remove(key).remove(plainKey).apply()
            return
        }
        val encrypted = runCatching { encrypt(value) }.getOrNull()
        if (encrypted != null) {
            prefs.edit().putString(key, encrypted).putBoolean(plainKey, false).apply()
        } else {
            Log.w(TAG, "Keystore 암호화에 실패해 평문으로 저장합니다.")
            prefs.edit().putString(key, value).putBoolean(plainKey, true).apply()
        }
    }

    fun clearApiKey(profileId: String) = writeApiKey(profileId, "")

    /** 남아 있는 키 중 [keepIds] 에 없는 프로필의 키(삭제한 프로필)를 지운다. */
    fun pruneKeys(keepIds: Collection<String>) {
        val keep = keepIds.toSet() + LEGACY_ID
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith(KEY_PREFIX) || it.startsWith(PLAIN_PREFIX) }
            .map { key ->
                val id = if (key.startsWith(PLAIN_PREFIX)) {
                    key.removePrefix(PLAIN_PREFIX)
                } else {
                    key.removePrefix(KEY_PREFIX)
                }
                key to id
            }
            .filterNot { (_, id) -> id in keep }
            .forEach { (key, _) -> editor.remove(key) }
        editor.apply()
    }

    private fun keyName(profileId: String): String = KEY_PREFIX + profileId

    private fun plainName(profileId: String): String = PLAIN_PREFIX + profileId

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

        /** 예전 단일 AI 버전의 키 id. */
        const val LEGACY_ID = AiSettings.LEGACY_PROFILE_ID

        private const val KEY_PREFIX = "ai_api_key_"
        private const val PLAIN_PREFIX = "ai_api_key_plain_"
        private const val LEGACY_KEY_API = "ai_api_key"
        private const val LEGACY_KEY_PLAIN = "ai_api_key_plain"

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "streamdeck_kiosk_ai_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
    }
}
