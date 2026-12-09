package com.company.streamdeckkiosk.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 그리드 한 칸(버튼)의 설정.
 *
 * - type = "app": 설치된 앱 실행
 * - type = "ai_chat": 내장 AI 채팅(DLP) 실행 ([aiProfileId] 로 어떤 AI 를 쓸지 지정)
 *
 * @param packageName 실행할 앱의 패키지 이름.
 * @param label 버튼에 표시할 이름. 비어 있으면 앱 이름(또는 AI 프로필 이름)을 사용.
 * @param color 버튼 배경색 (#RRGGBB 또는 #AARRGGBB).
 * @param aiProfileId ai_chat 타일이 사용할 AI 프로필 id. 비어 있으면 첫 번째 프로필을 쓴다(예전 타일 호환).
 */
data class KioskTile(
    val type: String = TYPE_APP,
    val packageName: String = "",
    val label: String = "",
    val color: String = DEFAULT_COLOR,
    val aiProfileId: String = "",
) {
    val isAiChat: Boolean
        get() = type == TYPE_AI_CHAT

    val isEmpty: Boolean
        get() = if (isAiChat) false else packageName.isBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("package", packageName)
        put("label", label)
        put("color", color)
        if (isAiChat) put("aiProfileId", aiProfileId)
    }

    companion object {
        const val TYPE_APP = "app"
        const val TYPE_AI_CHAT = "ai_chat"

        const val DEFAULT_COLOR = "#FF2B3245"
        const val AI_CHAT_COLOR = "#FF17564A"

        fun app(packageName: String, label: String = "", color: String = DEFAULT_COLOR): KioskTile =
            KioskTile(TYPE_APP, packageName, label, color)

        fun aiChat(
            label: String = "",
            color: String = AI_CHAT_COLOR,
            aiProfileId: String = "",
        ): KioskTile = KioskTile(TYPE_AI_CHAT, "", label, color, aiProfileId)

        fun fromJson(json: JSONObject): KioskTile {
            val type = if (json.optString("type", TYPE_APP) == TYPE_AI_CHAT) TYPE_AI_CHAT else TYPE_APP
            return KioskTile(
                type = type,
                packageName = json.optString("package", ""),
                label = json.optString("label", ""),
                color = json.optString("color", if (type == TYPE_AI_CHAT) AI_CHAT_COLOR else DEFAULT_COLOR),
                aiProfileId = json.optString("aiProfileId", ""),
            )
        }
    }
}

