package com.company.streamdeckkiosk.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI 프로필(멀티 AI) 설정의 저장/복원·호환성 테스트. */
class AiProfileConfigTest {

    @Test
    fun geminiDefaultsToLatestModelAndMigratesRetired() {
        // v1.0.5: 실기기에서 퇴역한 gemini-2.0-flash → gemini-3.8-flash.
        assertEquals("gemini-3.8-flash", AiSettings.DEFAULT_MODEL_GEMINI)
        assertEquals(
            "gemini-3.8-flash",
            AiSettings().profiles.first { it.provider == AiSettings.PROVIDER_GEMINI }.model,
        )

        // 기기에 저장된 퇴역 모델명은 기본값으로 이관된다.
        val retired = JSONObject()
            .put("id", "gemini")
            .put("name", "Gemini")
            .put("provider", AiSettings.PROVIDER_GEMINI)
            .put("model", "gemini-2.0-flash")
        assertEquals(
            AiSettings.DEFAULT_MODEL_GEMINI,
            AiProfile.fromJson(retired).model,
        )

        // 사용자가 직접 고른 다른 모델명은 그대로 둔다.
        assertEquals(
            "gemini-2.5-pro",
            AiSettings.migrateRetiredModel(AiSettings.PROVIDER_GEMINI, "gemini-2.5-pro"),
        )
        // 다른 프로바이더의 모델명은 건드리지 않는다.
        assertEquals(
            "gemini-2.0-flash",
            AiSettings.migrateRetiredModel(AiSettings.PROVIDER_OPENAI, "gemini-2.0-flash"),
        )
    }

    @Test
    fun defaultConfigHasThreeProfiles() {
        val ai = AiSettings()
        assertEquals(3, ai.profiles.size)
        assertEquals("ChatGPT (OpenAI)", ai.profiles[0].displayName)
        assertEquals("Gemini", ai.profiles[1].displayName)
        assertEquals("Claude", ai.profiles[2].displayName)
        assertEquals(AiSettings.DEFAULT_MODEL_CLAUDE, ai.profiles[2].model)
        assertEquals(AiSettings.PROVIDER_CLAUDE, ai.profiles[2].provider)
    }

    @Test
    fun profilesRoundTripWithKeys() {
        val config = KioskConfig(
            ai = AiSettings(
                profiles = listOf(
                    AiProfile(id = "a", name = "영업용 GPT", provider = AiSettings.PROVIDER_OPENAI,
                        baseUrl = AiSettings.DEFAULT_BASE_URL_OPENAI, model = "gpt-4o-mini",
                        apiKey = "sk-test-1", systemPrompt = "프롬프트1"),
                    AiProfile(id = "b", name = "개발용 Claude", provider = AiSettings.PROVIDER_CLAUDE,
                        baseUrl = AiSettings.DEFAULT_BASE_URL_CLAUDE, model = "claude-sonnet-5-5",
                        apiKey = "sk-test-2", systemPrompt = "프롬프트2"),
                ),
                keywords = listOf("대외비", "극비"),
                regexes = listOf(DlpRule("사내코드", "PRJ-\\d{4}")),
            )
        )

        val json = config.toJson(includeApiKey = true)
        assertEquals(2, json.getJSONObject("ai").getJSONArray("profiles").length())
        assertEquals("sk-test-1", json.getJSONObject("ai").getJSONArray("profiles")
            .getJSONObject(0).getString("apiKey"))

        val restored = KioskConfig.fromJson(json)
        assertEquals(2, restored.ai.profiles.size)
        assertEquals("영업용 GPT", restored.ai.profiles[0].name)
        assertEquals("sk-test-2", restored.ai.profiles[1].apiKey)
        assertEquals("claude-sonnet-5-5", restored.ai.profiles[1].model)
        assertEquals(listOf("대외비", "극비"), restored.ai.keywords)
        assertEquals("PRJ-\\d{4}", restored.ai.regexes[0].pattern)
    }

    @Test
    fun keysAreOmittedWhenNotRequested() {
        val config = KioskConfig(
            ai = AiSettings(
                profiles = listOf(AiProfile(id = "a", name = "A", apiKey = "secret-key")),
            )
        )
        val json = config.toJson(includeApiKey = false)
        val profile = json.getJSONObject("ai").getJSONArray("profiles").getJSONObject(0)
        assertNull(profile.optString("apiKey", null))
    }

    @Test
    fun legacySingleAiJsonBecomesOneProfile() {
        // v1.0.0 형식: ai 루트에 provider/model/apiKey/systemPrompt
        val legacy = JSONObject(
            """
            {
              "version": 1,
              "ai": {
                "provider": "claude",
                "baseUrl": "https://api.anthropic.com/v1",
                "model": "claude-3-5-sonnet-latest",
                "apiKey": "old-key",
                "systemPrompt": "예전 프롬프트",
                "keywords": ["대외비"],
                "regexes": [{"name":"사내코드","pattern":"PRJ-\\d{4}"}]
              }
            }
            """.trimIndent()
        )

        val config = KioskConfig.fromJson(legacy)
        assertEquals(1, config.ai.profiles.size)
        val profile = config.ai.profiles[0]
        assertEquals(AiSettings.LEGACY_PROFILE_ID, profile.id)
        assertEquals("old-key", profile.apiKey)
        // 퇴역 모델명은 새 기본 모델로 이관된다.
        assertEquals(AiSettings.DEFAULT_MODEL_CLAUDE, profile.model)
        assertEquals(listOf("대외비"), config.ai.keywords)
    }

