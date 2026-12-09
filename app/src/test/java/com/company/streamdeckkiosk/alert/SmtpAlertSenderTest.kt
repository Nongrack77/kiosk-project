package com.company.streamdeckkiosk.alert

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

/**
 * [SmtpAlertSender] 가 실제 SMTP 프로토콜로 메일을 보내는지, 로컬 [ServerSocket] 서버를 띄워 검증한다.
 *
 * 검증 항목
 * 1. EHLO → MAIL FROM → RCPT TO(여러 명) → DATA → QUIT 순서로 대화하는지
 * 2. Subject 가 RFC 2047(UTF-8 Base64)로, 본문이 Base64 로 인코딩되어 한글이 깨지지 않는지
 * 3. 본문에 발생 시각·태블릿 식별명·일련번호·모델·AI 제공자·차단 규칙이 들어가는지
 * 4. 옵션을 끄면 질문 내용이 빠지고, 켜면 일부(200자)만 들어가는지
 * 5. 서버가 도중에 연결을 닫거나 주소가 잘못되면 예외 대신 실패 결과를 돌려주는지
 */
class SmtpAlertSenderTest {

    private val servers = ArrayList<ServerSocket>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.close() } }
        servers.clear()
    }

    @Test
    fun sendsFullSmtpConversationWithUtf8SubjectAndBase64Body() {
        val server = startServer { _, _ -> }
        val sender = SmtpAlertSender(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)

        val alert = sampleAlert()
        val result = sender.send(
            host = "127.0.0.1",
            port = server.port(),
            from = "kiosk@example.com",
            to = "security@example.com, manager@example.com",
            alert = alert,
        )

        assertTrue("발송 실패: ${result.message}", result.ok)
        val lines = server.commands()
        assertTrue(lines.any { it.startsWith("EHLO") })
        assertEquals(listOf("kiosk@example.com"), server.mailFroms())
        assertEquals(
            listOf("security@example.com", "manager@example.com"),
            server.recipients(),
        )
        assertTrue(lines.contains("DATA"))
        assertTrue(lines.any { it == "QUIT" })

        val message = server.message()
        val headers = message.substringBefore("\r\n\r\n")
        val encodedSubject = headers.lineSequence()
            .first { it.startsWith("Subject: ") }
            .removePrefix("Subject: ")
            .removePrefix("=?UTF-8?B?")
            .removeSuffix("?=")
        val subject = String(Base64.getDecoder().decode(encodedSubject), Charsets.UTF_8)
        assertTrue("제목에 식별명이 없습니다: $subject", subject.contains("3층 회의실 A"))
        assertTrue(headers.contains("MIME-Version: 1.0"))
        assertTrue(headers.contains("Content-Type: text/plain; charset=UTF-8"))
        assertTrue(headers.contains("Content-Transfer-Encoding: base64"))

        val body = decodedBody(message)
        assertTrue(body, body.contains("2026-12-10 09:12:33"))
        assertTrue(body, body.contains("태블릿 식별명: 3층 회의실 A"))
        assertTrue(body, body.contains("기기 일련번호: R58M1234ABC"))
        assertTrue(body, body.contains("기기 모델: SM-X200"))
        assertTrue(body, body.contains("AI 제공자: Google Gemini"))
        assertTrue(body, body.contains("차단 규칙: 주민등록번호, 사내코드명"))
        assertTrue(body, body.contains("질문 내용: (관리자 설정에 따라 미포함)"))
        assertFalse("옵션을 끄면 질문이 실려서는 안 됩니다.", body.contains("인사팀 급여명세서"))
    }

    @Test
    fun includesPromptExcerptWhenOptionEnabled() {
        val server = startServer { _, _ -> }
        val sender = SmtpAlertSender(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
        val longPrompt = "  주민등록번호 901231-1234567 로\n계정을  만들어 주세요  " + "가".repeat(400)

        val result = sender.send(
            host = "127.0.0.1",
            port = server.port(),
            from = "kiosk@example.com",
            to = "security@example.com",
            alert = sampleAlert().copy(
                promptExcerpt = DlpAlert.excerpt(longPrompt),
                deviceLabel = "",
            ),
        )

        assertTrue(result.ok)
        val body = decodedBody(server.message())
        assertTrue(body, body.contains("질문 일부: "))
        // 줄바꿈·중복 공백은 한 칸으로 줄고, 200자 + 말줄임표로 잘린다.
        assertFalse(body, body.contains("\n계정을"))
        assertTrue("식별명이 비면 일련번호로 대신해야 합니다.", body.contains("태블릿 식별명: (미지정)"))
        val subject = String(
            Base64.getDecoder().decode(
                server.message().lineSequence().first { it.startsWith("Subject: ") }
                    .removePrefix("Subject: ").removePrefix("=?UTF-8?B?").removeSuffix("?=")
            ),
            Charsets.UTF_8,
        )
        assertTrue(subject, subject.contains("R58M1234ABC"))
    }

    @Test
    fun fallsBackToHeloWhenEhloIsRejected() {
        val server = startServer(ehloCode = "502")
        val result = SmtpAlertSender(connectTimeoutMs = 3_000, readTimeoutMs = 3_000).send(
            host = "127.0.0.1",
            port = server.port(),
            from = "kiosk@example.com",
            to = "security@example.com",
            alert = sampleAlert(),
        )

        assertTrue("발송 실패: ${result.message}", result.ok)
        val lines = server.commands()
        assertTrue(lines.any { it.startsWith("EHLO") })
        assertTrue(lines.any { it.startsWith("HELO") })
    }

    @Test
    fun returnsFailureResultWhenServerDropsConnection() {
        val server = ServerSocket(0)
        servers.add(server)
        thread {
            runCatching {
                server.accept().use { socket ->
                    socket.getOutputStream().write("421 busy\r\n".toByteArray())
                    socket.getOutputStream().flush()
                }
            }
        }
        val result = SmtpAlertSender(connectTimeoutMs = 3_000, readTimeoutMs = 3_000).send(
            host = "127.0.0.1",
            port = server.localPort,
            from = "kiosk@example.com",
            to = "security@example.com",
            alert = sampleAlert(),
        )

        assertFalse(result.ok)
        assertTrue(result.message, result.message.contains("421") || result.message.contains("인사"))
    }

    @Test
    fun rejectsMissingSettingsWithoutConnecting() {
        val sender = SmtpAlertSender()
        val alert = sampleAlert()

        assertFalse(sender.send("", 25, "a@b.com", "c@d.com", alert).ok)
        assertFalse(sender.send("mail.local", 25, "", "c@d.com", alert).ok)
        assertFalse(sender.send("mail.local", 25, "a@b.com", " , ", alert).ok)
        assertFalse(sender.send("mail.local", 0, "a@b.com", "c@d.com", alert).ok)
    }

    @Test
    fun parsesRecipientsFromCommaSemicolonAndNewline() {
        assertEquals(
            listOf("a@x.com", "b@x.com", "c@x.com"),
            SmtpAlertSender.parseRecipients(" a@x.com, b@x.com; c@x.com \n"),
        )
        assertEquals(emptyList<String>(), SmtpAlertSender.parseRecipients("   "))
    }

    // ------------------------------------------------------------------ 도우미

    private fun sampleAlert() = DlpAlert(
        occurredAt = "2026-12-10 09:12:33",
        deviceLabel = "3층 회의실 A",
        serial = "R58M1234ABC",
        model = "SM-X200",
        aiProvider = "Google Gemini",
        rules = listOf("주민등록번호", "사내코드명"),
        promptExcerpt = null,
    )

    /** Base64 로 인코딩된 본문을 다시 풀어 돌려준다. */
    private fun decodedBody(message: String): String {
        val encoded = message.substringAfter("\r\n\r\n")
            .replace("\r\n", "")
            .trim()
        return String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
    }

    private inner class FakeSmtpServer(
        private val ehloCode: String,
        private val onData: (List<String>, String) -> Unit,
    ) {
        private val serverSocket = ServerSocket(0).also { servers.add(it) }
        private val commands = Collections.synchronizedList(ArrayList<String>())
        @Volatile private var message = ""
        private val worker: Thread

        init {
            worker = thread(name = "fake-smtp") {
                runCatching {
                    serverSocket.accept().use { socket ->
                        socket.soTimeout = 8_000
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
                        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.ISO_8859_1))

                        fun reply(vararg lines: String) {
                            lines.forEach { writer.write(it + "\r\n") }
                            writer.flush()
                        }

                        reply("220 fake.local ESMTP ready")
                        var line = reader.readLine()
                        while (line != null) {
                            val command = line
                            if (command.startsWith("EHLO")) {
                                commands.add(command)
                                if (ehloCode == "250") reply("250-fake.local", "250 SIZE 20480000")
                                else reply("$ehloCode EHLO not supported")
                            } else if (command.startsWith("HELO")) {
                                commands.add(command)
                                reply("250 fake.local")
                            } else if (command.startsWith("MAIL FROM")) {
                                commands.add(command)
                                reply("250 OK")
                            } else if (command.startsWith("RCPT TO")) {
                                commands.add(command)
                                reply("250 OK")
                            } else if (command == "DATA") {
                                commands.add(command)
                                reply("354 End data with <CR><LF>.<CR><LF>")
                                val body = StringBuilder()
                                while (true) {
                                    val dataLine = reader.readLine() ?: break
                                    if (dataLine == ".") break
                                    body.append(dataLine).append(CRLF)
                                }
                                message = body.toString()
                                onData(commands, message)
                                reply("250 Queued")
                            } else if (command == "QUIT") {
                                commands.add(command)
                                reply("221 Bye")
                                break
                            } else {
                                reply("500 Unknown command")
                            }
                            line = reader.readLine()
                        }
                    }
                }
            }
        }

        fun port(): Int = serverSocket.localPort
        fun commands(): List<String> = synchronized(commands) { ArrayList(commands) }
        fun message(): String = message
        fun mailFroms(): List<String> = commands()
            .filter { it.startsWith("MAIL FROM") }
            .map { it.substringAfter('<').substringBefore('>') }
        fun recipients(): List<String> = commands()
            .filter { it.startsWith("RCPT TO") }
            .map { it.substringAfter('<').substringBefore('>') }
    }

    private fun startServer(
        ehloCode: String = "250",
        onData: (List<String>, String) -> Unit = { _, _ -> },
    ): FakeSmtpServer = FakeSmtpServer(ehloCode, onData)

    companion object {
        private const val CRLF = "\r\n"
    }
}
