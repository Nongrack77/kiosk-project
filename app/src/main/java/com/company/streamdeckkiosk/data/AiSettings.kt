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
 * AI 프로필 한 개.
 *
 * 프로바이더·Base URL·모델·시스템 프롬프트·API Key 를 각각 따로 가진다.
 * 슬롯(버튼)은 [id] 로 프로필을 가리키므로, 슬롯마다 다른 AI 를 배정할 수 있다.
 *
 * apiKey는 SharedPreferences 본문에는 저장하지 않고 [SecretStore]로 암호화해 보관한다.
 */
data class AiProfile(
    val id: String = "",
    val name: String = "",
    val provider: String = AiSettings.PROVIDER_OPENAI,
    val baseUrl: String = "",
    val model: String = "",
    val apiKey: String = "",
    val systemPrompt: String = AiSettings.DEFAULT_SYSTEM_PROMPT,
    val maxTokens: Int = 1024,
    val temperature: Double = 0.2,
    /** Claude·Gemini 프로버이더 서버측 웹 검색 사용 여부(기본 켜짐). */
    val webSearchEnabled: Boolean = true,
) {
    /** 화면에 보여 줄 이름(비어 있으면 프로바이더 기본 이름). */
    val displayName: String
        get() = name.ifBlank { AiSettings.defaultNameFor(provider) }

    fun toJson(includeApiKey: Boolean = false): JSONObject {
        val json = JSONObject()
        json.put("id", id)
        json.put("name", name)
        json.put("provider", provider)
        json.put("baseUrl", baseUrl.ifBlank { AiSettings.baseUrlFor(provider) })
        json.put("model", model.ifBlank { AiSettings.modelFor(provider) })
        json.put("systemPrompt", systemPrompt)
        json.put("maxTokens", maxTokens)
        json.put("temperature", temperature)
        json.put("webSearchEnabled", webSearchEnabled)
        if (includeApiKey && apiKey.isNotBlank()) json.put("apiKey", apiKey)
        return json
    }

    companion object {
        fun fromJson(json: JSONObject): AiProfile {
            val provider = json.optString("provider", AiSettings.PROVIDER_OPENAI)
            val storedModel = json.optString("model", AiSettings.modelFor(provider))
            // 기기에 저장된 퇴역 모델명은 현재 기본 모델로 자동 이관한다.
            val model = AiSettings.migrateRetiredModel(provider, storedModel)
            return AiProfile(
                id = json.optString("id", ""),
                name = json.optString("name", ""),
                provider = provider,
                baseUrl = json.optString("baseUrl", AiSettings.baseUrlFor(provider)),
                model = model,
                apiKey = json.optString("apiKey", ""),
                systemPrompt = json.optString("systemPrompt", AiSettings.DEFAULT_SYSTEM_PROMPT),
                maxTokens = json.optInt("maxTokens", 1024).coerceIn(64, 8192),
                temperature = json.optDouble("temperature", 0.2).coerceIn(0.0, 2.0),
                webSearchEnabled = json.optBoolean("webSearchEnabled", true),
            )
        }
    }
}

/**
 * AI 채팅 설정 묶음.
 *
 * - profiles: 슬롯별로 배정할 수 있는 AI 프로필 목록
 * - keywords/regexes: 사내 공통 DLP 정책(모든 프로필에 똑같이 적용)
 *
 * 예전(단일 AI) 설정 JSON은 불러올 때 프로필 1개로 자동 변환한다.
 */
