package com.company.streamdeckkiosk.alert

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * DLP 로 차단된 요청을 사내 SMTP 메일로 알리는 발신기.
 *
 * 외부 라이브러리 없이 순수 `java.net.Socket` 으로 SMTP 대화(EHLO/HELO → MAIL FROM →
 * RCPT TO → DATA → QUIT)를 직접 한다. 연결·읽기 타임아웃은 모두 10초이며, 실패해도
 * 예외를 밖으로 던지지 않고 [SmtpSendResult] 로 돌려줘 채팅 화면이 막히지 않게 한다.
 *
 * 서버 주소·계정·수신 주소는 앱에 하드코딩하지 않는다. 관리자 화면 입력 또는 QR
 * 프로비저닝 번들([com.company.streamdeckkiosk.data.KioskOptions])로만 들어온다.
 */
class SmtpAlertSender(
    private val connectTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
) {

    /** 메일 한 통을 보낸다. 실패해도 예외 대신 결과를 돌려준다. */
    fun send(
        host: String,
        port: Int,
        from: String,
        to: String,
        alert: DlpAlert,
    ): SmtpSendResult {
        val server = host.trim()
        val sender = from.trim()
        val recipients = parseRecipients(to)
        if (server.isEmpty()) return SmtpSendResult(false, "SMTP 서버 주소가 비어 있습니다.")
        if (sender.isEmpty()) return SmtpSendResult(false, "보내는 사람 주소가 비어 있습니다.")
        if (recipients.isEmpty()) return SmtpSendResult(false, "받는 사람 주소가 비어 있습니다.")
        if (port !in 1..65535) return SmtpSendResult(false, "SMTP 포트가 올바르지 않습니다: $port")

        return try {
            sendMail(server, port, sender, recipients, alert)
            Log.i(TAG, "DLP 차단 알림 메일을 보냈습니다. (${recipients.size}명)")
            SmtpSendResult(true, "메일을 보냈습니다. (${recipients.joinToString(", ")})")
        } catch (t: Throwable) {
            val reason = "${t.javaClass.simpleName}: ${t.message ?: "메시지 없음"}"
            Log.w(TAG, "DLP 차단 알림 메일 발송 실패: $server:$port — $reason", t)
            SmtpSendResult(false, "메일 발송 실패 · $reason")
        }
    }

    // ------------------------------------------------------------- SMTP 대화

    private fun sendMail(
        host: String,
        port: Int,
        from: String,
        recipients: List<String>,
        alert: DlpAlert,
    ) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
            val writer = socket.getOutputStream()

            expect(readReply(reader), 220, "서버 인사")

            val heloName = localHostName()
            var hello = command(reader, writer, "EHLO $heloName")
            if (hello.code != 250) {
                hello = command(reader, writer, "HELO $heloName")
            }
            expect(hello, 250, "EHLO/HELO")

            expect(command(reader, writer, "MAIL FROM:<$from>"), 250, "MAIL FROM")
            recipients.forEach { recipient ->
                val reply = command(reader, writer, "RCPT TO:<$recipient>")
                if (reply.code !in 250..251) {
                    throw SmtpException("RCPT TO <$recipient> 거부: ${reply.code} ${reply.summary()}")
                }
            }

            expect(command(reader, writer, "DATA"), 354, "DATA")
            writeData(writer, buildMessage(alert, from, recipients))
            expect(readReply(reader), 250, "메일 본문")

            runCatching {
                sendLine(writer, "QUIT")
                readReply(reader)
            }
        }
    }

    private fun command(
        reader: BufferedReader,
        writer: OutputStream,
        line: String,
    ): Reply {
        if (line.startsWith("EHLO") || line.startsWith("HELO") ||
            line.startsWith("MAIL") || line.startsWith("RCPT") || line == "DATA"
        ) {
            Log.d(TAG, "C: ${line.substringBefore(":<")}")
        }
        sendLine(writer, line)
        return readReply(reader)
    }

    private fun sendLine(writer: OutputStream, line: String) {
        writer.write((line + CRLF).toByteArray(Charsets.UTF_8))
        writer.flush()
    }

    /** 본문을 보내고 마침표 한 줄로 끝낸다. 줄 맨 앞의 `.` 은 하나 더 붙여 이스케이프한다. */
    private fun writeData(writer: OutputStream, message: String) {
        val escaped = message.lines().joinToString(CRLF) { line ->
            if (line.startsWith(".")) ".$line" else line
        }
        writer.write((escaped + CRLF + "." + CRLF).toByteArray(Charsets.UTF_8))
        writer.flush()
    }

    /** 여러 줄 응답(`250-...` 다음 `250 ...`)을 마지막 줄까지 읽는다. */
    private fun readReply(reader: BufferedReader): Reply {
        val first = reader.readLine() ?: throw SmtpException("서버가 응답 없이 연결을 닫았습니다.")
        val code = first.take(3).toIntOrNull()
            ?: throw SmtpException("SMTP 응답 형식이 아닙니다: $first")
        val lines = ArrayList<String>()
        lines.add(first)
        if (first.length > 3 && first[3] == '-') {
            while (true) {
                val line = reader.readLine() ?: throw SmtpException("SMTP 응답이 중간에 끊겼습니다.")
                lines.add(line)
                if (line.length > 3 && line[3] == ' ') break
                if (line.length == 3) break
            }
        }
        return Reply(code, lines)
    }

    private fun expect(reply: Reply, expected: Int, step: String) {
        // 250 대신 2xx 계열이면 허용한다(서버마다 251·252 를 쓰기도 한다).
        val ok = if (expected == 250) reply.code in 200..299 else reply.code == expected
        if (!ok) throw SmtpException("$step 실패: ${reply.code} ${reply.summary()}")
    }

    private fun localHostName(): String =
        runCatching { InetAddress.getLocalHost().hostName }.getOrNull()
            ?.takeIf { it.isNotBlank() && !it.contains(' ') }
            ?: DEFAULT_HELO_NAME

    // ------------------------------------------------------------- 메일 내용

    /**
     * 메일 원문(헤더 + Base64 본문)을 만든다. 순수 함수라 단위 테스트에서 그대로 검증한다.
     *
     * 제목은 RFC 2047(`=?UTF-8?B?...?=`)로, 본문은 `Content-Transfer-Encoding: base64` 로
     * 인코딩해 한글·특수문자가 7bit SMTP 경로에서 깨지지 않게 한다.
     */
    fun buildMessage(alert: DlpAlert, from: String, recipients: List<String>): String {
        val subject = "[$SUBJECT_TAG] DLP 차단 알림 · ${alert.deviceLabelOrSerial()}"
        val headers = buildString {
            append("From: ").append(from).append(CRLF)
            append("To: ").append(recipients.joinToString(", ")).append(CRLF)
            append("Subject: =?UTF-8?B?")
                .append(base64(subject.toByteArray(Charsets.UTF_8)))
                .append("?=").append(CRLF)
            append("Date: ").append(httpDate()).append(CRLF)
            append("MIME-Version: 1.0").append(CRLF)
            append("Content-Type: text/plain; charset=UTF-8").append(CRLF)
            append("Content-Transfer-Encoding: base64").append(CRLF)
            append(CRLF)
        }
        return headers + wrapBase64(alert.toBody().toByteArray(Charsets.UTF_8))
    }

    private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** MIME 본문은 76자마다 줄을 바꾼다. */
    private fun wrapBase64(bytes: ByteArray): String {
        val encoded = base64(bytes)
        val out = StringBuilder()
        var index = 0
        while (index < encoded.length) {
            val end = minOf(index + 76, encoded.length)
            out.append(encoded, index, end).append(CRLF)
            index = end
        }
        return out.toString()
    }

    companion object {
        private const val TAG = "SmtpAlertSender"
        private const val CRLF = "\r\n"
        private const val DEFAULT_TIMEOUT_MS = 10_000
        private const val DEFAULT_HELO_NAME = "kiosk-tablet"
        private const val SUBJECT_TAG = "Kdind Kiosk"

        /** 받는 사람 문자열(쉼표·세미콜론·줄바꿈 구분)을 주소 목록으로 바꾼다. */
        fun parseRecipients(raw: String): List<String> =
            raw.split(',', ';', '\n', '\r')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        /** 지금 시각을 `yyyy-MM-dd HH:mm:ss` 로. */
        fun nowStamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA)
            .format(Date())

        /** RFC 1123 형식 Date 헤더 값. */
        fun httpDate(date: Date = Date()): String =
            SimpleDateFormat("EEE, d MMM yyyy HH:mm:ss Z", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Seoul")
            }.format(date)

        /**
         * 기기 일련번호. Device Owner 여도 `Build.getSerial()` 은 권한이 없으면 예외를 던지므로
         * 실패하면 `"unknown"` 을 쓴다. (권한이 없을 때의 예외를 runCatching 이 받아 준다)
         */
        @SuppressLint("MissingPermission")
        fun deviceSerial(): String = runCatching {
            Build.getSerial()?.takeIf { it.isNotBlank() && it != Build.UNKNOWN }.orEmpty()
        }.getOrDefault("").takeIf { it.isNotBlank() } ?: UNKNOWN_SERIAL

        /** 기기 모델명. 단위 테스트(JVM)에서는 null 이라 "unknown". */
        fun deviceModel(): String =
            runCatching { Build.MODEL }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"

        const val UNKNOWN_SERIAL = "unknown"

        /** 질문 일부를 메일에 담을 때 자르는 길이. */
        const val PROMPT_EXCERPT_LIMIT = 200
    }
}

