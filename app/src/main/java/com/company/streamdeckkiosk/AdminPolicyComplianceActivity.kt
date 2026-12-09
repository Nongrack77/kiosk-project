package com.company.streamdeckkiosk

import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.company.streamdeckkiosk.data.AiSettings
import com.company.streamdeckkiosk.data.KioskConfig
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.data.SecretStore
import com.company.streamdeckkiosk.install.SilentApkInstaller
import com.company.streamdeckkiosk.policy.KioskPolicyManager

/**
 * Android 12(API 31)+ QR 프로비저닝 진입점 2단계.
 *
 * 이 앱이 Device Owner가 된 뒤 시스템이 이 액티비티를 실행한다.
 * 여기서 키오스크 정책(잠금 태스크·상단바 차단·계정 고정 등)을 적용하고
 * 곧바로 스트림덱 화면으로 넘어간다.
 *
 * QR의 `android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE`에 아래 값이 있으면 함께 처리한다.
 * - `claude_api_key` / `openai_api_key` / `gemini_api_key`: SecretStore에 암호화 저장
 *   (Key는 QR에서만 전달되고 앱 소스·APK에는 들어가지 않는다)
 * - `extra_apk_urls`: 회사 앱 APK 주소를 내려받아 무인 설치([SilentApkInstaller])
 */
class AdminPolicyComplianceActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_policy_compliance)

        val policyManager = KioskPolicyManager(this)
        val preferences = KioskPreferences(this)
        val extras = readAdminExtras()

        // 관리자 번들로 받은 AI API Key를 가장 먼저 저장한다(이후 설정 저장 시 유지된다).
        applyProvisionedApiKeys(extras)

        // 알림·업데이트 설정도 정책 적용 전에 저장한다.
        val provisionedConfig = applyProvisionedOptions(extras, preferences)

        if (policyManager.isDeviceOwner) {
            Log.i(TAG, "Device Owner 확인. 초기 정책을 적용합니다.")
            policyManager.applyPolicies(provisionedConfig)
            preferences.kioskSuspended = false
        } else {
            Log.w(TAG, "Device Owner가 아닙니다. QR 프로비저닝 방식으로 다시 설치해야 합니다.")
        }

        // QR 번들에 회사 앱 주소가 있으면 백그라운드로 무인 설치를 시작한다.
        startProvisionedAppInstall(extras)

        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    /**
     * QR 프로비저닝 번들의 API Key를 프로필별 SecretStore에 암호화 저장한다.
     *
     * 프로비저닝 시점에는 기본 프로필(OpenAI·Gemini·Claude)이 그대로 있으므로,
     * 프로바이더가 일치하는 첫 프로필 id 로 저장한다. 값은 로그에 남기지 않는다.
     */
    private fun applyProvisionedApiKeys(extras: Map<String, String>?) {
        if (extras.isNullOrEmpty()) return

        val secretStore = SecretStore(this)
        val profiles = KioskPreferences(this).config.ai.profiles

        var stored = 0
        ADMIN_KEY_FIELDS.forEach { (extraKey, provider) ->
            val value = extras[extraKey]?.trim().orEmpty()
            if (value.isBlank()) return@forEach

            val profile = profiles.firstOrNull { it.provider == provider }
            if (profile == null) {
                Log.w(TAG, "프로바이더 $provider 프로필이 없어 $extraKey 를 저장하지 못했습니다.")
                return@forEach
            }
            secretStore.writeApiKey(profile.id, value)
            stored++
        }

        if (stored > 0) {
            Log.i(TAG, "QR 프로비저닝 번들에서 AI API Key ${stored}개를 암호화 저장했습니다.")
        }
    }

    /**
     * QR 관리자 번들의 알림·업데이트 설정(`device_label`, `smtp_*`, `dlp_alert_enabled`,
     * `update_check_url`)을 기기 설정에 저장한다.
     *
     * 값이 비어 있는 항목은 기존 설정을 그대로 둔다(QR 에 일부만 넣었을 때 덮어쓰지 않음).
     * 저장한 설정을 돌려주어 이어지는 정책 적용에 바로 쓰게 한다.
     */
    private fun applyProvisionedOptions(
        extras: Map<String, String>?,
        preferences: KioskPreferences,
    ): KioskConfig {
        val config = preferences.config
        if (extras.isNullOrEmpty()) return config

        var options = config.options
        var changed = false

        fun value(key: String): String = extras[key]?.trim().orEmpty()

        fun applyValue(key: String, block: (String) -> Unit) {
            val raw = value(key)
            if (raw.isNotEmpty()) {
                block(raw)
                changed = true
            }
        }

        applyValue("device_label") { options = options.copy(deviceLabel = it) }
        applyValue("smtp_host") { options = options.copy(smtpHost = it) }
        applyValue("smtp_port") { raw ->
            raw.toIntOrNull()?.takeIf { it in 1..65535 }?.let { options = options.copy(smtpPort = it) }
        }
        applyValue("smtp_from") { options = options.copy(smtpFrom = it) }
        applyValue("smtp_to") { options = options.copy(smtpTo = it) }
        applyValue("dlp_alert_enabled") { raw ->
            parseBooleanOrNull(raw)?.let { options = options.copy(dlpAlertEnabled = it) }
        }
        applyValue("update_check_url") { options = options.copy(updateCheckUrl = it) }

        if (!changed) return config

        val updated = config.copy(options = options).normalized()
        preferences.config = updated
        Log.i(TAG, "QR 관리자 번들에서 알림·업데이트 설정을 적용했습니다.")
        return updated
    }

    /** `true/false/1/0/yes/no` 를 Boolean 으로. 그 외는 null. */
    private fun parseBooleanOrNull(raw: String): Boolean? = when (raw.lowercase()) {
        "true", "1", "yes", "y", "on" -> true
        "false", "0", "no", "n", "off" -> false
        else -> null
    }

    /** QR 번들의 `extra_apk_urls` 회사 앱을 무인 설치한다(실패분은 재부팅 때 재시도). */
    private fun startProvisionedAppInstall(extras: Map<String, String>?) {
        val urls = SilentApkInstaller.parseUrls(extras?.get(EXTRA_APK_URLS))
        if (urls.isEmpty()) return

        Log.i(TAG, "QR 프로비저닝 번들에서 추가 앱 ${urls.size}개를 설치합니다.")
        SilentApkInstaller.savePending(this, urls)
        SilentApkInstaller(this).installAll(urls)
    }

    /** QR/프로비저닝 인텐트에서 관리자 extras(Bundle 또는 PersistableBundle)를 읽는다. */
    @Suppress("DEPRECATION")
    private fun readAdminExtras(): Map<String, String>? {
        val raw = intent?.extras?.get(EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE) ?: return null
        val map = LinkedHashMap<String, String>()
        when (raw) {
            is Bundle -> raw.keySet().forEach { key ->
                raw.getString(key)?.let { map[key] = it }
            }

            is PersistableBundle -> raw.keySet().forEach { key ->
                raw.getString(key)?.let { map[key] = it }
            }

            // 일부 경로에서 JSON 문자열로 전달되는 경우까지 받아 준다.
            is String -> runCatching {
                val json = org.json.JSONObject(raw)
                json.keys().forEach { key -> map[key] = json.optString(key, "") }
            }.onFailure { Log.w(TAG, "관리자 extras 문자열을 해석하지 못했습니다.", it) }
        }
        // 평문 키가 인텐트에 남지 않도록 지운다.
        runCatching { intent.removeExtra(EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE) }
        return map.ifEmpty { null }
    }

    companion object {
        private const val TAG = "AdminPolicyCompliance"

        /** QR 관리자 번들의 extras 키(DevicePolicyManager 상수와 같은 문자열). */
        private const val EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE =
            "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE"

        /** 무인 설치할 APK URL 목록(쉼표·줄바꿈 구분) 키. */
        private const val EXTRA_APK_URLS = "extra_apk_urls"

        /** QR 번들에서 읽을 API Key 항목 → AI 프로바이더. */
        private val ADMIN_KEY_FIELDS = linkedMapOf(
            "claude_api_key" to AiSettings.PROVIDER_CLAUDE,
            "openai_api_key" to AiSettings.PROVIDER_OPENAI,
            "gemini_api_key" to AiSettings.PROVIDER_GEMINI,
        )
    }
}
