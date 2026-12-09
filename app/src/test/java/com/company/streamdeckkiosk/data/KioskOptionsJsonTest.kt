package com.company.streamdeckkiosk.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 알림·업데이트 설정이 JSON 내보내기/불러오기(50대 일괄 세팅)에서 그대로 유지되는지 검증한다.
 * 기본값은 모두 빈 문자열·꺼짐이어야 한다(사내 주소·식별명 하드코딩 금지).
 */
class KioskOptionsJsonTest {

    @Test
    fun defaultsKeepSecretsEmpty() {
        val options = KioskOptions()

        assertEquals("", options.deviceLabel)
        assertEquals("", options.smtpHost)
        assertEquals("", options.smtpFrom)
        assertEquals("", options.smtpTo)
        assertEquals(25, options.smtpPort)
        assertFalse(options.dlpAlertEnabled)
        assertFalse(options.includePromptInAlert)
        assertTrue(options.autoUpdateEnabled)
        assertEquals(KioskOptions.DEFAULT_UPDATE_CHECK_URL, options.updateCheckUrl)
    }

    @Test
    fun roundTripsAlertAndUpdateFields() {
        val options = KioskOptions(
            deviceLabel = "3층 회의실 A",
            dlpAlertEnabled = true,
            smtpHost = "mail.example.com",
            smtpPort = 587,
            smtpFrom = "kiosk@example.com",
            smtpTo = "security@example.com,manager@example.com",
            includePromptInAlert = true,
            autoUpdateEnabled = false,
            updateCheckUrl = "https://example.com/apk/version.json",
        )

        val restored = KioskOptions.fromJson(JSONObject(options.toJson().toString()))

        assertEquals(options, restored)
    }

    @Test
    fun keepsOldConfigCompatible() {
        // v1.0.8 이전 설정 JSON(새 키 없음)은 기본값으로 채운다.
        val old = JSONObject(
            """{"bootAutostart":true,"idleReturnEnabled":false,"idleReturnMinutes":5,
               "floatingHomeEnabled":false,"keepScreenOn":true,"blockAccountChanges":true}"""
        )

        val options = KioskOptions.fromJson(old)

        assertEquals(5, options.idleReturnMinutes)
        assertFalse(options.dlpAlertEnabled)
        assertEquals("", options.smtpHost)
        assertTrue(options.autoUpdateEnabled)
        assertEquals(KioskOptions.DEFAULT_UPDATE_CHECK_URL, options.updateCheckUrl)
    }

    @Test
    fun clampsPortAndFallsBackToDefaultUrl() {
        val json = JSONObject("""{"smtpPort":70000,"updateCheckUrl":"   "}""")

        val options = KioskOptions.fromJson(json)

        assertEquals(65535, options.smtpPort)
        assertEquals(KioskOptions.DEFAULT_UPDATE_CHECK_URL, options.updateCheckUrl)
    }

    @Test
    fun wholeConfigKeepsOptionsThroughJsonString() {
        val config = KioskConfig(
            rows = 2,
            cols = 3,
            options = KioskOptions(deviceLabel = "B-2", dlpAlertEnabled = true, smtpHost = "mail.example.com"),
        )

        val restored = KioskConfig.fromJson(config.toJsonString())

        assertEquals("B-2", restored.options.deviceLabel)
        assertTrue(restored.options.dlpAlertEnabled)
        assertEquals("mail.example.com", restored.options.smtpHost)
    }
}
