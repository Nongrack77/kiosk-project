package com.company.streamdeckkiosk.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.Normalizer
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
     * 금지 키워드와 정규식 규칙을 검사한다.
     *
     * 1) 원문 그대로 검사
     * 2) NFKC 정규화 후 공백·구두점·특수문자·Zero-width 문자를 제거한 압축 문자열로 검사
     * 3) 압축 문자열에서 글자 사이 끼워넣기(`대.외.비`, `안O녕`)까지 검사
     *
     * 내용 자체는 로그에 남기지 않고, 어떤 규칙에 걸렸는지만 기록한다.
     */
    fun inspect(text: String, settings: AiSettings): List<Match> {
        if (text.isBlank()) return emptyList()
        val matches = ArrayList<Match>()

        // 1) 원문 검사
        checkKeywords(text, settings.keywords, matches)
        checkRegexes(text, settings.regexes, matches)

        // 2) 정규화·압축 문자열 검사
        val compactText = compact(text)
        if (compactText.isNotEmpty() && compactText != text.lowercase(Locale.KOREA)) {
            checkKeywords(compactText, settings.keywords.map { compact(it) }, matches)
            checkRegexes(compactText, settings.regexes, matches)
        }

        // 3) 글자 사이 끼워넣기 우회 차단
        checkInsertionBypass(compactText, settings.keywords, matches)

        return matches.distinctBy { it.ruleName }
    }

    private fun checkKeywords(text: String, keywords: List<String>, out: MutableList<Match>) {
        val lowered = text.lowercase(Locale.KOREA)
        keywords
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { keyword ->
                if (lowered.contains(keyword.lowercase(Locale.KOREA))) {
                    out.add(Match(keyword, mask(keyword)))
                }
            }
    }

    private fun checkRegexes(text: String, rules: List<DlpRule>, out: MutableList<Match>) {
        rules.forEach { rule ->
            if (rule.pattern.isBlank()) return@forEach
            val regex = runCatching { Regex(rule.pattern) }.getOrNull() ?: return@forEach
            val found = regex.find(text) ?: return@forEach
            val name = rule.name.ifBlank { rule.pattern }
            out.add(Match(name, mask(found.value)))
        }
    }

    /**
     * `대.?외.?비` 처럼 금지 키워드 글자 사이에 임의의 1글자 이하가 끼어든 경우를 잡는다.
     * (2글자 이상 키워드만 대상, 오탐을 줄이기 위해 `.?` 한 글자까지 허용)
     */
    private fun checkInsertionBypass(
        compactText: String,
        keywords: List<String>,
        out: MutableList<Match>,
    ) {
        if (compactText.isEmpty()) return
        keywords.map { it.trim() }.filter { it.isNotEmpty() }.forEach { keyword ->
            val compactKeyword = compact(keyword)
            if (compactKeyword.length < 2) return@forEach

            val pattern = compactKeyword
                .map { Regex.escape(it.toString()) }
                .joinToString(".?")
            val regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
                ?: return@forEach
            if (regex.containsMatchIn(compactText)) {
                out.add(Match(keyword, mask(keyword)))
            }
        }
    }

    /**
     * NFKC 정규화(전각→반각) 후 공백·제어문자(Zero-width 포함)·구두점·특수문자를 제거한다.
     * 예) "010 1234-5678" → "01012345678", "대 . 외 . 비" → "대외비"
     */
    private fun compact(text: String): String {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.KOREA)
        val builder = StringBuilder(normalized.length)
        normalized.forEach { ch ->
            when {
                ch.isWhitespace() -> Unit
                ch == '\uFEFF' || ch.code in 0x200B..0x200D || ch.code == 0x2060 -> Unit
                Character.isISOControl(ch) -> Unit
                isPunctuationOrSymbol(ch) -> Unit
                else -> builder.append(ch)
            }
        }
        return builder.toString()
    }

    private fun isPunctuationOrSymbol(ch: Char): Boolean = when (Character.getType(ch).toByte()) {
        Character.CONNECTOR_PUNCTUATION,
        Character.DASH_PUNCTUATION,
        Character.START_PUNCTUATION,
        Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION,
        Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION,
        Character.MATH_SYMBOL,
        Character.CURRENCY_SYMBOL,
        Character.MODIFIER_SYMBOL,
        Character.OTHER_SYMBOL
        -> true

        else -> false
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
