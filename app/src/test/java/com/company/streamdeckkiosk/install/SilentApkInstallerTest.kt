package com.company.streamdeckkiosk.install

import com.company.streamdeckkiosk.util.AiIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QR 프로비저닝 추가 앱 설치 지원부(HTML 폼 해석·URL 목록·APK 판별)와 AI 아이콘 매핑 테스트.
 *
 * HTML 조각은 실제 회사 다운로드 페이지(koreadefenseindustry.co.kr/download/)에서 받은 형식이다.
 */
class SilentApkInstallerTest {

    private val realPage = """
        <form id="downloadForm" class="loginframe" method="post"
              action="download.complete.php" data-ajax="false">
        <input type="hidden" class ="download_select" name="down_select" value="TOKEN_ABC-123_xyz"/>
        </form>
    """.trimIndent()

    @Test
    fun findsDownSelectTokenNameFirst() {
        assertEquals("TOKEN_ABC-123_xyz", HtmlFormParser.findDownSelectToken(realPage))
    }

    @Test
    fun findsDownSelectTokenValueFirst() {
        val html = """<input type="hidden" value="VALUE_FIRST" name="down_select">"""
        assertEquals("VALUE_FIRST", HtmlFormParser.findDownSelectToken(html))
    }

    @Test
    fun returnsNullWhenNoToken() {
        assertNull(HtmlFormParser.findDownSelectToken("<html><body>no form</body></html>"))
    }

    @Test
    fun resolvesRelativeActionAgainstPageUrl() {
        val pageUrl = "https://koreadefenseindustry.co.kr/download/"
        assertEquals(
            "https://koreadefenseindustry.co.kr/download/download.complete.php",
            HtmlFormParser.resolveActionUrl(pageUrl, realPage),
        )
    }

    @Test
    fun usesDefaultActionWhenFormActionMissing() {
        assertEquals(
            "https://koreadefenseindustry.co.kr/download/download.complete.php",
            HtmlFormParser.resolveActionUrl(
                "https://koreadefenseindustry.co.kr/download/",
                "<html><body>no form here</body></html>",
            ),
        )
    }

    @Test
    fun detectsApkZipMagic() {
        val apk = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        val html = "<!DOCTYPE html>".toByteArray()
        assertTrue(ZipMagic.isApk(apk))
        assertFalse(ZipMagic.isApk(html))
        assertFalse(ZipMagic.isApk(byteArrayOf(0x50, 0x4B)))
    }

    @Test
    fun parsesProvisionedApkUrls() {
        val raw = " https://a.example/app.apk ,\nhttps://koreadefenseindustry.co.kr/download/;" +
            " http://insecure.example/app.apk\nhttps://a.example/app.apk"
        assertEquals(
            listOf("https://a.example/app.apk", "https://koreadefenseindustry.co.kr/download/"),
            SilentApkInstaller.parseUrls(raw),
        )
    }

    @Test
    fun emptyProvisionedApkUrls() {
        assertTrue(SilentApkInstaller.parseUrls(null).isEmpty())
        assertTrue(SilentApkInstaller.parseUrls("  ").isEmpty())
    }

    @Test
    fun aiIconFollowsProvider() {
        assertEquals(
            com.company.streamdeckkiosk.R.drawable.ic_ai_openai,
            AiIcons.drawableFor("openai"),
        )
        assertEquals(
            com.company.streamdeckkiosk.R.drawable.ic_ai_gemini,
            AiIcons.drawableFor("gemini"),
        )
        assertEquals(
            com.company.streamdeckkiosk.R.drawable.ic_ai_claude,
            AiIcons.drawableFor("claude"),
        )
    }

    @Test
    fun aiIconFallsBackToChatIcon() {
        assertEquals(com.company.streamdeckkiosk.R.drawable.ic_ai_chat, AiIcons.drawableFor(null))
        assertEquals(com.company.streamdeckkiosk.R.drawable.ic_ai_chat, AiIcons.drawableFor("other"))
    }
}
