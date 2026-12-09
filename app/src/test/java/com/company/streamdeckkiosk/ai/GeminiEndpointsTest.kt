package com.company.streamdeckkiosk.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gemini 요청 주소 규칙과 Vertex AI Express(`AQ.`) 키 폴백 조건 테스트.
 *
 * 실기기에서 `AQ.` 키를 AI Studio 주소로 보내 `API key not valid` 가 나던 문제를
 * 네트워크 없이 검증한다.
 */
class GeminiEndpointsTest {

    private val aiStudio = "https://generativelanguage.googleapis.com/v1beta"
    private val vertexRoot = "https://aiplatform.googleapis.com"

    @Test
    fun aiStudioUrlGetsModelPath() {
        assertEquals(
            "$aiStudio/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl(aiStudio, "gemini-3.8-flash"),
        )
    }

    @Test
    fun blankBaseUrlUsesDefaultHost() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl("", "gemini-3.8-flash"),
        )
    }

    @Test
    fun trailingSlashAndModelsPrefixAreNormalized() {
        assertEquals(
            "$aiStudio/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl("$aiStudio/", "models/gemini-3.8-flash"),
        )
    }

    @Test
    fun completedUrlIsLeftAsIs() {
        val complete = "$aiStudio/models/gemini-3.8-flash:generateContent"
        assertEquals(complete, GeminiEndpoints.generateUrl(complete, "gemini-3.8-flash"))
    }

    @Test
    fun vertexHostGetsPublishersPath() {
        assertEquals(
            "$vertexRoot/v1/publishers/google/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl(vertexRoot, "gemini-3.8-flash"),
        )
        // /v1 까지 적은 주소에도 중복 없이 붙는다.
        assertEquals(
            "$vertexRoot/v1/publishers/google/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl("$vertexRoot/v1", "gemini-3.8-flash"),
        )
        // publishers/google 까지 적은 주소.
        assertEquals(
            "$vertexRoot/v1/publishers/google/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl("$vertexRoot/v1/publishers/google", "gemini-3.8-flash"),
        )
        // 모델까지 적힌 주소는 모델만 교체된다.
        assertEquals(
            "$vertexRoot/v1/publishers/google/models/gemini-3.8-flash:generateContent",
            GeminiEndpoints.generateUrl(
                "$vertexRoot/v1/publishers/google/models/gemini-2.0-flash",
                "gemini-3.8-flash",
            ),
        )
    }

    @Test
    fun vertexExpressUrlCarriesEncodedKey() {
        val url = GeminiEndpoints.vertexExpressUrl("gemini-3.8-flash", "AQ.Ab8RN6TESTKEY")
        assertEquals(
            "https://aiplatform.googleapis.com/v1/publishers/google/models/" +
                "gemini-3.8-flash:generateContent?key=AQ.Ab8RN6TESTKEY",
            url,
        )
    }

    @Test
    fun aqKeyRejectedByAiStudioFallsBackToVertex() {
        val body = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
        assertTrue(
            GeminiEndpoints.shouldRetryOnVertexExpress(aiStudio, "AQ.Ab8RN6TESTKEY", 400, body)
        )
        assertTrue(
            GeminiEndpoints.shouldRetryOnVertexExpress("", "AQ.Ab8RN6TESTKEY", 400, body)
        )
        val blocked = """{"error":{"code":403,"status":"PERMISSION_DENIED","message":"API_KEY_SERVICE_BLOCKED"}}"""
        assertTrue(
            GeminiEndpoints.shouldRetryOnVertexExpress(aiStudio, "AQ.Ab8RN6TESTKEY", 403, blocked)
        )
    }

    @Test
    fun fallbackIsSkippedForOtherKeysAndHosts() {
        val body = """{"error":{"message":"API key not valid","status":"INVALID_ARGUMENT"}}"""
        // AI Studio(AIza...) 키는 폴백 대상이 아니다.
        assertFalse(GeminiEndpoints.shouldRetryOnVertexExpress(aiStudio, "AIzaTESTKEY", 400, body))
        // 커스텀 프록시 주소는 건드리지 않는다.
        assertFalse(
            GeminiEndpoints.shouldRetryOnVertexExpress(
                "https://ai-gateway.company.local/v1beta",
                "AQ.Ab8RN6TESTKEY",
                400,
                body,
            )
        )
        // 키와 무관한 400 오류는 재시도하지 않는다.
        assertFalse(
            GeminiEndpoints.shouldRetryOnVertexExpress(
                aiStudio,
                "AQ.Ab8RN6TESTKEY",
                400,
                """{"error":{"message":"Request contains an invalid argument."}}""",
            )
        )
        // 403 이어도 차단 사유가 다르면 그대로 알려 준다.
        assertFalse(
            GeminiEndpoints.shouldRetryOnVertexExpress(
                aiStudio,
                "AQ.Ab8RN6TESTKEY",
                403,
                """{"error":{"status":"PERMISSION_DENIED","message":"The caller does not have permission"}}""",
            )
        )
    }

    @Test
    fun bareModelStripsModelsPrefix() {
        assertEquals("gemini-3.8-flash", GeminiEndpoints.bareModel("models/gemini-3.8-flash"))
        assertEquals("gemini-3.8-flash", GeminiEndpoints.bareModel(" gemini-3.8-flash "))
    }

    /**
     * v1.0.5 까지 generateContent 요청에 API Key 가 빠져 401/403 이 나던 회귀 방지.
     * 주소에는 `?key=` 를 붙이지 않고 `x-goog-api-key` 헤더로 보낸다.
     */
    @Test
    fun authHeadersCarryApiKeyInHeader() {
        val key = "AQ.Ab8RN6TESTKEY"
        assertEquals(mapOf("x-goog-api-key" to key), GeminiEndpoints.authHeaders(key))
        assertEquals("x-goog-api-key", GeminiEndpoints.API_KEY_HEADER)
    }

    @Test
    fun authHeadersAreEmptyWithoutKey() {
        assertTrue(GeminiEndpoints.authHeaders("").isEmpty())
        assertTrue(GeminiEndpoints.authHeaders("   ").isEmpty())
    }
}