    @Test
    fun tileRemembersProfileId() {
        val tile = KioskTile.aiChat(aiProfileId = "b")
        val json = KioskTile.fromJson(JSONObject(tile.toJson().toString()))
        assertEquals("b", json.aiProfileId)
        assertTrue(json.isAiChat)
    }

    @Test
    fun tileWithoutProfileIdFallsBackToFirstProfile() {
        val config = KioskConfig(
            tiles = listOf(KioskTile.aiChat()),
        )
        val tile = config.tileAt(0)
        assertNotNull(config.aiProfileFor(tile))
        assertEquals(config.ai.profiles.first().id, config.aiProfileFor(tile)?.id)
    }

    @Test
    fun deletedProfileIdFallsBackToFirstProfile() {
        val config = KioskConfig(tiles = listOf(KioskTile.aiChat(aiProfileId = "gone")))
        assertEquals(config.ai.profiles.first().id, config.aiProfileFor(config.tileAt(0))?.id)
    }

    @Test
    fun lastProfileCannotBeRemoved() {
        val ai = AiSettings(profiles = listOf(AiProfile(id = "only", name = "Only")))
        assertEquals(1, ai.withoutProfile("only").profiles.size)
    }

    @Test
    fun profileCanBeAddedAndRemoved() {
        val ai = AiSettings()
        val added = ai.withProfile(AiSettings.newProfile("x", "새 프로필"))
        assertEquals(4, added.profiles.size)
        assertEquals("새 프로필", added.profileById("x")?.name)
        assertEquals(3, added.withoutProfile("x").profiles.size)
        assertNull(added.withoutProfile("x").profileById("x"))
    }

    @Test
    fun tileProfileIdSurvivesConfigJson() {
        val config = KioskConfig(
            tiles = listOf(
                KioskTile.aiChat(aiProfileId = "gemini"),
                KioskTile.app("com.android.chrome"),
            ),
        )
        val restored = KioskConfig.fromJson(config.toJson())
        assertEquals("gemini", restored.tileAt(0).aiProfileId)
        assertEquals("com.android.chrome", restored.tileAt(1).packageName)
    }

    @Test
    fun maxTokensOptionsAndNearest() {
        assertEquals(listOf(512, 1024, 2048, 4096), AiSettings.MAX_TOKEN_OPTIONS)
        assertEquals(512, AiSettings.nearestMaxTokens(64))
        assertEquals(512, AiSettings.nearestMaxTokens(512))
        // 선택지 사이 값은 가장 가까운 쪽으로, 거리가 같으면 기본값(1024).
        assertEquals(1024, AiSettings.nearestMaxTokens(768))
        assertEquals(1024, AiSettings.nearestMaxTokens(1024))
        assertEquals(2048, AiSettings.nearestMaxTokens(1600))
        assertEquals(4096, AiSettings.nearestMaxTokens(8192))
    }

    @Test
    fun webSearchDefaultsOnAndRoundTrips() {        val profile = AiProfile(id = "c", name = "Claude", provider = AiSettings.PROVIDER_CLAUDE)
        assertTrue(profile.webSearchEnabled)

        val config = KioskConfig(
            ai = AiSettings(profiles = listOf(profile.copy(webSearchEnabled = false))),
        )
        val restored = KioskConfig.fromJson(config.toJson())
        assertEquals(false, restored.ai.profiles[0].webSearchEnabled)

        // 예전 저장 JSON(필드 없음)은 켜짐으로 읽힌다.
        val legacyJson = JSONObject().put("id", "old").put("name", "Old")
        assertTrue(AiProfile.fromJson(legacyJson).webSearchEnabled)
    }

    @Test
    fun attachmentsBlockedByDefaultAndRoundTrip() {
        // 기본은 첨부 차단.
        assertEquals(false, AiSettings().allowAttachments)

        val config = KioskConfig(ai = AiSettings(allowAttachments = true))
        val json = config.toJson()
        assertTrue(json.getJSONObject("ai").getBoolean("allowAttachments"))
        assertTrue(KioskConfig.fromJson(json).ai.allowAttachments)

        // 예전 저장 JSON(필드 없음)은 차단으로 읽힌다.
        val legacyJson = JSONObject("""{"version":2,"keywords":["대외비"]}""")
        assertEquals(false, AiSettings.fromJson(legacyJson).allowAttachments)
    }

    @Test
    fun defaultKeywordsIncludeDefenseTerms() {
        assertEquals(
            listOf("대외비", "기밀", "극비", "천무", "무유도", "kdi", "지뢰살포기"),
            AiSettings.DEFAULT_KEYWORDS,
        )
        // 기본 설정에는 새 키워드가 포함되고, DLP 검사에서 잡힌다.
        val defaultAi = AiSettings()
        val matches = DlpGuard.inspect("천무 운용 계획", defaultAi)
        assertTrue(matches.isNotEmpty())
    }
}
