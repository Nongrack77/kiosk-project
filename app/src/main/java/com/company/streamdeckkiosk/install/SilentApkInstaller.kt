package com.company.streamdeckkiosk.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * QR 프로비저닝 직후 회사 앱(APK)을 무인 설치한다.
 *
 * - 설치할 URL 목록은 프로비저닝 관리자 번들의 `extra_apk_urls`(쉼표/줄바꿈 구분)로 받는다.
 * - 각 URL을 백그라운드 스레드에서 내려받아 [PackageInstaller.Session]으로 설치한다.
 *   Device Owner(QR 프로비저닝) 상태이므로 사용자 확인창 없이 설치된다.
 * - 다운로드 URL이 APK 파일이 아니라 HTML 폼 페이지(예: `.../download/`)면, 페이지의 hidden
 *   `down_select` 토큰을 읽어 `download.complete.php`로 POST해 APK 바이너리를 받아 온다.
 *   (같은 쿠키 세션 + Android User-Agent 유지)
 * - 실패한 URL은 대기 목록에 남겨 두고, 다음 부팅 때 [installPending]으로 한 번 더 시도한다.
 */
class SilentApkInstaller(context: Context) {

    private val appContext: Context = context.applicationContext
    private val installer: PackageInstaller =
        appContext.packageManager.packageInstaller

    /** URL 목록을 순서대로 내려받아 설치한다(호출 스레드는 즉시 반환). */
    fun installAll(urls: List<String>) {
        val targets = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (targets.isEmpty()) return

        Thread({
            for (url in targets) {
                val installed = runCatching { installOne(url) }
                    .onFailure { Log.w(TAG, "추가 앱 설치 중 오류: $url", it) }
                    .getOrDefault(false)
                if (installed) removePending(url) else Log.w(TAG, "추가 앱 설치 실패: $url")
            }
        }, "silent-apk-installer").start()
    }

    // ------------------------------------------------------------------ 다운로드