/** DLP 차단 한 건의 메일 내용. */
data class DlpAlert(
    /** 발생 시각(`yyyy-MM-dd HH:mm:ss`). */
    val occurredAt: String,
    /** 관리자가 붙인 태블릿 식별명(비었으면 일련번호로 대신한다). */
    val deviceLabel: String,
    /** 기기 일련번호(`Build.getSerial()` 실패 시 "unknown"). */
    val serial: String,
    /** 기기 모델명. */
    val model: String,
    /** 사용한 AI 제공자 표시 이름. */
    val aiProvider: String,
    /** 차단된 DLP 규칙 이름들. */
    val rules: List<String>,
    /** 관리자가 켠 경우에만 담는 질문 일부(없으면 null). */
    val promptExcerpt: String? = null,
) {
    fun deviceLabelOrSerial(): String =
        deviceLabel.ifBlank { serial.ifBlank { SmtpAlertSender.UNKNOWN_SERIAL } }

    /** 메일 본문(한글 평문). [SmtpAlertSender.buildMessage] 가 Base64 로 감싼다. */
    fun toBody(): String = buildString {
        appendLine("[$MAIL_TITLE]")
        appendLine()
        appendLine("발생 시각: ${occurredAt.ifBlank { SmtpAlertSender.nowStamp() }}")
        appendLine("태블릿 식별명: ${deviceLabel.ifBlank { "(미지정)" }}")
        appendLine("기기 일련번호: ${serial.ifBlank { SmtpAlertSender.UNKNOWN_SERIAL }}")
        appendLine("기기 모델: ${model.ifBlank { "unknown" }}")
        appendLine("AI 제공자: ${aiProvider.ifBlank { "-" }}")
        appendLine("차단 규칙: ${rules.joinToString(", ").ifBlank { "(기록 없음)" }}")
        if (promptExcerpt.isNullOrBlank()) {
            appendLine("질문 내용: (관리자 설정에 따라 미포함)")
        } else {
            appendLine("질문 일부: $promptExcerpt")
        }
        appendLine()
        appendLine("이 메일은 키오스크 태블릿에서 금지 정보 전송을 자동으로 막은 뒤 보낸 알림입니다.")
        appendLine("차단된 내용은 외부 AI 서버로 전송되지 않았습니다.")
    }

    companion object {
        const val MAIL_TITLE = "Kdind Kiosk · AI DLP 차단 알림"

        /** 질문 일부를 [limit]자로 줄이고 줄바꿈을 한 칸으로 바꾼다. */
        fun excerpt(text: String, limit: Int = SmtpAlertSender.PROMPT_EXCERPT_LIMIT): String {
            val singleLine = text.replace(Regex("\\s+"), " ").trim()
            return if (singleLine.length <= limit) singleLine else singleLine.take(limit) + "…"
        }
    }
}

/** 메일 발송 결과(실패해도 화면을 막지 않기 위해 문자열로 이유를 담는다). */
data class SmtpSendResult(val ok: Boolean, val message: String)

/** SMTP 대화 중 서버가 예상과 다른 응답을 줬을 때. */
class SmtpException(message: String) : IOException(message)

/** SMTP 응답 한 개(코드 + 원문 줄들). */
internal data class Reply(val code: Int, val lines: List<String>) {
    fun summary(): String = lines.lastOrNull()?.let { line ->
        if (line.length > 4) line.substring(4) else line
    } ?: ""
}
