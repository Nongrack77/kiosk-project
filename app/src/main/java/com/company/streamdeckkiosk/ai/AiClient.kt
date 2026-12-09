package com.company.streamdeckkiosk.ai

import com.company.streamdeckkiosk.data.AiSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 대화 한 줄. role 은 "user" 또는 "assistant". */
data class ChatMessage(
    val role: String,
    val content: String,
)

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
    private const val READ_TIMEOUT_MS = 90_000
    private const val MAX_HISTORY = 12
    private const val AZURE_API_VERSION = "2024-10-21"

    fun send(settings: AiSettings, messages: List<ChatMessage>): AiResult {
        if (settings.apiKey.isBlank()) return AiResult.Failure("API Key가 설정되지 않았습니다.")
        if (settings.model.isBlank()) return AiResult.Failure("모델명이 설정되지 않았습니다.")

        val trimmed = messages.takeLast(MAX_HISTORY)
        val result = try {
            when (settings.provider) {
                AiSettings.PROVIDER_GEMINI -> sendGemini(settings, trimmed)
                AiSettings.PROVIDER_CLAUDE -> sendClaude(settings, trimmed)
                else -> sendOpenAiCompatible(settings, trimmed)
            }
        } catch (e: IOException) {
            AiResult.Failure("네트워크 오류: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            AiResult.Failure(e.message ?: e.javaClass.simpleName)
        }

        // 오류 본문에 키가 섞여 나오는 경우를 대비해 화면에 보이기 전에 가린다.
        return if (result is AiResult.Failure && settings.apiKey.length > 6) {
            AiResult.Failure(result.message.replace(settings.apiKey, "***"))
        } else {
            result
        }
    }

    // ------------------------------------------------------- OpenAI 호환 규격

    private fun sendOpenAiCompatible(
        settings: AiSettings,
        messages: List<ChatMessage>,
    ): AiResult {
        val base = settings.baseUrl.trim().trimEnd('/')
        if (base.isBlank()) return AiResult.Failure("Base URL이 비어 있습니다.")

        // Azure OpenAI는 경로 규칙(deployments)과 api-key 헤더를 쓴다.
        val isAzure = base.contains("openai.azure.com")
        val url = when {
            base.endsWith("/chat/completions") -> base
            isAzure && base.contains("/deployments/") -> "$base/chat/completions?api-version=$AZURE_API_VERSION"
            isAzure -> "$base/openai/deployments/${settings.model}/chat/completions?api-version=$AZURE_API_VERSION"
            else -> "$base/chat/completions"
        }

        val messageArray = JSONArray()
        messageArray.put(
            JSONObject().put("role", "system").put("content", settings.systemPrompt)
        )
        messages.forEach { message ->
            messageArray.put(
                JSONObject().put("role", message.role).put("content", message.content)
            )
        }

        val body = JSONObject()
            .put("model", settings.model)
            .put("messages", messageArray)
            .put("temperature", settings.temperature)
            .put("max_tokens", settings.maxTokens)
            .put("stream", false)

        val headers = if (isAzure) {
            mapOf("api-key" to settings.apiKey)
        } else {
            mapOf("Authorization" to "Bearer ${settings.apiKey}")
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

    private fun sendGemini(settings: AiSettings, messages: List<ChatMessage>): AiResult {
        val base = settings.baseUrl.trim().trimEnd('/')
            .ifBlank { AiSettings.DEFAULT_BASE_URL_GEMINI }
        val encodedKey = URLEncoder.encode(settings.apiKey, "UTF-8")
        val url = "$base/models/${settings.model}:generateContent?key=$encodedKey"

        val contents = JSONArray()
        messages.forEach { message ->
            contents.put(
                JSONObject()
                    .put("role", if (message.role == "assistant") "model" else "user")
                    .put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", message.content))
                    )
            )
        }

        val body = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", settings.systemPrompt))
                )
            )
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", settings.temperature)
                    .put("maxOutputTokens", settings.maxTokens)
            )

        val (code, text) = postJson(url, emptyMap(), body.toString())
        if (code !in 200..299) return AiResult.Failure(errorText(code, text))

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

    private fun sendClaude(settings: AiSettings, messages: List<ChatMessage>): AiResult {
        val base = settings.baseUrl.trim().trimEnd('/')
            .ifBlank { AiSettings.DEFAULT_BASE_URL_CLAUDE }
        val url = if (base.endsWith("/messages")) base else "$base/messages"

        val messageArray = JSONArray()
        messages.forEach { message ->
            messageArray.put(
                JSONObject().put("role", message.role).put("content", message.content)
            )
        }

        val body = JSONObject()
            .put("model", settings.model)
            .put("max_tokens", settings.maxTokens)
            .put("temperature", settings.temperature)
            .put("system", settings.systemPrompt)
            .put("messages", messageArray)

        val headers = mapOf(
            "x-api-key" to settings.apiKey,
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