    /** 한 URL을 내려받아 설치한다. 성공하면 true. */
    private fun installOne(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) {
            Log.w(TAG, "HTTPS URL만 허용합니다: $url")
            return false
        }
        val apkFile = File.createTempFile("kiosk-extra-", ".apk", appContext.cacheDir)
        return try {
            val ok = downloadApk(url, apkFile)
            if (!ok) return false
            installApk(apkFile)
        } finally {
            runCatching { apkFile.delete() }
        }
    }

    /**
     * APK를 내려받는다. 응답이 HTML(폼 페이지)이면 `down_select` 토큰으로 다시 POST한다.
     */
    private fun downloadApk(url: String, target: File): Boolean {
        val cookieJar = LinkedHashMap<String, String>()
        val first = HttpURLConnectionRequest(url, cookieJar).get()
        val firstBytes = first.body

        val isApk = first.contentType?.contains("android.package-archive", true) == true ||
            ZipMagic.isApk(firstBytes)
        if (isApk) {
            target.writeBytes(firstBytes)
            return true
        }

        // APK가 아니면 HTML 폼으로 보고 hidden down_select 토큰을 찾는다.
        val html = runCatching { String(firstBytes, Charsets.UTF_8) }.getOrDefault("")
        val token = HtmlFormParser.findDownSelectToken(html)
        if (token.isNullOrBlank()) {
            Log.w(TAG, "APK도 아니고 down_select 토큰도 없습니다: $url (Content-Type=${first.contentType})")
            return false
        }

        val actionUrl = HtmlFormParser.resolveActionUrl(url, html)
        val body = "down_select=" + URLEncoder.encode(token, "UTF-8")
        val second = HttpURLConnectionRequest(actionUrl, cookieJar)
            .post("application/x-www-form-urlencoded", body.toByteArray(Charsets.UTF_8))
            .get()

        if (!ZipMagic.isApk(second.body)) {
            Log.w(TAG, "POST 응답이 APK 형식이 아닙니다: $actionUrl (Content-Type=${second.contentType})")
            return false
        }
        target.writeBytes(second.body)
        Log.i(TAG, "APK 다운로드 완료: $actionUrl (${second.body.size / 1024}KB)")
        return true
    }

    // -------------------------------------------------------------------- 설치

    /** PackageInstaller 세션으로 무인 설치하고 결과를 기다린다. */
    private fun installApk(apkFile: File): Boolean {
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setInstallReason(PackageManager.INSTALL_REASON_POLICY)
            }
        }

        val sessionId = installer.createSession(params)
        val latch = CountDownLatch(1)
        var status = PackageInstaller.STATUS_FAILURE
        var message = ""

        val action = "${appContext.packageName}.INSTALL_RESULT_${sessionId}_${System.currentTimeMillis()}"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                latch.countDown()
            }
        }

        return try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(action),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )

            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("kiosk-extra-apk", 0, apkFile.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }

                val resultIntent = Intent(action).setPackage(appContext.packageName)
                val pendingIntent = PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    resultIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pendingIntent.intentSender)
            }

            val finished = latch.await(INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                Log.w(TAG, "설치 결과를 받지 못했습니다(session=$sessionId).")
                installer.abandonSession(sessionId)
                return false
            }
            if (status == PackageInstaller.STATUS_SUCCESS) {
                Log.i(TAG, "추가 앱 설치 완료(session=$sessionId).")
                true
            } else {
                Log.w(TAG, "추가 앱 설치 실패(session=$sessionId, status=$status): $message")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "추가 앱 설치 예외(session=$sessionId)", e)
            runCatching { installer.abandonSession(sessionId) }
            false
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    // -------------------------------------------------------------- 대기 목록

    private fun removePending(url: String) {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val remaining = prefs.getString(KEY_PENDING, "").orEmpty()
            .split(LINE_SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != url }
        prefs.edit().putString(KEY_PENDING, remaining.joinToString("\n")).apply()
    }

    companion object {
        private const val TAG = "SilentApkInstaller"
        private const val PREFS_NAME = "streamdeck_kiosk_install"
        private const val KEY_PENDING = "pending_apk_urls"
        private const val INSTALL_TIMEOUT_SECONDS = 180L
        private val LINE_SEPARATOR = Regex("[,;\\n\\r\\t ]+")

        /** 프로비저닝 번들의 extra_apk_urls 값(쉼표·줄바꿈 구분)을 목록으로 바꾼다. */
        fun parseUrls(raw: String?): List<String> =
            raw.orEmpty()
                .split(LINE_SEPARATOR)
                .map { it.trim() }
                .filter { it.startsWith("https://", ignoreCase = true) }
                .distinct()

        /** 설치 대기 목록을 저장한다(실패 시 다음 부팅에 재시도). */
        fun savePending(context: Context, urls: List<String>) {
            if (urls.isEmpty()) return
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDING, urls.joinToString("\n"))
                .apply()
        }

        /** 남아 있는 대기 목록을 읽는다. */
        fun pendingUrls(context: Context): List<String> =
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_PENDING, "")
                .orEmpty()
                .split(LINE_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        /** 대기 목록이 있으면 백그라운드로 다시 설치를 시도한다(부팅·업데이트 후). */
        fun installPending(context: Context) {
            val pending = pendingUrls(context)
            if (pending.isNotEmpty()) {
                Log.i(TAG, "설치 대기 중인 추가 앱 ${pending.size}개를 다시 시도합니다.")
                SilentApkInstaller(context).installAll(pending)
            }
        }
    }
}

/** ZIP(APK) 시그니처 검사. */
internal object ZipMagic {
    private val MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04) // "PK\u0003\u0004"

    fun isApk(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size) return false
        return MAGIC.indices.all { bytes[it] == MAGIC[it] }
    }
}

/** APK 다운로드 페이지(HTML 폼) 해석. */
internal object HtmlFormParser {
    private val DOWN_SELECT_NAME_FIRST = Pattern.compile(
        "name=[\"']down_select[\"'][^>]*?value=[\"']([^\"']+)[\"']",
        Pattern.CASE_INSENSITIVE,
    )
    private val DOWN_SELECT_VALUE_FIRST = Pattern.compile(
        "value=[\"']([^\"']+)[\"'][^>]*?name=[\"']down_select[\"']",
        Pattern.CASE_INSENSITIVE,
    )
    private val FORM_ACTION = Pattern.compile(
        "<form[^>]*?action=[\"']([^\"']*)[\"']",
        Pattern.CASE_INSENSITIVE,
    )
    private const val DEFAULT_ACTION = "download.complete.php"

