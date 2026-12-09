package com.company.streamdeckkiosk.ai

import com.company.streamdeckkiosk.data.AiProfile
import com.company.streamdeckkiosk.data.AiSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 대화 한 줄. role 은 "user" 또는 "assistant". */
data class ChatMessage(
    val role: String,
    val content: String,
    /** 이미지·PDF 첨부(관리자가 허용한 경우에만). 없으면 null. */
    val attachment: ChatAttachment? = null,
)

/**
 * AI 에 함께 보내는 첨부 한 개.
 *
 * - mimeType: image/jpeg · image/png · application/pdf 등
 * - base64: 파일 원본을 Base64 로 인코딩한 문자열(데이터 URL 접차사 없음)
 */
data class ChatAttachment(
    val mimeType: String,
    val fileName: String,
    val base64: String,
) {
    val isImage: Boolean get() = mimeType.startsWith("image/", ignoreCase = true)
    val isPdf: Boolean get() = mimeType.equals("application/pdf", ignoreCase = true)
}

sealed class AiResult {
    data class Success(val text: String) : AiResult()
    data class Failure(val message: String) : AiResult()
}

/**
 * 멀티 프로바이더 AI 호출.
 *
 * - OpenAI 호환 규격: OpenAI, Azure OpenAI, Ollama, vLLM 등 (Base URL + 모델 + Key)
 * - Google Gemini: generateContent
 * - Anthropic Claude: /v1/messages
 *
 * 시스템 프롬프트는 항상 요청에 강제로 포함된다.
 * 네트워크 호출은 호출한 쪽에서 별도 스레드로 실행해야 한다(블로킹).
 */
object AiClient {

    private const val CONNECT_TIMEOUT_MS = 15_000

    /** 웹 검색(서버측 tool)을 쓰면 응답이 늦어질 수 있어 넉넉히 둔다. */
    private const val READ_TIMEOUT_MS = 60_000
    private const val MAX_HISTORY = 12
    private const val AZURE_API_VERSION = "2024-10-21"

    fun send(profile: AiProfile, messages: List<ChatMessage>): AiResult {
        if (profile.apiKey.isBlank()) return AiResult.Failure("API Key가 설정되지 않았습니다.")
        if (profile.model.isBlank()) return AiResult.Failure("모델명이 설정되지 않았습니다.")

        val trimmed = messages.takeLast(MAX_HISTORY)
        val result = try {
            when (profile.provider) {
                AiSettings.PROVIDER_GEMINI -> sendGemini(profile, trimmed)
                AiSettings.PROVIDER_CLAUDE -> sendClaude(profile, trimmed)
                else -> sendOpenAiCompatible(profile, trimmed)
            }
        } catch (e: IOException) {
            AiResult.Failure("네트워크 오류: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            AiResult.Failure(e.message ?: e.javaClass.simpleName)
        }

        // 오류 본문에 키가 섞여 나오는 경우를 대비해 화면에 보이기 전에 가린다.
        return if (result is AiResult.Failure && profile.apiKey.length > 6) {
            AiResult.Failure(result.message.replace(profile.apiKey, "***"))
        } else {
            result
        }
    }

    // ------------------------------------------------------- OpenAI 호환 규격

    private fun sendOpenAiCompatible(
        profile: AiProfile,
        messages: List<ChatMessage>,
    ): AiResult {
        val base = profile.baseUrl.trim().trimEnd('/')
        if (base.isBlank()) return AiResult.Failure("Base URL이 비어 있습니다.")

        // Azure OpenAI는 경로 규칙(deployments)과 api-key 헤더를 쓴다.
        val isAzure = base.contains("openai.azure.com")
        val url = when {
            base.endsWith("/chat/completions") -> base
            isAzure && base.contains("/deployments/") -> "$base/chat/completions?api-version=$AZURE_API_VERSION"
            isAzure -> "$base/openai/deployments/${profile.model}/chat/completions?api-version=$AZURE_API_VERSION"
            else -> "$base/chat/completions"
        }

        val messageArray = JSONArray()
        messageArray.put(
            JSONObject().put("role", "system").put("content", profile.systemPrompt)
        )
        messages.forEach { message ->
            val attachment = message.attachment
            if (attachment == null) {
                messageArray.put(
                    JSONObject().put("role", message.role).put("content", message.content)
                )
                return@forEach
            }

            // OpenAI 호환 규격: content 를 배열(text + image_url/file)로 보낸다.
            val parts = JSONArray()
                .put(JSONObject().put("type", "text").put("text", message.content))
            if (attachment.isImage) {
                parts.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put(
                            "image_url",
                            JSONObject().put(
                                "url",
                                "data:${attachment.mimeType};base64,${attachment.base64}"
                            )
                        )
                )
            } else {
                // PDF 등 문서는 OpenAI 의 file 파트(data URL)로 보낸다.
                parts.put(
                    JSONObject()
                        .put("type", "file")
                        .put(
                            "file",
                            JSONObject()
                                .put("filename", attachment.fileName)
                                .put(
                                    "file_data",
                                    "data:${attachment.mimeType};base64,${attachment.base64}"
                                )
                        )
                )
            }
            messageArray.put(
                JSONObject().put("role", message.role).put("content", parts)
            )
        }

        val body = JSONObject()
            .put("model", profile.model)
            .put("messages", messageArray)
            .put("temperature", profile.temperature)
            .put("max_tokens", profile.maxTokens)
            .put("stream", false)

        val headers = if (isAzure) {
            mapOf("api-key" to profile.apiKey)
        } else {
            mapOf("Authorization" to "Bearer ${profile.apiKey}")
        }
        val (code, text) = postJson(url, headers, body.toString())
        if (code !in 200..299) return AiResult.Failure(errorText(code, text))

        val content = runCatching {
            JSONObject(text)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .optString("content", "")
        }.getOrNull()

        return content?.takeIf { it.isNotBlank() }?.let { AiResult.Success(it) }
            ?: AiResult.Failure("응답 형식을 해석하지 못했습니다.")
    }

