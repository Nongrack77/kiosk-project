package com.company.streamdeckkiosk.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppUpdater] 의 순수 로직(버전 파일 해석·버전 비교·확인 주기)을 검증한다.
 * 네트워크·설치 동작은 기기에서만 확인할 수 있어 여기서는 다루지 않는다.
 */
class AppUpdaterTest {

    @Test
    fun parsesVersionJson() {
        val info = AppUpdater.parseVersionJson(
            """
            {
              "versionCode": 10,
              "versionName": "1.1.0",
              "apkUrl": "https://raw.githubusercontent.com/Nongrack77/kiosk-project/main/apk/streamdeck-kiosk-release.apk"
            }
            """.trimIndent()
        )

        assertNotNull(info)
        assertEquals(10, info!!.versionCode)
        assertEquals("1.1.0", info.versionName)
        assertTrue(info.apkUrl.endsWith("streamdeck-kiosk-release.apk"))
    }

    @Test
    fun toleratesWhitespaceAndMissingVersionName() {
        val info = AppUpdater.parseVersionJson(
            """{"versionCode": 11, "apkUrl": "  https://example.com/app.apk  "}"""
        )

        assertNotNull(info)
        assertEquals(11, info!!.versionCode)
        assertEquals("", info.versionName)
        assertEquals("https://example.com/app.apk", info.apkUrl)
    }

    @Test
    fun rejectsBrokenVersionJson() {
        assertNull(AppUpdater.parseVersionJson(null))
        assertNull(AppUpdater.parseVersionJson(""))
        assertNull(AppUpdater.parseVersionJson("not json"))
        assertNull(AppUpdater.parseVersionJson("""{"versionName": "1.2.0"}"""))
        assertNull(AppUpdater.parseVersionJson("""{"versionCode": 0, "apkUrl": "https://x/y.apk"}"""))
        assertNull(AppUpdater.parseVersionJson("""{"versionCode": 12}"""))
        assertNull(AppUpdater.parseVersionJson("""{"versionCode": 12, "apkUrl": "   "}"""))
    }

    @Test
    fun comparesVersionCode() {
        val remote = UpdateInfo(10, "1.1.0", "https://example.com/app.apk")
        assertTrue(AppUpdater.isNewer(remote, currentVersionCode = 9))
        assertFalse(AppUpdater.isNewer(remote, currentVersionCode = 10))
        assertFalse(AppUpdater.isNewer(remote.copy(versionCode = 8), currentVersionCode = 10))
    }

    @Test
    fun checksAtMostOncePerCooldown() {
        val cooldown = AppUpdater.AUTO_CHECK_COOLDOWN_MS
        assertEquals(6L * 60 * 60 * 1000, cooldown)

        val now = 1_800_000_000_000L
        assertTrue("첫 실행에서는 바로 확인한다", AppUpdater.isCheckDue(now, 0L))
        assertFalse(AppUpdater.isCheckDue(now, now - 1000))
        assertFalse(AppUpdater.isCheckDue(now, now - cooldown + 1))
        assertTrue(AppUpdater.isCheckDue(now, now - cooldown))
        // 기기 시계가 뒤로 간 경우에도 다시 확인한다.
        assertTrue(AppUpdater.isCheckDue(now, now + 10_000))
    }

    @Test
    fun describesEachResult() {
        assertEquals(
            "최신 버전입니다. (1.1.0)",
            AppUpdater.describe(UpdateCheckResult.UpToDate("1.1.0")),
        )
        assertEquals(
            "새 버전 1.2.0(12)이 있습니다.",
            AppUpdater.describe(
                UpdateCheckResult.Available(UpdateInfo(12, "1.2.0", "https://example.com/app.apk"))
            ),
        )
        assertEquals(
            "확인 실패 · HTTP 404",
            AppUpdater.describe(UpdateCheckResult.Failure("HTTP 404")),
        )
    }
}
