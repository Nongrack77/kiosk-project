package com.company.streamdeckkiosk.data

import org.json.JSONArray
import org.json.JSONObject

/** DLP 정규식 규칙 한 개. */
data class DlpRule(
    val name: String = "",
    val pattern: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("pattern", pattern)
    }

    companion object {
        fun fromJson(json: JSONObject): DlpRule = DlpRule(
            name = json.optString("name", ""),
            pattern = json.optString("pattern", ""),
        )
    }
}

/**
 * 내장 AI 채팅(AI DLP) 설정.
 *
 * - provider/baseUrl/model/apiKey: 관리자가 지정하는 멀티 프로바이더 정보
 * - systemPrompt: 모든 요청에 강제로 포함되는 시스템 프롬프트(사용자 화면 비노출)
 * - keywords/regexes: 전송 전 로컬 DLP 검사 규칙
 *
 * apiKey는 SharedPreferences 본문에는 저장하지 않고 [SecretStore]로 암호화해 보관한다.
 */
data class AiSettings(
    val provider: String = PROVIDER_OPENAI,
    val baseUrl: String = DEFAULT_BASE_URL_OPENAI,
    val model: String = DEFAULT_MODEL_OPENAI,
    val apiKey: String = "",
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val maxTokens: Int = 1024,
    val temperature: Double = 0.2,
    val keywords: List<String> = DEFAULT_KEYWORDS,
    val regexes: List<DlpRule> = DEFAULT_RULES,
) {
    fun toJson(includeApiKey: Boolean = false): JSONObject {
        val root = JSONObject()
        root.put("provider", provider)
        root.put("baseUrl", baseUrl)
        root.put("model", model)
        if (includeApiKey && apiKey.isNotBlank()) root.put("apiKey", apiKey)
        root.put("systemPrompt", systemPrompt)
        root.put("maxTokens", maxTokens)
        root.put("temperature", temperature)

        val keywordArray = JSONArray()
        keywords.filter { it.isNotBlank() }.forEach { keywordArray.put(it) }
        root.put("keywords", keywordArray)

        val ruleArray = JSONArray()
        regexes.filter { it.pattern.isNotBlank() }.forEach { ruleArray.put(it.toJson()) }
        root.put("regexes", ruleArray)
        return root
    }

    companion object {
        const val PROVIDER_OPENAI = "openai"
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_CLAUDE = "claude"

        const val DEFAULT_BASE_URL_OPENAI = "https://api.openai.com/v1"
        const val DEFAULT_BASE_URL_GEMINI = "https://generativelanguage.googleapis.com/v1beta"
        const val DEFAULT_BASE_URL_CLAUDE = "https://api.anthropic.com/v1"

        const val DEFAULT_MODEL_OPENAI = "gpt-4o-mini"
        const val DEFAULT_MODEL_GEMINI = "gemini-2.0-flash"
        const val DEFAULT_MODEL_CLAUDE = "claude-3-5-sonnet-latest"

        val DEFAULT_KEYWORDS = listOf("대외비", "기밀", "극비")

        val DEFAULT_RULES = listOf(
            DlpRule("주민등록번호", """\d{6}-?[1-4]\d{6}"""),
            DlpRule("휴대폰번호", """01[016789]-?\d{3,4}-?\d{4}"""),
            DlpRule("카드번호", """\d{4}-?\d{4}-?\d{4}-?\d{4}"""),
            DlpRule("사업자등록번호", """\d{3}-?\d{2}-?\d{5}"""),
        )

        const val DEFAULT_SYSTEM_PROMPT =
            "당신은 사내 업무를 돕는 AI 비서입니다. 다음 규칙을 반드시 지키세요.\n" +
                "1) 확인되지 않은 사실은 추측이라고 분명히 밝힙니다.\n" +
                "2) 주민등록번호·계좌번호·연락처 같은 개인정보를 요구하거나 다시 출력하지 않습니다.\n" +
                "3) '대외비'로 표시된 내용을 외부 공개용 문안으로 바꿔 주지 않습니다.\n" +
                "4) 답변은 간결한 한국어로 작성합니다."

        fun baseUrlFor(provider: String): String = when (provider) {
            PROVIDER_GEMINI -> DEFAULT_BASE_URL_GEMINI
            PROVIDER_CLAUDE -> DEFAULT_BASE_URL_CLAUDE
            else -> DEFAULT_BASE_URL_OPENAI
        }

        fun modelFor(provider: String): String = when (provider) {
            PROVIDER_GEMINI -> DEFAULT_MODEL_GEMINI
            PROVIDER_CLAUDE -> DEFAULT_MODEL_CLAUDE
            else -> DEFAULT_MODEL_OPENAI
        }

        fun fromJson(json: JSONObject?): AiSettings {
            if (json == null) return AiSettings()

            val keywords = ArrayList<String>()
            val keywordArray = json.optJSONArray("keywords")
            if (keywordArray != null) {
                for (index in 0 until keywordArray.length()) {
                    keywordArray.optString(index, "").takeIf { it.isNotBlank() }?.let { keywords.add(it) }
                }
            }

            val rules = ArrayList<DlpRule>()
            val ruleArray = json.optJSONArray("regexes")
            if (ruleArray != null) {
                for (index in 0 until ruleArray.length()) {
                    val item = ruleArray.optJSONObject(index) ?: continue
                    if (item.optString("pattern", "").isNotBlank()) {
                        rules.add(DlpRule.fromJson(item))
                    }
                }
            }

            val provider = json.optString("provider", PROVIDER_OPENAI)
            return AiSettings(
                provider = provider,
                baseUrl = json.optString("baseUrl", baseUrlFor(provider)),
                model = json.optString("model", modelFor(provider)),
                apiKey = json.optString("apiKey", ""),
                systemPrompt = json.optString("systemPrompt", DEFAULT_SYSTEM_PROMPT),
                maxTokens = json.optInt("maxTokens", 1024).coerceIn(64, 8192),
                temperature = json.optDouble("temperature", 0.2).coerceIn(0.0, 2.0),
                keywords = if (json.has("keywords")) keywords else DEFAULT_KEYWORDS,
                regexes = if (json.has("regexes")) rules else DEFAULT_RULES,
            )
        }
    }
}
