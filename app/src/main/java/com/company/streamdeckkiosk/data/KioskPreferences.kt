package com.company.streamdeckkiosk.data

import android.content.Context

/**
 * 앱 전용 저장소에 키오스크 설정과 관리자 PIN을 보관한다.
 *
 * AI API Key는 설정 JSON에 넣지 않고 [SecretStore]로 따로 암호화해 저장한다.
 */
class KioskPreferences(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secretStore = SecretStore(appContext)

    /** 그리드·슬롯·옵션·AI 설정. 저장할 때 항상 정규화한다. */
    var config: KioskConfig
        get() {
            val stored = KioskConfig.fromJson(prefs.getString(KEY_CONFIG, null))
            return stored.copy(ai = stored.ai.copy(apiKey = secretStore.readApiKey()))
        }
        set(value) {
            secretStore.writeApiKey(value.ai.apiKey)
            val sanitized = value.copy(ai = value.ai.copy(apiKey = ""))
            prefs.edit()
                .putString(KEY_CONFIG, sanitized.normalized().toJson().toString())
                .apply()
        }

    /** 관리자 PIN (초기값 261102, 관리자 설정에서 변경 가능). */
    var pin: String
        get() = prefs.getString(KEY_PIN, DEFAULT_PIN)?.takeIf { it.length == PIN_LENGTH } ?: DEFAULT_PIN
        set(value) {
            prefs.edit().putString(KEY_PIN, value).apply()
        }

    /** 관리자가 '키오스크 일시 종료'를 눌러 잠금·정책을 모두 푼 상태. */
    var kioskSuspended: Boolean
        get() = prefs.getBoolean(KEY_SUSPENDED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SUSPENDED, value).apply()
        }

    /** 저장된 AI API Key 삭제. */
    fun clearApiKey() {
        secretStore.writeApiKey("")
    }

    fun matchesPin(input: String?): Boolean = input?.trim() == pin

    fun update(block: (KioskConfig) -> KioskConfig) {
        config = block(config)
    }

    companion object {
        const val DEFAULT_PIN = "261102"
        const val PIN_LENGTH = 6

        private const val PREFS_NAME = "streamdeck_kiosk_prefs"
        private const val KEY_CONFIG = "kiosk_config"
        private const val KEY_PIN = "admin_pin"
        private const val KEY_SUSPENDED = "kiosk_suspended"
    }
}
