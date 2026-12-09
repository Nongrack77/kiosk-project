package com.company.streamdeckkiosk.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 전송 전 로컬 DLP 검사. 매칭된 규칙 이름을 돌려준다. */
object DlpGuard {

    data class Match(
        val ruleName: String,
        val masked: String,
    )

    /**
     * 금지 키워드와 정규식 규칙을 모두 검사한다.
     * 내용 자체는 로그에 남기지 않고, 어떤 규칙에 걸렸는지만 기록한다.
     */
    fun inspect(text: String, settings: AiSettings): List<Match> {
        if (text.isBlank()) return emptyList()
        val matches = ArrayList<Match>()
        val lowered = text.lowercase(Locale.KOREA)

        settings.keywords
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { keyword ->
                if (lowered.contains(keyword.lowercase(Locale.KOREA))) {
                    matches.add(Match(keyword, mask(keyword)))
                }
            }

        settings.regexes.forEach { rule ->
            if (rule.pattern.isBlank()) return@forEach
            val regex = runCatching { Regex(rule.pattern) }.getOrNull() ?: return@forEach
            val found = regex.find(text) ?: return@forEach
            val name = rule.name.ifBlank { rule.pattern }
            matches.add(Match(name, mask(found.value)))
        }

        return matches
    }

    private fun mask(value: String): String = when {
        value.length <= 2 -> "**"
        else -> value.take(2) + "*".repeat(minOf(4, value.length - 2))
    }
}

/** DLP 차단 감사 로그(시각·매칭 규칙명). 내용은 저장하지 않는다. */
object DlpAuditLog {

    private const val TAG = "DlpAuditLog"
    private const val FILE_NAME = "dlp_audit.log"
    private const val MAX_LINES = 400
    private const val KEEP_LINES = 200

    fun record(context: Context, ruleNames: List<String>, messageLength: Int) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        val line = "$stamp\t${ruleNames.joinToString("|")}\tlen=$messageLength"
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            file.appendText(line + "\n", Charsets.UTF_8)
            trim(file)
        }.onFailure { Log.w(TAG, "감사 로그 기록 실패", it) }
    }

    /** 최근 기록을 최신순으로 돌려준다. */
    fun recent(context: Context, limit: Int = 20): List<String> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines(Charsets.UTF_8).takeLast(limit).reversed()
        }.getOrDefault(emptyList())
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }

    private fun trim(file: File) {
        val lines = file.readLines(Charsets.UTF_8)
        if (lines.size <= MAX_LINES) return
        file.writeText(lines.takeLast(KEEP_LINES).joinToString("\n") + "\n", Charsets.UTF_8)
    }
}