    // ---------------------------------------------------------- Google Gemini

    /**
     * Gemini generateContent 호출.
     *
     * - `contents` 의 각 항목에는 role(`user`/`model`)을 반드시 넣는다(Vertex AI 필수).
     * - AI Studio 주소에서 `AQ.` 키가 거부되면 Vertex AI Express 주소로 1회 폴백한다.
     *   (주소 규칙과 폴백 조건은 [GeminiEndpoints] 참고)
     */
    private fun sendGemini(profile: AiProfile, messages: List<ChatMessage>): AiResult {
        val base = profile.baseUrl.trim().trimEnd('/')
            .ifBlank { AiSettings.DEFAULT_BASE_URL_GEMINI }
        val url = GeminiEndpoints.generateUrl(base, profile.model)

        val contents = JSONArray()
        messages.forEach { message ->
            val parts = JSONArray().put(JSONObject().put("text", message.content))
            message.attachment?.let { attachment ->
                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", attachment.mimeType)
                            .put("data", attachment.base64)
                    )
                )
            }
            contents.put(
                JSONObject()
                    .put("role", if (message.role == "assistant") "model" else "user")
                    .put("parts", parts)
            )
        }

        val body = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", profile.systemPrompt))
                )
            )
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", profile.temperature)
                    .put("maxOutputTokens", profile.maxTokens)
            )

        // Gemini 는 google_search tool 을 주면 모델이 필요할 때 직접 검색해 답한다.
        if (profile.webSearchEnabled) {
            body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        }

        // AI Studio(generativelanguage)·Vertex 모두 API Key 를 헤더로 받는다.
        // (v1.0.5 까지는 헤더 없이 보내 키가 전달되지 않아 401/403 이 났다.)
        val headers = GeminiEndpoints.authHeaders(profile.apiKey)
        val (code, text) = postJson(url, headers, body.toString())
        if (code in 200..299) return parseGeminiAnswer(text)

        // Vertex AI Express(`AQ.`) 키는 AI Studio 주소에서 거부된다 → Vertex 주소로 1회 재시도.
        if (GeminiEndpoints.shouldRetryOnVertexExpress(base, profile.apiKey, code, text)) {
            val vertexUrl = GeminiEndpoints.vertexExpressUrl(profile.model, profile.apiKey)
            val (retryCode, retryText) = postJson(vertexUrl, emptyMap(), body.toString())
            if (retryCode in 200..299) return parseGeminiAnswer(retryText)
            return AiResult.Failure(
                errorText(retryCode, retryText) + " (Vertex AI 폴백 재시도 후)"
            )
        }

        return AiResult.Failure(errorText(code, text))
    }

    private fun parseGeminiAnswer(text: String): AiResult {
        val answer = runCatching {
            val parts = JSONObject(text)
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
            val builder = StringBuilder()
            for (index in 0 until parts.length()) {
                builder.append(parts.getJSONObject(index).optString("text", ""))
            }
            builder.toString()
        }.getOrNull()

        return answer?.takeIf { it.isNotBlank() }?.let { AiResult.Success(it) }
            ?: AiResult.Failure("응답 형식을 해석하지 못했습니다.")
    }

    // -------------------------------------------------------- Anthropic Claude

    private fun sendClaude(profile: AiProfile, messages: List<ChatMessage>): AiResult {
        val base = profile.baseUrl.trim().trimEnd('/')
            .ifBlank { AiSettings.DEFAULT_BASE_URL_CLAUDE }
        val url = if (base.endsWith("/messages")) base else "$base/messages"

        val messageArray = JSONArray()
        messages.forEach { message ->
            val attachment = message.attachment
            if (attachment == null) {
                messageArray.put(
                    JSONObject().put("role", message.role).put("content", message.content)
                )
                return@forEach
            }

            // Claude: content 블록 배열에 image / document 블록을 넣는다.
            val blocks = JSONArray()
            if (message.content.isNotBlank()) {
                blocks.put(JSONObject().put("type", "text").put("text", message.content))
            }
            blocks.put(
                JSONObject()
                    .put("type", if (attachment.isImage) "image" else "document")
                    .put(
                        "source",
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", attachment.mimeType)
                            .put("data", attachment.base64)
                    )
            )
            messageArray.put(
                JSONObject().put("role", message.role).put("content", blocks)
            )
        }

        // Claude(신형 모델)는 temperature 를 받지 않고 deprecated 오류를 낸다.
        // 다른 프로바이더와 달리 이 요청에는 temperature 를 넣지 않는다.
        val body = JSONObject()
            .put("model", profile.model)
            .put("max_tokens", profile.maxTokens)
            .put("system", profile.systemPrompt)
            .put("messages", messageArray)

        // Anthropic 서버측 웹 검색 tool. 검색 결과는 content 의 text 블록으로 돌아온다.
        if (profile.webSearchEnabled) {
            body.put(
                "tools",
                JSONArray().put(
                    JSONObject()
                        .put("type", "web_search_20250305")
                        .put("name", "web_search")
                        .put("max_uses", 3)
                )
            )
        }

        val headers = mapOf(
            "x-api-key" to profile.apiKey,
            "anthropic-version" to "2023-06-01",
        )
        val (code, text) = postJson(url, headers, body.toString())
        if (code !in 200..299) return AiResult.Failure(errorText(code, text))

        val answer = runCatching {
            val blocks = JSONObject(text).getJSONArray("content")
            val builder = StringBuilder()
            for (index in 0 until blocks.length()) {
                val block = blocks.getJSONObject(index)
                if (block.optString("type") == "text") {
                    builder.append(block.optString("text", ""))
                }
            }
            builder.toString()
        }.getOrNull()

        return answer?.takeIf { it.isNotBlank() }?.let { AiResult.Success(it) }
            ?: AiResult.Failure("응답 형식을 해석하지 못했습니다.")
    }

    // ------------------------------------------------------------------ HTTP

    private fun postJson(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): Pair<Int, String> {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }

        return try {
            connection.outputStream.use { stream ->
                stream.write(body.toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** 오류 본문은 길이만 잘라 보여 주고, 사용자가 입력한 내용은 되풀이하지 않는다. */
    private fun errorText(code: Int, body: String): String {
        val snippet = body.replace("\n", " ").take(240)
        return if (snippet.isBlank()) "HTTP $code" else "HTTP $code · $snippet"
    }
}