/** 키오스크 동작 옵션. */
data class KioskOptions(
    /** 부팅/앱 업데이트 후 키오스크 화면을 자동으로 띄운다. */
    val bootAutostart: Boolean = true,
    /** 허용 앱을 쓰다가 키오스크 화면을 벗어난 뒤 일정 시간이 지나면 자동 복귀. */
    val idleReturnEnabled: Boolean = false,
    /** 자동 복귀까지의 시간(분). */
    val idleReturnMinutes: Int = 3,
    /** 허용 앱 위에 플로팅 홈 버튼을 띄운다. */
    val floatingHomeEnabled: Boolean = false,
    /** 키오스크 화면이 켜져 있는 동안 화면 꺼짐을 막는다. */
    val keepScreenOn: Boolean = true,
    /** 계정 추가·삭제를 막아 회사 계정만 남도록 고정한다(DISALLOW_MODIFY_ACCOUNTS). */
    val blockAccountChanges: Boolean = true,
    /** 태블릿 식별명. DLP 차단 메일·진단 화면에 표시한다(기본 빈 값). */
    val deviceLabel: String = "",
    /** DLP 차단 시 사내 SMTP 메일로 알린다. */
    val dlpAlertEnabled: Boolean = false,
    /** 사내 SMTP 서버 주소(기본 빈 값, 관리자 UI·QR 로만 주입). */
    val smtpHost: String = "",
    /** 사내 SMTP 포트(기본 25). */
    val smtpPort: Int = 25,
    /** 보내는 사람 주소(기본 빈 값). */
    val smtpFrom: String = "",
    /** 받는 사람 주소. 쉼표로 여러 명 지정 가능(기본 빈 값). */
    val smtpTo: String = "",
    /** 차단 메일에 사용자가 입력한 질문 일부를 함께 담는다(기본 꺼짐). */
    val includePromptInAlert: Boolean = false,
    /** 시작 시 자동 업데이트 확인(6시간 쿨다운). */
    val autoUpdateEnabled: Boolean = true,
    /** 업데이트 정보 JSON 주소. */
    val updateCheckUrl: String = DEFAULT_UPDATE_CHECK_URL,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("bootAutostart", bootAutostart)
        put("idleReturnEnabled", idleReturnEnabled)
        put("idleReturnMinutes", idleReturnMinutes)
        put("floatingHomeEnabled", floatingHomeEnabled)
        put("keepScreenOn", keepScreenOn)
        put("blockAccountChanges", blockAccountChanges)
        put("deviceLabel", deviceLabel)
        put("dlpAlertEnabled", dlpAlertEnabled)
        put("smtpHost", smtpHost)
        put("smtpPort", smtpPort)
        put("smtpFrom", smtpFrom)
        put("smtpTo", smtpTo)
        put("includePromptInAlert", includePromptInAlert)
        put("autoUpdateEnabled", autoUpdateEnabled)
        put("updateCheckUrl", updateCheckUrl)
    }

    companion object {
        /** 갱신 확인 기본 주소(공개 저장소의 버전 파일). */
        const val DEFAULT_UPDATE_CHECK_URL =
            "https://raw.githubusercontent.com/Nongrack77/kiosk-project/main/apk/version.json"

        fun fromJson(json: JSONObject?): KioskOptions {
            if (json == null) return KioskOptions()
            return KioskOptions(
                bootAutostart = json.optBoolean("bootAutostart", true),
                idleReturnEnabled = json.optBoolean("idleReturnEnabled", false),
                idleReturnMinutes = json.optInt("idleReturnMinutes", 3).coerceIn(1, 120),
                floatingHomeEnabled = json.optBoolean("floatingHomeEnabled", false),
                keepScreenOn = json.optBoolean("keepScreenOn", true),
                blockAccountChanges = json.optBoolean("blockAccountChanges", true),
                deviceLabel = json.optString("deviceLabel", ""),
                dlpAlertEnabled = json.optBoolean("dlpAlertEnabled", false),
                smtpHost = json.optString("smtpHost", ""),
                smtpPort = json.optInt("smtpPort", 25).coerceIn(1, 65535),
                smtpFrom = json.optString("smtpFrom", ""),
                smtpTo = json.optString("smtpTo", ""),
                includePromptInAlert = json.optBoolean("includePromptInAlert", false),
                autoUpdateEnabled = json.optBoolean("autoUpdateEnabled", true),
                updateCheckUrl = json.optString("updateCheckUrl", DEFAULT_UPDATE_CHECK_URL)
                    .ifBlank { DEFAULT_UPDATE_CHECK_URL },
            )
        }
    }
}

/**
 * 키오스크 전체 설정: 그리드 행/열, 슬롯 목록, 옵션, AI DLP 설정.
 * 50대를 한 번에 세팅할 수 있도록 JSON 한 장으로 내보내고 불러온다.
 */