    fun findDownSelectToken(html: String): String? {
        DOWN_SELECT_NAME_FIRST.matcher(html).let { matcher ->
            if (matcher.find()) return matcher.group(1)
        }
        DOWN_SELECT_VALUE_FIRST.matcher(html).let { matcher ->
            if (matcher.find()) return matcher.group(1)
        }
        return null
    }

    /** 폼 action(상대 경로 포함)을 페이지 URL 기준 절대 URL로 바꾼다. */
    fun resolveActionUrl(pageUrl: String, html: String): String {
        val action = FORM_ACTION.matcher(html).let {
            if (it.find()) it.group(1)?.trim().orEmpty() else ""
        }.ifBlank { DEFAULT_ACTION }
        return runCatching { URL(URL(pageUrl), action).toString() }.getOrDefault(action)
    }
}

/** Android User-Agent + 쿠키 유지 GET/POST 요청(리다이렉트 직접 추적: POST → 302 → APK). */
private class HttpURLConnectionRequest(
    private val url: String,
    private val cookieJar: MutableMap<String, String>,
) {
    private var method = "GET"
    private var bodyBytes: ByteArray? = null
    private var contentType: String? = null

    fun post(contentType: String, body: ByteArray): HttpURLConnectionRequest {
        method = "POST"
        this.contentType = contentType
        bodyBytes = body
        return this
    }

    class Response(val body: ByteArray, val contentType: String?)

    fun get(): Response {
        var currentUrl = url
        var currentMethod = method
        var currentBody = bodyBytes
        var currentContentType = contentType

        repeat(MAX_REDIRECTS + 1) {
            val connection = openConnection(currentUrl, currentMethod, currentBody, currentContentType)
            try {
                connection.headerFields["Set-Cookie"]?.forEach { header ->
                    val pair = header.substringBefore(';').trim()
                    val name = pair.substringBefore('=', "").trim()
                    val value = pair.substringAfter('=', "").trim()
                    if (name.isNotEmpty()) cookieJar[name] = value
                }

                val responseCode = connection.responseCode
                if (responseCode in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalStateException("리다이렉트 Location 이 없습니다: $currentUrl")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    // 302/303 뒤에는 본문 없이 GET 으로 받는다(회사 서버: POST → 302 → APK).
                    currentMethod = "GET"
                    currentBody = null
                    currentContentType = null
                    return@repeat
                }

                if (responseCode !in 200..299) {
                    throw IllegalStateException("HTTP $responseCode: $currentUrl")
                }

                val buffer = ByteArrayOutputStream()
                connection.inputStream.use { input: InputStream ->
                    val chunk = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_APK_BYTES) {
                            throw IllegalStateException("다운로드 용량 초과(${total}bytes)")
                        }
                        buffer.write(chunk, 0, read)
                    }
                }
                return Response(buffer.toByteArray(), connection.contentType)
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("리다이렉트가 너무 많습니다: $url")
    }

    private fun openConnection(
        targetUrl: String,
        targetMethod: String,
        targetBody: ByteArray?,
        targetContentType: String?,
    ): HttpURLConnection = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
        requestMethod = targetMethod
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        instanceFollowRedirects = false
        setRequestProperty("User-Agent", ANDROID_USER_AGENT)
        setRequestProperty("Accept", "text/html,application/vnd.android.package-archive,*/*")
        if (cookieJar.isNotEmpty()) {
            setRequestProperty(
                "Cookie",
                cookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" },
            )
        }
        if (targetMethod == "POST") {
            doOutput = true
            setRequestProperty(
                "Content-Type",
                targetContentType ?: "application/x-www-form-urlencoded",
            )
            targetBody?.let { payload ->
                outputStream.use { stream: OutputStream -> stream.write(payload) }
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val MAX_APK_BYTES = 200 * 1024 * 1024
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        /** 회사 다운로드 페이지가 Android 기기로 판단하도록 쓰는 User-Agent. */
        private const val ANDROID_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; SM-X200) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/119.0.0.0 Mobile Safari/537.36"
    }
}
