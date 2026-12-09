package com.company.streamdeckkiosk.update

import android.content.Context
import android.util.Log
import com.company.streamdeckkiosk.BuildConfig
import com.company.streamdeckkiosk.data.KioskOptions
import com.company.streamdeckkiosk.install.SilentApkInstaller
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** `apk/version.json` 에 적힌 최신 버전 정보. */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
)

/** 업데이트 확인 결과. */
sealed class UpdateCheckResult {
    /** 이미 최신이다. */
    data class UpToDate(val currentVersionName: String) : UpdateCheckResult()

    /** 더 높은 버전이 있다. */
    data class Available(val info: UpdateInfo) : UpdateCheckResult()

    /** 확인 자체가 실패했다(주소·네트워크·형식). */
    data class Failure(val message: String) : UpdateCheckResult()
}

/**
 * APK 자동 업데이트.
 *
 * - 관리자가 정한 [KioskOptions.updateCheckUrl] 에서 `{"versionCode":..,"versionName":"..","apkUrl":".."}`
 *   를 받아, 앱의 [BuildConfig.VERSION_CODE] 보다 높으면 [SilentApkInstaller] 로 무인 설치한다.
 * - 시작 시 확인은 [AUTO_CHECK_COOLDOWN_MS](6시간) 안에 한 번만 한다(부팅·화면 전환마다 부르므로).
 * - 설치 실패(서명 불일치·저장 공간 부족 등)는 앱을 막지 않고 로그·결과 문자열로만 남긴다.
 */
class AppUpdater(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 시작 시 자동 확인: 6시간 쿨다운·사용 설정을 보고 필요할 때만 백그라운드로 확인한다. */
    fun maybeAutoCheck(options: KioskOptions, deviceOwner: Boolean) {
        if (!options.autoUpdateEnabled) return
        if (options.updateCheckUrl.isBlank()) return
        if (!isCheckDue(System.currentTimeMillis(), lastCheckAt())) return

        Thread({
            val result = checkNow(options.updateCheckUrl)
            Log.i(TAG, "자동 업데이트 확인 결과: ${describe(result)}")
            if (result is UpdateCheckResult.Available) {
                if (deviceOwner) {
                    installUpdate(result.info)
                } else {
                    Log.w(TAG, "Device Owner 가 아니어서 무인 설치를 건너뜁니다: ${result.info.versionName}")
                }
            }
        }, "app-updater").start()
    }

    /** 지금 바로 확인한다(네트워크 → 결과). 반드시 백그라운드 스레드에서 부른다. */
    fun checkNow(updateCheckUrl: String): UpdateCheckResult {
        val url = updateCheckUrl.trim()
        if (url.isEmpty()) return UpdateCheckResult.Failure("업데이트 주소가 비어 있습니다.")
        markChecked(System.currentTimeMillis())

        val text = try {
            downloadText(url)
        } catch (t: Throwable) {
            return UpdateCheckResult.Failure("${t.javaClass.simpleName}: ${t.message ?: "메시지 없음"}")
        }

        val info = parseVersionJson(text)
            ?: return UpdateCheckResult.Failure("버전 정보 형식이 올바르지 않습니다.")
        return if (isNewer(info, BuildConfig.VERSION_CODE)) {
            UpdateCheckResult.Available(info)
        } else {
            UpdateCheckResult.UpToDate(BuildConfig.VERSION_NAME)
        }
    }

    /**
     * 새 APK 를 내려받아 무인 설치한다([SilentApkInstaller]).
     * 설치가 실제로 끝나는 것은 비동기이며, 여기서는 설치 절차를 시작했는지 여부만 돌려준다.
     */
    fun installUpdate(info: UpdateInfo): Boolean {
        if (!info.apkUrl.startsWith("https://", ignoreCase = true)) {
            Log.w(TAG, "APK 주소는 https 여야 합니다: ${info.apkUrl}")
            return false
        }
        Log.i(TAG, "새 버전 ${info.versionName}(${info.versionCode}) 설치를 시작합니다.")
        SilentApkInstaller(appContext).installAll(listOf(info.apkUrl))
        return true
    }

    /** 마지막 확인 시각(ms). */
    fun lastCheckAt(): Long = prefs.getLong(KEY_LAST_CHECK, 0L)

    private fun markChecked(at: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK, at).apply()
    }

    // ------------------------------------------------------------- 네트워크

    private fun downloadText(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "KdindKiosk/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            val buffer = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val chunk = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_VERSION_JSON_BYTES) {
                        throw IllegalStateException("버전 파일이 너무 큽니다.")
                    }
                    buffer.write(chunk, 0, read)
                }
            }
            String(buffer.toByteArray(), Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TAG = "AppUpdater"
        private const val PREFS_NAME = "streamdeck_kiosk_update"
        private const val KEY_LAST_CHECK = "last_update_check_ms"
        private const val TIMEOUT_MS = 10_000
        private const val MAX_VERSION_JSON_BYTES = 64 * 1024

        /** 자동 확인 간격(6시간). */
        const val AUTO_CHECK_COOLDOWN_MS = 6 * 60 * 60 * 1000L

        /** 쿨다운이 지났는지. 마지막 확인이 없으면(0) 바로 확인한다. */
        fun isCheckDue(now: Long, lastCheckAt: Long, cooldownMs: Long = AUTO_CHECK_COOLDOWN_MS): Boolean {
            if (lastCheckAt <= 0L) return true
            if (now < lastCheckAt) return true
            return now - lastCheckAt >= cooldownMs
        }

        /** version.json 본문을 [UpdateInfo] 로. 형식이 틀리면 null. */
        fun parseVersionJson(text: String?): UpdateInfo? {
            if (text.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(text)
                val versionCode = json.optInt("versionCode", -1)
                val apkUrl = json.optString("apkUrl", "").trim()
                if (versionCode <= 0 || apkUrl.isEmpty()) return null
                UpdateInfo(
                    versionCode = versionCode,
                    versionName = json.optString("versionName", "").trim(),
                    apkUrl = apkUrl,
                )
            }.getOrNull()
        }

        /** 원격 버전이 현재보다 높은가. versionCode 우선, 같으면(외부 주소) 이름으로 비교하지 않는다. */
        fun isNewer(remote: UpdateInfo, currentVersionCode: Int): Boolean =
            remote.versionCode > currentVersionCode

        /** 관리자 화면·로그에 쓸 한 줄 설명. */
        fun describe(result: UpdateCheckResult): String = when (result) {
            is UpdateCheckResult.UpToDate -> "최신 버전입니다. (${result.currentVersionName})"
            is UpdateCheckResult.Available ->
                "새 버전 ${result.info.versionName}(${result.info.versionCode})이 있습니다."
            is UpdateCheckResult.Failure -> "확인 실패 · ${result.message}"
        }
    }
}