data class KioskConfig(
    val rows: Int = 2,
    val cols: Int = 3,
    val tiles: List<KioskTile> = emptyList(),
    val options: KioskOptions = KioskOptions(),
    val ai: AiSettings = AiSettings(),
) {
    /** 행 × 열로 정해지는 실제 칸 수 (1~9). */
    val slotCount: Int
        get() = (rows * cols).coerceIn(1, MAX_SLOTS)

    fun tileAt(slot: Int): KioskTile = tiles.getOrNull(slot) ?: KioskTile()

    /** 행/열을 1~3, 슬롯 개수를 1~9로 맞춘 설정을 돌려준다. */
    fun normalized(): KioskConfig {
        val newRows = rows.coerceIn(1, MAX_ROWS)
        val newCols = cols.coerceIn(1, MAX_COLS)
        val count = newRows * newCols
        val resized = ArrayList<KioskTile>(count)
        for (index in 0 until count) {
            resized.add(tiles.getOrNull(index) ?: KioskTile())
        }
        return copy(rows = newRows, cols = newCols, tiles = resized)
    }

    /** 지정한 칸만 바꾼 새 설정. */
    fun withTile(slot: Int, tile: KioskTile): KioskConfig {
        if (slot !in 0 until slotCount) return this
        val list = ArrayList(tiles)
        while (list.size <= slot) list.add(KioskTile())
        list[slot] = tile
        return copy(tiles = list).normalized()
    }

    /** 이 타일이 쓸 AI 프로필(없으면 첫 프로필). */
    fun aiProfileFor(tile: KioskTile): AiProfile? = ai.profileOrFirst(tile.aiProfileId)

    /** 중복 없이, 실제로 설치된 허용 패키지 목록 (내장 AI 채팅 타일은 제외). */
    fun allowedPackages(): List<String> =
        tiles.filter { !it.isAiChat }
            .map { it.packageName }
            .filter { it.isNotBlank() }
            .distinct()

    fun toJson(includeApiKey: Boolean = false): JSONObject {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("grid", JSONObject().put("rows", rows).put("cols", cols))

        val tileArray = JSONArray()
        tiles.forEachIndexed { index, tile ->
            if (!tile.isEmpty) {
                tileArray.put(
                    JSONObject().apply {
                        put("slot", index)
                        put("type", tile.type)
                        put("package", tile.packageName)
                        put("label", tile.label)
                        put("color", tile.color)
                        if (tile.isAiChat) put("aiProfileId", tile.aiProfileId)
                    }
                )
            }
        }
        root.put("tiles", tileArray)
        root.put("options", options.toJson())
        root.put("ai", ai.toJson(includeApiKey))
        return root
    }

    fun toJsonString(pretty: Boolean = true, includeApiKey: Boolean = false): String =
        if (pretty) toJson(includeApiKey).toString(2) else toJson(includeApiKey).toString()

    companion object {
        const val VERSION = 2
        const val MAX_ROWS = 3
        const val MAX_COLS = 3
        const val MAX_SLOTS = MAX_ROWS * MAX_COLS

        /** 저장된 문자열 → 설정. 형식이 깨졌으면 기본값. */
        fun fromJson(text: String?): KioskConfig {
            return fromJsonOrNull(text) ?: KioskConfig().normalized()
        }

        /** 형식이 깨졌으면 null (불러오기 검증용). */
        fun fromJsonOrNull(text: String?): KioskConfig? {
            if (text.isNullOrBlank()) return null
            return try {
                fromJson(JSONObject(text))
            } catch (e: Exception) {
                null
            }
        }

        fun fromJson(root: JSONObject): KioskConfig {
            val grid = root.optJSONObject("grid")
            val rows = grid?.optInt("rows", 2) ?: root.optInt("rows", 2)
            val cols = grid?.optInt("cols", 3) ?: root.optInt("cols", 3)
            val count = rows.coerceIn(1, MAX_ROWS) * cols.coerceIn(1, MAX_COLS)

            val tiles = MutableList(count) { KioskTile() }
            val array = root.optJSONArray("tiles") ?: JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val slot = item.optInt("slot", index)
                if (slot in 0 until count) {
                    tiles[slot] = KioskTile.fromJson(item)
                }
            }

            return KioskConfig(
                rows = rows,
                cols = cols,
                tiles = tiles,
                options = KioskOptions.fromJson(root.optJSONObject("options")),
                ai = AiSettings.fromJson(root.optJSONObject("ai")),
            ).normalized()
        }
    }
}
