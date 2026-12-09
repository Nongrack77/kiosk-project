package com.company.streamdeckkiosk.ai

import java.net.URL
import java.net.URLEncoder

/**
 * Gemini API 주소 규칙.
 *
 * 구글은 같은 Gemini 모델을 두 종류의 키·엔드포인트로 제공한다.
 *
 * - **AI Studio 키**(예: `AIza...`): `https://generativelanguage.googleapis.com/v1beta`
 * - **Vertex AI Express 키**(예: `AQ....`): `https://aiplatform.googleapis.com/v1/publishers/google`
 *
 * 2026년부터 Vertex AI Express 도 `AQ.` 키를 발급하는데, 이 키를 AI Studio 주소로 보내면
 * `HTTP 400 API key not valid` / `HTTP 403 API_KEY_SERVICE_BLOCKED` 가 떨어진다. 그래서
 * 기본 AI Studio 주소에서 위 오류가 나고 키가 `AQ.` 로 시작하면 Vertex Express 주소로
 * 한 번만 다시 보낸다([shouldRetryOnVertexExpress]).
 *
 * 주소 조립은 순수 함수라 단위 테스트에서 그대로 검증한다.
 */
internal object GeminiEndpoints {

    const val GENERATIVE_HOST = "generativelanguage.googleapis.com"
    const val VERTEX_EXPRESS_BASE = "https://aiplatform.googleapis.com/v1/publishers/google"

    /** Gemini API 키를 담는 HTTP 헤더 이름. */
    const val API_KEY_HEADER = "x-goog-api-key"

    private const val AI_STUDIO_BASE = "https://$GENERATIVE_HOST/v1beta"
    private const val VERTEX_HOST_PART = "aiplatform.googleapis.com"
    private const val PUBLISHERS_GOOGLE = "/publishers/google"

    /** `models/` 접두사를 떼어 낸 모델명. (`models/gemini-3.8-flash` → `gemini-3.8-flash`) */
    fun bareModel(model: String): String = model.trim().removePrefix("models/").trim()

    /**
     * Gemini generateContent 요청에 붙일 인증 헤더.
     *
     * 주소에 `?key=` 를 붙이지 않고 헤더로 보낸다(AI Studio·Vertex 공통).
     * 키가 비어 있으면 헤더를 만들지 않아, 서버가 평문 401/403 을 돌려준다.
     */
    fun authHeaders(apiKey: String): Map<String, String> =
        if (apiKey.isBlank()) emptyMap() else mapOf(API_KEY_HEADER to apiKey)

    /**
     * baseUrl 이 구글 기본(AI Studio) 호스트인지.
     * 커스텀 프록시·사내 게이트웨이 주소면 false — 그런 주소에는 폴백하지 않는다.
     */
    fun isDefaultGenerativeHost(baseUrl: String): Boolean {
        val base = baseUrl.trim()
        if (base.isBlank()) return true
        val host = runCatching { URL(base).host }.getOrNull() ?: return false
        return host.equals(GENERATIVE_HOST, ignoreCase = true)
    }

    /** baseUrl 이 Vertex AI 호스트인지. */
    fun isVertexHost(baseUrl: String): Boolean =
        baseUrl.contains(VERTEX_HOST_PART, ignoreCase = true)

    /**
     * generateContent 요청 주소를 만든다.
     *
     * - AI Studio 기본: `{base}/models/{model}:generateContent`
     * - Vertex AI: `{host}/{version}/publishers/google/models/{model}:generateContent`
     *   (baseUrl 에 `publishers/google` 이 이미 있으면 그 앞부분을 그대로 쓰고 모델만 채운다)
     * - 이미 `:generateContent` 가 들어 있는 완성 주소는 손대지 않는다.
     */
    fun generateUrl(baseUrl: String, model: String): String {
        val name = bareModel(model)
        val base = baseUrl.trim().trimEnd('/')
        if (base.isBlank()) return "$AI_STUDIO_BASE/models/$name:generateContent"
        if (base.contains(":generateContent")) return base

        if (isVertexHost(base)) {
            val markerIndex = base.indexOf(PUBLISHERS_GOOGLE, ignoreCase = true)
            val root = when {
                markerIndex >= 0 -> base.substring(0, markerIndex + PUBLISHERS_GOOGLE.length)
                base.endsWith("/v1beta1") || base.endsWith("/v1beta") || base.endsWith("/v1") ->
                    "$base$PUBLISHERS_GOOGLE"
                else -> "$base/v1$PUBLISHERS_GOOGLE"
            }
            return "$root/models/$name:generateContent"
        }

        return if (base.endsWith("/models")) {
            "$base/$name:generateContent"
        } else {
            "$base/models/$name:generateContent"
        }
    }

    /** Vertex AI Express generateContent 주소(키는 쿼리 파라미터). */
    fun vertexExpressUrl(model: String, apiKey: String): String {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        return "$VERTEX_EXPRESS_BASE/models/${bareModel(model)}:generateContent?key=$encodedKey"
    }

    /**
     * 기본 AI Studio 주소에서 받은 오류를 Vertex Express 폴백으로 다시 시도할지.
     *
     * 조건: 사용자가 커스텀 주소를 쓰지 않았고(기본 호스트), 키가 `AQ.` 로 시작하며,
     * 키가 이 엔드포인트에서 거부되었다는 응답(400 `API key not valid`/`INVALID_ARGUMENT`,
     * 403 `API_KEY_SERVICE_BLOCKED`)일 때만.
     */
    fun shouldRetryOnVertexExpress(
        baseUrl: String,
        apiKey: String,
        code: Int,
        body: String,
    ): Boolean {
        if (!apiKey.startsWith("AQ.")) return false
        if (!isDefaultGenerativeHost(baseUrl)) return false
        val lower = body.lowercase()
        return when (code) {
            400 -> lower.contains("api key not valid") ||
                lower.contains("api_key_invalid") ||
                lower.contains("invalid_argument")
            403 -> lower.contains("api_key_service_blocked")
            else -> false
        }
    }
}
