package com.company.streamdeckkiosk

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.company.streamdeckkiosk.ai.AiClient
import com.company.streamdeckkiosk.ai.AiResult
import com.company.streamdeckkiosk.ai.ChatMessage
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
 * - 파일·사진 첨부 UI를 두지 않는다(업로드 원천 차단).
 * - 전송 직전에 로컬에서 금지 키워드·정규식을 검사하고, 걸리면 API를 호출하지 않는다.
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

        updateHeader()
        showIntro()
    }

    override fun onResume() {
        super.onResume()
        KioskRuntime.chatScreenVisible = true
        KioskRuntime.markInteraction()
        resolveProfile()
        updateHeader()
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
        if (text.isEmpty()) return

        if (profile.apiKey.isBlank()) {
            appendNotice(getString(R.string.ai_no_key))
            return
        }

        val matches = DlpGuard.inspect(text, dlp)
        if (matches.isNotEmpty()) {
            val ruleNames = matches.map { it.ruleName }.distinct()
            DlpAuditLog.record(this, ruleNames, text.length)
            binding.inputEdit.setText("")
            appendNotice(getString(R.string.ai_dlp_blocked, ruleNames.joinToString(", ")))
            KioskRuntime.markInteraction()
            return
        }

        history.add(ChatMessage("user", text))
        appendBubble(
            role = getString(R.string.ai_role_user),
            text = text,
            backgroundColorRes = R.color.chat_user_bubble,
            alignEnd = true,
        )
        binding.inputEdit.setText("")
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
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, bottom)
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
        appendNotice(getString(R.string.ai_intro))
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
        val provider = when (profile.provider) {
            AiSettings.PROVIDER_GEMINI -> getString(R.string.ai_provider_gemini)
            AiSettings.PROVIDER_CLAUDE -> getString(R.string.ai_provider_claude)
            else -> getString(R.string.ai_provider_openai)
        }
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

    private fun setSending(busy: Boolean) {
        sending = busy
        binding.sendButton.isEnabled = !busy
        binding.statusText.visibility = if (busy) View.VISIBLE else View.GONE
        binding.statusText.text = if (busy) getString(R.string.ai_generating) else ""
    }

    private fun scrollToBottom() {
        binding.chatScroll.post { binding.chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        /** 어떤 AI 프로필로 대화할지 지정하는 인텐트 키. */
        const val EXTRA_AI_PROFILE_ID = "com.company.streamdeckkiosk.extra.AI_PROFILE_ID"
    }
}
