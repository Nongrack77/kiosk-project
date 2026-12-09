package com.company.streamdeckkiosk

import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.company.streamdeckkiosk.ai.AiClient
import com.company.streamdeckkiosk.ai.AiResult
import com.company.streamdeckkiosk.ai.ChatAttachment
import com.company.streamdeckkiosk.ai.ChatMessage
import com.company.streamdeckkiosk.alert.DlpAlert
import com.company.streamdeckkiosk.alert.SmtpAlertSender
import com.company.streamdeckkiosk.data.AiProfile
import com.company.streamdeckkiosk.data.AiSettings
import com.company.streamdeckkiosk.data.DlpAuditLog
import com.company.streamdeckkiosk.data.DlpGuard
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.databinding.ActivityAiChatBinding
import com.company.streamdeckkiosk.databinding.ItemChatMessageBinding
import com.company.streamdeckkiosk.util.KioskRuntime
import com.company.streamdeckkiosk.util.SystemUi
import java.util.concurrent.Executors

/**
 * 사내 AI 채팅(DLP) 화면.
 *
 * DLP 원칙
 * - 기본은 파일·사진 첨부 UI를 두지 않는다(업로드 원천 차단). 관리자가 ‘ 파일·이미지 첨부 허용 ’ 을
 *   켠 경우에만 이미지·텍스트·PDF(최대 4MB)를 첨부할 수 있다.
 * - 전송 직전에 로컬에서 금지 키워드·정규식을 검사하고, 걸리면 API를 호출하지 않는다.
 *   (텍스트 첨부는 본문까지 같은 검사를 거친다. 이미지·PDF는 로컬 검사가 불가능하다.)
 * - 시스템 프롬프트는 관리자만 설정하며 사용자 화면에는 표시하지 않는다.
 * - 차단 시각·규칙명만 감사 로그로 남긴다(내용은 저장하지 않는다).
 */
class AiDlpChatActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAiChatBinding
    private lateinit var prefs: KioskPreferences

    private var profile: AiProfile = AiProfile()
    private var dlp: AiSettings = AiSettings()
    private val history = ArrayList<ChatMessage>()
    private val executor = Executors.newSingleThreadExecutor()
    private var sending = false

    /** 전송 전에 골라 둔 첨부 파일(관리자가 첨부를 허용한 경우에만). */
    private var pendingAttachment: PickedFile? = null

    /** 파일 선택기: 이미지 · 텍스트 · PDF. */
    private val attachPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) loadAttachment(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = KioskPreferences(this)
        resolveProfile()

        SystemUi.applyImmersive(window)
        setupImeHandling()
        if (prefs.config.options.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        binding.closeButton.setOnClickListener { finish() }
        binding.newChatButton.setOnClickListener { resetConversation() }
        binding.sendButton.setOnClickListener { sendCurrentMessage() }
        binding.attachButton.setOnClickListener { pickAttachment() }
        binding.attachmentText.setOnClickListener { clearAttachment() }

        updateHeader()
        updateAttachmentUi()
        showIntro()
    }

    override fun onResume() {
        super.onResume()
        KioskRuntime.chatScreenVisible = true
        KioskRuntime.markInteraction()
        resolveProfile()
        updateHeader()
        updateAttachmentUi()
    }

    override fun onPause() {
        KioskRuntime.chatScreenVisible = false
        super.onPause()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 전송

    private fun sendCurrentMessage() {
        if (sending) return
        val text = binding.inputEdit.text?.toString()?.trim().orEmpty()
        val picked = pendingAttachment
        if (text.isEmpty() && picked == null) return

        if (profile.apiKey.isBlank()) {
            appendNotice(getString(R.string.ai_no_key))
            return
        }

        // 텍스트 첨부는 본문과 합쳐서 같은 DLP 검사를 거친다.
        val attachmentText = picked?.let { file ->
            if (file.isText) String(file.bytes, Charsets.UTF_8) else null
        }
        val inspection = if (attachmentText.isNullOrBlank()) text else "$text\n$attachmentText"
        val matches = DlpGuard.inspect(inspection, dlp)
        if (matches.isNotEmpty()) {
            val ruleNames = matches.map { it.ruleName }.distinct()
            DlpAuditLog.record(this, ruleNames, inspection.length)
            notifyDlpAlert(ruleNames, text)
            binding.inputEdit.setText("")
            clearAttachment()
            appendNotice(getString(R.string.ai_dlp_blocked, ruleNames.joinToString(", ")))
            KioskRuntime.markInteraction()
            return
        }

        val payload = buildChatMessage(text, picked, attachmentText)
        history.add(payload)

        val bubbleText = if (picked == null) {
            text
        } else if (text.isBlank()) {
            getString(R.string.ai_user_attachment_line, picked.fileName)
        } else {
            text + "\n" + getString(R.string.ai_user_attachment_line, picked.fileName)
        }
        appendBubble(
            role = getString(R.string.ai_role_user),
            text = bubbleText,
            backgroundColorRes = R.color.chat_user_bubble,
            alignEnd = true,
        )
        if (picked != null && !picked.isText) {
            appendNotice(getString(R.string.ai_attach_notice))
        }
        binding.inputEdit.setText("")
        clearAttachment(resetInput = false)
        setSending(true)

        val snapshot = history.toList()
        val currentProfile = profile
        executor.execute {
            val result = AiClient.send(currentProfile, snapshot)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setSending(false)
                when (result) {
                    is AiResult.Success -> {
                        history.add(ChatMessage("assistant", result.text))
                        appendBubble(
                            role = getString(R.string.ai_role_assistant),
                            text = result.text,
                            backgroundColorRes = R.color.chat_ai_bubble,
                            alignEnd = false,
                        )
                    }

                    is AiResult.Failure -> {
                        appendNotice(getString(R.string.ai_error_format, result.message))
                    }
                }
            }
        }
    }

    /**
     * DLP 차단을 관리자가 정한 사내 메일로 알린다.
     *
     * 별도 스레드에서 보내고 결과를 기다리지 않으므로, 메일 서버가 느리거나 꺼져 있어도
     * 채팅 화면은 바로 입력을 계속 받는다. 발송 실패는 로그에만 남긴다.
     */
    private fun notifyDlpAlert(ruleNames: List<String>, prompt: String) {
        val options = prefs.config.options
        if (!options.dlpAlertEnabled) return

        val alert = DlpAlert(
            occurredAt = SmtpAlertSender.nowStamp(),
            deviceLabel = options.deviceLabel,
            serial = SmtpAlertSender.deviceSerial(),
            model = SmtpAlertSender.deviceModel(),
            aiProvider = providerLabel(profile.provider),
            rules = ruleNames,
            promptExcerpt = if (options.includePromptInAlert) DlpAlert.excerpt(prompt) else null,
        )
        val host = options.smtpHost
        val port = options.smtpPort
        val from = options.smtpFrom
        val to = options.smtpTo

        Thread({
            val result = SmtpAlertSender()
                .send(host = host, port = port, from = from, to = to, alert = alert)
            if (!result.ok) Log.w(TAG, "DLP 차단 알림 메일을 보내지 못했습니다: ${result.message}")
        }, "dlp-alert-mail").start()
    }

    /** 화면 텍스트와 첨부를 AI 요청 한 개로 묶는다.
     *
     * - 텍스트 파일: 본문을 메시지 글에 이어 붙인다(DLP 검사를 이미 거친 뒤다).
     * - 이미지·PDF: Base64 로 담아 프로바이더별 첨부 규격으로 보낸다.
     */
    private fun buildChatMessage(
        text: String,
        picked: PickedFile?,
        attachmentText: String?,
    ): ChatMessage {
        if (picked == null) return ChatMessage("user", text)

        if (attachmentText != null) {
            val merged = buildString {
                if (text.isNotBlank()) append(text).append("\n\n")
                append("[첨부 파일: ").append(picked.fileName).append("]\n")
                append(attachmentText)
            }
            return ChatMessage("user", merged)
        }

        val content = text.ifBlank { getString(R.string.ai_attach_question) }
        return ChatMessage(
            role = "user",
            content = content,
            attachment = ChatAttachment(
                mimeType = picked.mimeType,
                fileName = picked.fileName,
                base64 = Base64.encodeToString(picked.bytes, Base64.NO_WRAP),
            ),
        )
    }

    // ------------------------------------------------------------------ 첨부

    private fun updateAttachmentUi() {
        val allowed = dlp.allowAttachments
        binding.attachButton.visibility = if (allowed) View.VISIBLE else View.GONE
        binding.dlpHintText.text = getString(
            if (allowed) R.string.ai_dlp_notice_attachments else R.string.ai_dlp_notice
        )
        binding.inputEdit.hint = getString(
            if (allowed) R.string.ai_input_hint_attachments else R.string.ai_input_hint
        )
        if (!allowed) clearAttachment(resetInput = false)
        refreshAttachmentText()
    }

    private fun pickAttachment() {
        if (!dlp.allowAttachments) return
        val types = arrayOf("image/*", "text/*", "application/pdf")
        runCatching { attachPicker.launch(types) }
            .onFailure { Toast.makeText(this, R.string.ai_attach_failed, Toast.LENGTH_SHORT).show() }
    }

    /** 고른 파일을 읽어 둔다(최대 4MB, 이미지·텍스트·PDF만). */
    private fun loadAttachment(uri: Uri) {
        executor.execute {
            val mimeType = runCatching { contentResolver.getType(uri) }.getOrNull()
                .orEmpty()
                .ifBlank { guessMimeType(uri.lastPathSegment.orEmpty()) }
            val fileName = queryDisplayName(uri)

            if (!isSupportedType(mimeType, fileName)) {
                toast(R.string.ai_attach_unsupported)
                return@execute
            }

            val bytes = runCatching { readUpTo(uri, MAX_ATTACHMENT_BYTES + 1) }.getOrNull()
            if (bytes == null) {
                toast(R.string.ai_attach_failed)
                return@execute
            }
            if (bytes.size > MAX_ATTACHMENT_BYTES) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        getString(
                            R.string.ai_attach_too_large,
                            Formatter.formatShortFileSize(this, MAX_ATTACHMENT_BYTES.toLong())
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@execute
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                pendingAttachment = PickedFile(uri, fileName, mimeType, bytes)
                refreshAttachmentText()
            }
        }
    }

    private fun toast(resId: Int) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearAttachment(resetInput: Boolean = false) {
        pendingAttachment = null
        if (resetInput) binding.inputEdit.setText("")
        refreshAttachmentText()
    }

    private fun refreshAttachmentText() {
        val file = pendingAttachment
        if (file == null) {
            binding.attachmentText.visibility = View.GONE
        } else {
            binding.attachmentText.visibility = View.VISIBLE
            binding.attachmentText.text = getString(
                R.string.ai_attach_ready,
                file.fileName,
                Formatter.formatShortFileSize(this, file.bytes.size.toLong()),
            )
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        val name = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')
            .orEmpty().ifBlank { "attachment" }
    }

    private fun readUpTo(uri: Uri, limit: Int): ByteArray? = runCatching {
        contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(limit)
            var total = 0
            while (total < limit) {
                val read = stream.read(buffer, total, limit - total)
                if (read <= 0) break
                total += read
            }
            buffer.copyOf(total)
        }
    }.getOrNull()

    private fun isSupportedType(mimeType: String, fileName: String): Boolean {
        val mime = if (mimeType.isNotBlank()) mimeType else guessMimeType(fileName)
        return mime.startsWith("image/", ignoreCase = true) ||
            mime.startsWith("text/", ignoreCase = true) ||
            mime.equals("application/pdf", ignoreCase = true)
    }

    private fun guessMimeType(fileName: String): String = when {
        fileName.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
        fileName.endsWith(".png", ignoreCase = true) -> "image/png"
        fileName.endsWith(".jpg", ignoreCase = true) ||
            fileName.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
        fileName.endsWith(".webp", ignoreCase = true) -> "image/webp"
        fileName.endsWith(".gif", ignoreCase = true) -> "image/gif"
        fileName.endsWith(".txt", ignoreCase = true) -> "text/plain"
        fileName.endsWith(".csv", ignoreCase = true) -> "text/csv"
        fileName.endsWith(".md", ignoreCase = true) -> "text/markdown"
        else -> "application/octet-stream"
    }

    /** 화면에서 골라 둔 첨부 파일. */
    private data class PickedFile(
        val uri: Uri,
        val fileName: String,
        val mimeType: String,
        val bytes: ByteArray,
    ) {
        val isText: Boolean get() = mimeType.startsWith("text/", ignoreCase = true)
    }

    // ------------------------------------------------------ 키보드(IME) 대응

    /**
     * 화면이 전체화면([SystemUi.applyImmersive] → decorFitsSystemWindows=false)이라
     * 매니페스트의 adjustResize 만으로는 키보드 높이만큼 창이 줄지 않는다.
     * 키보드(IME)·시스템 바 bottom 인셋을 루트 뷰 패딩으로 직접 반영해,
     * 키보드가 올라오면 입력줄과 대화창이 함께 위로 올라오게 한다.
     */
    private fun setupImeHandling() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val barsBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            val bottom = maxOf(imeBottom, barsBottom)
            if (view.paddingBottom != bottom) {
                // 키보드가 올라오며 높이가 바뀔 때 입력창이 포커스를 잃지 않게, 패딩을 바꾸기 전
                // 포커스를 기억했다가 풀렸으면 돌려 준다.
                val keepInputFocus = binding.inputEdit.hasFocus()
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, bottom)
                if (keepInputFocus && !binding.inputEdit.hasFocus()) {
                    binding.inputEdit.post { binding.inputEdit.requestFocus() }
                }
            }
            if (imeBottom > 0) scrollToBottom()
            insets
        }

        // 키보드가 올라와 대화 영역 높이가 바뀌면 마지막 메시지가 가려지지 않게 스크롤한다.
        binding.chatScroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) scrollToBottom()
        }

        ViewCompat.requestApplyInsets(binding.root)
    }

    // ------------------------------------------------------------------ 화면

    private fun showIntro() {
        appendNotice(
            getString(
                if (dlp.allowAttachments) R.string.ai_intro_attachments else R.string.ai_intro
            )
        )
    }

    private fun resetConversation() {
        history.clear()
        binding.messageContainer.removeAllViews()
        showIntro()
    }

    private fun appendBubble(
        role: String?,
        text: String,
        backgroundColorRes: Int,
        alignEnd: Boolean,
    ) {
        val item = ItemChatMessageBinding.inflate(
            LayoutInflater.from(this),
            binding.messageContainer,
            false,
        )

        if (role.isNullOrBlank()) {
            item.bubbleRole.visibility = View.GONE
        } else {
            item.bubbleRole.visibility = View.VISIBLE
            item.bubbleRole.text = role
        }
        item.bubbleText.text = text
        item.root.background = GradientDrawable().apply {
            cornerRadius = resources.getDimension(R.dimen.chat_bubble_corner)
            setColor(ContextCompat.getColor(this@AiDlpChatActivity, backgroundColorRes))
        }

        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        params.gravity = if (alignEnd) Gravity.END else Gravity.START
        params.topMargin = dp(5)
        params.bottomMargin = dp(5)

        item.bubbleText.maxWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt()
        binding.messageContainer.addView(item.root, params)
        scrollToBottom()
    }

    private fun appendNotice(text: String) {
        appendBubble(
            role = getString(R.string.ai_role_notice),
            text = text,
            backgroundColorRes = R.color.chat_notice_bubble,
            alignEnd = false,
        )
    }

    /** 이 화면이 사용할 프로필을 설정에서 찾는다(인텐트로 받은 id → 없으면 첫 프로필). */
    private fun resolveProfile() {
        val ai = prefs.config.ai
        dlp = ai
        val requestedId = intent?.getStringExtra(EXTRA_AI_PROFILE_ID).orEmpty()
        profile = ai.profileOrFirst(requestedId)
            ?: AiSettings.defaultProfiles().first()
    }

    private fun updateHeader() {
        binding.chatTitle.text = profile.displayName
        val provider = providerLabel(profile.provider)
        val keyState = if (profile.apiKey.isBlank()) {
            getString(R.string.ai_key_missing)
        } else {
            getString(R.string.ai_key_ready)
        }
        binding.chatSubtitle.text = getString(
            R.string.ai_header_format,
            provider,
            profile.model,
            keyState,
        )
    }

    /** 프로바이더 표시 이름(헤더·차단 알림 공용). */
    private fun providerLabel(provider: String): String = when (provider) {
        AiSettings.PROVIDER_GEMINI -> getString(R.string.ai_provider_gemini)
        AiSettings.PROVIDER_CLAUDE -> getString(R.string.ai_provider_claude)
        else -> getString(R.string.ai_provider_openai)
    }

    private fun setSending(busy: Boolean) {
        sending = busy
        binding.sendButton.isEnabled = !busy
        binding.statusText.visibility = if (busy) View.VISIBLE else View.GONE
        binding.statusText.text = if (busy) getString(R.string.ai_generating) else ""
    }

    /**
     * 대화창을 맨 아래로 스크롤한다.
     *
     * `ScrollView.fullScroll(View.FOCUS_DOWN)` 은 이름 그대로 포커스를 아래로 옮기며 스크롤해서
     * 키보드가 올라올 때 입력창([binding.inputEdit])의 포커스와 키보드를 빼앗는다.
     * 그래서 포커스를 건드리지 않는 [View.scrollTo] 로 스크롤 위치만 옮긴다.
     */
    private fun scrollToBottom() {
        binding.chatScroll.post {
            val target = maxOf(0, binding.messageContainer.height - binding.chatScroll.height)
            binding.chatScroll.scrollTo(0, target)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "AiDlpChatActivity"

        /** 어떤 AI 프로필로 대화할지 지정하는 인텐트 키. */
        const val EXTRA_AI_PROFILE_ID = "com.company.streamdeckkiosk.extra.AI_PROFILE_ID"

        /** 첨부 파일 크기 상한(4MB). */
        private const val MAX_ATTACHMENT_BYTES = 4 * 1024 * 1024
    }
}