data class AiSettings(
    val profiles: List<AiProfile> = defaultProfiles(),
    val keywords: List<String> = DEFAULT_KEYWORDS,
    val regexes: List<DlpRule> = DEFAULT_RULES,
    /** 사내 AI 채팅에서 파일·이미지·PDF 첨부를 허용할지(기본 차단). */
    val allowAttachments: Boolean = false,
) {
    /** id 로 프로필을 찾는다. 없으면 null. */
    fun profileById(id: String?): AiProfile? =
        if (id.isNullOrBlank()) null else profiles.firstOrNull { it.id == id }

    /** id 로 프로필을 찾고, 없으면 첫 프로필을 돌려준다(타일이 가리키는 프로필이 지워진 경우 대비). */
    fun profileOrFirst(id: String?): AiProfile? = profileById(id) ?: profiles.firstOrNull()

    /** 지정한 프로필만 바꾼 새 설정. */
    fun withProfile(profile: AiProfile): AiSettings {
        val replaced = profiles.map { if (it.id == profile.id) profile else it }
        val list = if (profiles.any { it.id == profile.id }) replaced else replaced + profile
        return copy(profiles = list)
    }

    /** 프로필을 뺀 새 설정(마지막 1개는 남긴다). */
    fun withoutProfile(id: String): AiSettings =
        if (profiles.size <= 1) this else copy(profiles = profiles.filterNot { it.id == id })

    fun withDlp(keywords: List<String>, regexes: List<DlpRule>): AiSettings =
        copy(keywords = keywords, regexes = regexes)

    fun toJson(includeApiKey: Boolean = false): JSONObject {
        val root = JSONObject()
        root.put("version", VERSION)

        val keywordArray = JSONArray()
        keywords.filter { it.isNotBlank() }.forEach { keywordArray.put(it) }
        root.put("keywords", keywordArray)

        val ruleArray = JSONArray()
        regexes.filter { it.pattern.isNotBlank() }.forEach { ruleArray.put(it.toJson()) }
        root.put("regexes", ruleArray)

        val profileArray = JSONArray()
        profiles.forEach { profileArray.put(it.toJson(includeApiKey)) }
        root.put("profiles", profileArray)
        root.put("allowAttachments", allowAttachments)
        return root
    }

    companion object {
        const val VERSION = 2

        const val PROVIDER_OPENAI = "openai"
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_CLAUDE = "claude"

        const val DEFAULT_BASE_URL_OPENAI = "https://api.openai.com/v1"
        const val DEFAULT_BASE_URL_GEMINI = "https://generativelanguage.googleapis.com/v1beta"
        const val DEFAULT_BASE_URL_CLAUDE = "https://api.anthropic.com/v1"

        const val DEFAULT_MODEL_OPENAI = "gpt-4o-mini"
        const val DEFAULT_MODEL_GEMINI = "gemini-3.8-flash"
        const val DEFAULT_MODEL_CLAUDE = "claude-sonnet-5-5"

        /** 퇴역해서 더 이상 호출할 수 없는 예전 Claude 기본 모델명. */
        val LEGACY_CLAUDE_MODELS = setOf("claude-3-5-sonnet-latest")

        /** 퇴역한 예전 Gemini 기본 모델명(호출 시 `is no longer available`). */
        val LEGACY_GEMINI_MODELS = setOf("gemini-2.0-flash")

        /**
         * 저장된 모델명이 퇴역한 기본값이면 현재 기본 모델명으로 바꾼다.
         * 사용자가 직접 바꿔 넣은 다른 모델명은 그대로 둔다.
         */
        fun migrateRetiredModel(provider: String, storedModel: String): String = when {
            provider == PROVIDER_CLAUDE && storedModel in LEGACY_CLAUDE_MODELS ->
                DEFAULT_MODEL_CLAUDE
            provider == PROVIDER_GEMINI && storedModel in LEGACY_GEMINI_MODELS ->
                DEFAULT_MODEL_GEMINI
            else -> storedModel
        }

        /** 예전 단일 AI 설정을 프로필로 옮길 때 쓰는 id. */
        const val LEGACY_PROFILE_ID = "default"

        val DEFAULT_KEYWORDS = listOf("대외비", "기밀", "극비", "천무", "무유도", "kdi", "지뢰살포기")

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

        /** 프로필 이름을 비워 두었을 때 보여 줄 기본 이름. */
        fun defaultNameFor(provider: String): String = when (provider) {
            PROVIDER_GEMINI -> "Gemini"
            PROVIDER_CLAUDE -> "Claude"
            else -> "ChatGPT (OpenAI)"
        }

        /** 새 프로필 기본값. */
        fun newProfile(
            id: String,
            name: String = "",
            provider: String = PROVIDER_OPENAI,
        ): AiProfile = AiProfile(
            id = id,
            name = name,
            provider = provider,
            baseUrl = baseUrlFor(provider),
            model = modelFor(provider),
            apiKey = "",
            systemPrompt = DEFAULT_SYSTEM_PROMPT,
        )

        /** 관리자 화면에서 고를 수 있는 답변 길이 상한(토큰) 선택지. */
        val MAX_TOKEN_OPTIONS = listOf(512, 1024, 2048, 4096)

        /** 선택지의 기본값(중간값). */
        const val DEFAULT_MAX_TOKENS = 1024

        /**
         * 저장된 maxTokens 값을 가장 가까운 선택지 값으로 맞춘다.
         * 예전 설정이나 다른 기기에서 온 값(64~8192)이 그대로 있어도 스피너가 정상 선택된다.
         * 거리가 같으면 기본값(1024)을 고른다.
         */
        fun nearestMaxTokens(value: Int): Int {
            var best = DEFAULT_MAX_TOKENS
            var bestDistance = Int.MAX_VALUE
            MAX_TOKEN_OPTIONS.forEach { option ->
                val distance = kotlin.math.abs(option - value)
                if (distance < bestDistance ||
                    (distance == bestDistance && option == DEFAULT_MAX_TOKENS)
                ) {
                    best = option
                    bestDistance = distance
                }
            }
            return best
        }

        /** 관리자 화면 기본값: ChatGPT(OpenAI)·Gemini·Claude 3개. */
        fun defaultProfiles(): List<AiProfile> = listOf(
            newProfile("openai", "ChatGPT (OpenAI)", PROVIDER_OPENAI),
            newProfile("gemini", "Gemini", PROVIDER_GEMINI),
            newProfile("claude", "Claude", PROVIDER_CLAUDE),
        )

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

            val profiles = ArrayList<AiProfile>()
            val profileArray = json.optJSONArray("profiles")
            if (profileArray != null) {
                for (index in 0 until profileArray.length()) {
                    val item = profileArray.optJSONObject(index) ?: continue
                    val profile = AiProfile.fromJson(item)
                    profiles.add(
                        if (profile.id.isBlank()) profile.copy(id = "ai-$index") else profile
                    )
                }
            }

            // 예전(단일 AI) 형식: ai 루트에 provider/model/key 가 있던 설정.
            if (profiles.isEmpty()) {
                val legacy = AiProfile.fromJson(json)
                profiles.add(
                    legacy.copy(
                        id = LEGACY_PROFILE_ID,
                        name = legacy.name.ifBlank { defaultNameFor(legacy.provider) },
                        baseUrl = legacy.baseUrl.ifBlank { baseUrlFor(legacy.provider) },
                        model = legacy.model.ifBlank { modelFor(legacy.provider) },
                    )
                )
            }

            return AiSettings(
                profiles = profiles,
                keywords = if (json.has("keywords")) keywords else DEFAULT_KEYWORDS,
                regexes = if (json.has("regexes")) rules else DEFAULT_RULES,
                allowAttachments = json.optBoolean("allowAttachments", false),
            )
        }
    }
}
