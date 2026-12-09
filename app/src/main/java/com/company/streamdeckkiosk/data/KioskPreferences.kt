package com.company.streamdeckkiosk.data

import android.content.Context

/**
 * 앱 전용 저장소에 키오스크 설정과 관리자 PIN을 보관한다.
 *
 * AI API Key는 설정 JSON에 넣지 않고 [SecretStore]로 프로필 id 별로 따로 암호화해 저장한다.
 */
class KioskPreferences(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secretStore = SecretStore(appContext)

    /** 그리드·슬롯·옵션·AI 설정. 저장할 때 항상 정규화한다. */
    var config: KioskConfig
        get() {
            val stored = KioskConfig.fromJson(prefs.getString(KEY_CONFIG, null))
            val ai = stored.ai.copy(
                profiles = stored.ai.profiles.map { profile ->
                    profile.copy(apiKey = secretStore.readApiKey(profile.id))
                }
            )
            return stored.copy(ai = ai)
        }
        set(value) {
            value.ai.profiles.forEach { profile ->
                secretStore.writeApiKey(profile.id, profile.apiKey)
            }
            secretStore.pruneKeys(value.ai.profiles.map { it.id })

            val sanitizedAi = value.ai.copy(
                profiles = value.ai.profiles.map { it.copy(apiKey = "") }
            )
            val sanitized = value.copy(ai = sanitizedAi)
            // 동기 커밋: 관리자 화면에서 바로 키오스크를 종료/재시작해도 저장이 유실되지 않는다.
            prefs.edit()
                .putString(KEY_CONFIG, sanitized.normalized().toJson().toString())
                .commit()
        }

    /** 관리자 PIN (초기값 261102, 관리자 설정에서 변경 가능). */
    var pin: String
        get() = prefs.getString(KEY_PIN, DEFAULT_PIN)?.takeIf { it.length == PIN_LENGTH } ?: DEFAULT_PIN
        set(value) {
            // PIN 은 다음 잠금 해제 때 반드시 남아 있어야 하므로 즉시 디스크에 쓴다.
            prefs.edit().putString(KEY_PIN, value).commit()
        }

    /**
     * 관리자가 '키오스크 일시 종료'를 눌러 잠금·정책을 모두 푼 상태.
     *
     * 반드시 동기 커밋한다. apply() 로 두면 디스크 반영 전에 액티비티가 재시작되면서
     * 예전 값(false)을 읽어 곧바로 다시 잠기는 버그가 생긴다.
     */
    var kioskSuspended: Boolean
        get() = prefs.getBoolean(KEY_SUSPENDED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SUSPENDED, value).commit()
        }

    /** 지정한 프로필의 API Key 삭제. */
    fun clearApiKey(profileId: String) {
        secretStore.clearApiKey(profileId)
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
