package com.company.streamdeckkiosk

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.company.streamdeckkiosk.ai.AiClient
import com.company.streamdeckkiosk.ai.AiResult
import com.company.streamdeckkiosk.ai.ChatMessage
import com.company.streamdeckkiosk.alert.DlpAlert
import com.company.streamdeckkiosk.alert.SmtpAlertSender
import com.company.streamdeckkiosk.data.AiProfile
import com.company.streamdeckkiosk.data.AiSettings
import com.company.streamdeckkiosk.data.AppEntry
import com.company.streamdeckkiosk.data.DlpAuditLog
import com.company.streamdeckkiosk.data.DlpRule
import com.company.streamdeckkiosk.data.InstalledApps
import com.company.streamdeckkiosk.data.KioskConfig
import com.company.streamdeckkiosk.data.KioskOptions
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.data.KioskTile
import com.company.streamdeckkiosk.databinding.ActivityAdminBinding
import com.company.streamdeckkiosk.databinding.ItemSlotBinding
import com.company.streamdeckkiosk.policy.KioskPolicyManager
import com.company.streamdeckkiosk.service.KioskGuardService
import com.company.streamdeckkiosk.update.AppUpdater
import com.company.streamdeckkiosk.update.UpdateCheckResult
import com.company.streamdeckkiosk.update.UpdateInfo
import com.company.streamdeckkiosk.util.AiIcons
import com.company.streamdeckkiosk.util.AppLauncher
import com.company.streamdeckkiosk.util.ColorUtil
import com.company.streamdeckkiosk.util.KioskRuntime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 관리자 설정 화면. PIN 인증을 통과한 뒤에만 열린다.
 *
 * - 그리드 행/열(1~3) 설정
 * - 슬롯별 앱·내장 AI 채팅·표시 이름·배경색 지정
 * - 키오스크 옵션(부팅 자동 실행, 무조작 복귀, 플로팅 홈 버튼, 화면 꺼짐 방지, 계정 변경 차단)
 * - AI 채팅(DLP) 설정: AI 프로필 여러 개(프로바이더/Base URL/모델/API Key/시스템 프롬프트) + 공통 DLP 규칙
 * - 관리자 PIN 변경
 * - 설정 JSON 내보내기/불러오기 (50대 일괄 세팅)
 * - 키오스크 다시 시작 / 일시 종료
 */
class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private lateinit var prefs: KioskPreferences
    private lateinit var policy: KioskPolicyManager

    private var config: KioskConfig = KioskConfig()
    private var suppressListeners = false
    private var installedApps: List<AppEntry>? = null
    private var loadingApps = false
    private var pendingExportIncludeKey = false
    /** 관리자 화면에서 지금 편집 중인 AI 프로필 id. */
    private var aiProfileId: String = ""
    /** 프로필 스피너를 코드로 바꾸는 동안 선택 콜백을 무시한다. */
    private var aiProfileSpinnerBusy = false

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) writeConfigTo(uri)
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readConfigFrom(uri)
        }

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshOverlayState()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = KioskPreferences(this)
        policy = KioskPolicyManager(this)
        config = prefs.config
        KioskRuntime.adminSessionActive = true

        setupSpinners()
        setupSwitches()
        setupAiSection()
        setupAlertSection()
        setupUpdateSection()
        setupButtons()
        loadInstalledApps()

        refreshAll()
    }

    override fun onResume() {
        super.onResume()
        refreshOverlayState()
        refreshStatusText()
    }

    override fun onPause() {
        applyIdleMinutesFromField()
        applyAlertFields()
        applyUpdateFields()
        super.onPause()
    }

    // ------------------------------------------------------------- 그리드 설정

    private fun setupSpinners() {
        binding.rowsSpinner.adapter = simpleSpinnerAdapter((1..KioskConfig.MAX_ROWS).map { it.toString() })
        binding.colsSpinner.adapter = simpleSpinnerAdapter((1..KioskConfig.MAX_COLS).map { it.toString() })

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (!suppressListeners) applyGridFromSpinners()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        binding.rowsSpinner.onItemSelectedListener = listener
        binding.colsSpinner.onItemSelectedListener = listener
    }

    private fun simpleSpinnerAdapter(items: List<String>): ArrayAdapter<String> =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun applyGridFromSpinners() {
        val rows = binding.rowsSpinner.selectedItemPosition + 1
        val cols = binding.colsSpinner.selectedItemPosition + 1
        if (rows == config.rows && cols == config.cols) return
        saveConfig(config.copy(rows = rows, cols = cols))
    }

    // --------------------------------------------------------------- 옵션 토글

    private fun setupSwitches() {
        binding.bootSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            updateOptions { it.copy(bootAutostart = isChecked) }
        }

        binding.idleSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            updateOptions { it.copy(idleReturnEnabled = isChecked) }
            if (isChecked) ensureOverlayPermission()
            syncGuardService()
        }

        binding.floatingSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            updateOptions { it.copy(floatingHomeEnabled = isChecked) }
            if (isChecked) ensureOverlayPermission()
            syncGuardService()
        }

        binding.keepScreenSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            updateOptions { it.copy(keepScreenOn = isChecked) }
        }

        binding.accountSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            updateOptions { it.copy(blockAccountChanges = isChecked) }
            val applied = policy.applyAccountRestriction(isChecked)
            if (policy.isDeviceOwner && applied) {
                message(
                    if (isChecked) R.string.admin_accounts_blocked
                    else R.string.admin_accounts_unblocked
                )
            }
            refreshAccountState()
        }

        binding.idleMinutesEdit.doAfterTextChanged { editable ->
            if (suppressListeners) return@doAfterTextChanged
            val minutes = editable?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            if (minutes in 1..120) {
                updateOptions { it.copy(idleReturnMinutes = minutes) }
            }
        }
    }

    private fun updateOptions(block: (KioskOptions) -> KioskOptions) {
        if (suppressListeners) return
        config = config.copy(options = block(config.options)).normalized()
        prefs.config = config
    }

    private fun applyIdleMinutesFromField() {
        val minutes = binding.idleMinutesEdit.text?.toString()?.toIntOrNull() ?: return
        if (minutes in 1..120 && minutes != config.options.idleReturnMinutes) {
            prefs.config = config.copy(options = config.options.copy(idleReturnMinutes = minutes))
        }
    }

    // ------------------------------------------------- DLP 차단 메일 알림 설정

    /** 태블릿 식별명·SMTP 입력과 토글을 연결한다(입력 즉시 저장). */
    private fun setupAlertSection() {
        val watcher = { _: CharSequence? ->
            if (!suppressListeners) applyAlertFields()
        }
        binding.deviceLabelEdit.doAfterTextChanged(watcher)
        binding.smtpHostEdit.doAfterTextChanged(watcher)
        binding.smtpPortEdit.doAfterTextChanged(watcher)
        binding.smtpFromEdit.doAfterTextChanged(watcher)
        binding.smtpToEdit.doAfterTextChanged(watcher)

        binding.dlpAlertSwitch.setOnCheckedChangeListener { _, _ ->
            if (!suppressListeners) applyAlertFields()
        }
        binding.includePromptSwitch.setOnCheckedChangeListener { _, _ ->
            if (!suppressListeners) applyAlertFields()
        }
        binding.smtpTestButton.setOnClickListener { sendTestAlertMail() }
    }

    /** 화면에 입력된 알림 설정을 지금 설정에 저장한다. */
    private fun applyAlertFields() {
        if (suppressListeners) return
        val port = binding.smtpPortEdit.text?.toString()?.toIntOrNull()
        updateOptions { options ->
            options.copy(
                deviceLabel = binding.deviceLabelEdit.text?.toString()?.trim().orEmpty(),
                dlpAlertEnabled = binding.dlpAlertSwitch.isChecked,
                smtpHost = binding.smtpHostEdit.text?.toString()?.trim().orEmpty(),
                smtpPort = if (port != null && port in 1..65535) port else options.smtpPort,
                smtpFrom = binding.smtpFromEdit.text?.toString()?.trim().orEmpty(),
                smtpTo = binding.smtpToEdit.text?.toString()?.trim().orEmpty(),
                includePromptInAlert = binding.includePromptSwitch.isChecked,
            )
        }
    }

    /** 저장된 SMTP 설정으로 테스트 메일을 보내고 결과를 다이얼로그로 보여 준다. */
    private fun sendTestAlertMail() {
        applyAlertFields()
        val options = config.options
        if (options.smtpHost.isBlank() || options.smtpFrom.isBlank() || options.smtpTo.isBlank()) {
            showResultDialog(
                getString(R.string.admin_alert_test_title),
                getString(R.string.admin_alert_test_missing)
            )
            return
        }

        binding.smtpTestButton.isEnabled = false
        binding.messageText.text = getString(R.string.admin_alert_testing)
        val alert = DlpAlert(
            occurredAt = SmtpAlertSender.nowStamp(),
            deviceLabel = options.deviceLabel,
            serial = SmtpAlertSender.deviceSerial(),
            model = SmtpAlertSender.deviceModel(),
            aiProvider = getString(R.string.admin_alert_test_alert_provider),
            rules = listOf(getString(R.string.admin_alert_rules_test)),
            promptExcerpt = null,
        )

        Thread({
            val result = SmtpAlertSender().send(
                host = options.smtpHost,
                port = options.smtpPort,
                from = options.smtpFrom,
                to = options.smtpTo,
                alert = alert,
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.smtpTestButton.isEnabled = true
                binding.messageText.text = result.message
                showResultDialog(getString(R.string.admin_alert_test_title), result.message)
            }
        }, "smtp-test").start()
    }

    // ------------------------------------------------------------ 자동 업데이트

    private fun setupUpdateSection() {
        binding.autoUpdateSwitch.setOnCheckedChangeListener { _, _ ->
            if (!suppressListeners) applyUpdateFields()
        }
        binding.updateCheckUrlEdit.doAfterTextChanged {
            if (!suppressListeners) applyUpdateFields()
        }
        binding.updateCheckButton.setOnClickListener { checkForUpdateNow() }
    }

    private fun applyUpdateFields() {
        if (suppressListeners) return
        val url = binding.updateCheckUrlEdit.text?.toString()?.trim().orEmpty()
        updateOptions { options ->
            options.copy(
                autoUpdateEnabled = binding.autoUpdateSwitch.isChecked,
                updateCheckUrl = url.ifBlank { KioskOptions.DEFAULT_UPDATE_CHECK_URL },
            )
        }
    }

    /** 버전 파일을 지금 확인하고, 새 버전이 있으면 설치 여부를 묻는다. */
    private fun checkForUpdateNow() {
        applyUpdateFields()
        val url = config.options.updateCheckUrl
        binding.updateCheckButton.isEnabled = false
        binding.updateStatusText.text = getString(R.string.admin_update_checking)

        Thread({
            val result = AppUpdater(this).checkNow(url)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.updateCheckButton.isEnabled = true
                binding.updateStatusText.text = AppUpdater.describe(result)
                when (result) {
                    is UpdateCheckResult.Available -> confirmInstallUpdate(result.info)
                    else -> showResultDialog(
                        getString(R.string.admin_update_title_dialog),
                        AppUpdater.describe(result)
                    )
                }
            }
        }, "update-check").start()
    }

    /** 새 버전 설치 확인 다이얼로그. Device Owner 가 아니면 설치할 수 없다고 알린다. */
    private fun confirmInstallUpdate(info: UpdateInfo) {
        if (!policy.isDeviceOwner) {
            showResultDialog(
                getString(R.string.admin_update_title_dialog),
                getString(R.string.admin_update_install_blocked)
            )
            return
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_update_install_title)
            .setMessage(
                getString(R.string.admin_update_install_message, info.versionName, info.versionCode)
            )
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                val started = AppUpdater(this).installUpdate(info)
                binding.updateStatusText.text = getString(
                    if (started) R.string.admin_update_install_started
                    else R.string.admin_update_install_blocked
                )
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** 결과 한 줄을 다이얼로그로 보여 준다. */
    private fun showResultDialog(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.action_confirm, null)
            .show()
    }

    // ------------------------------------------------------------------ 버튼들

    private fun setupButtons() {
        binding.overlayPermissionButton.setOnClickListener { ensureOverlayPermission() }
        binding.savePinButton.setOnClickListener { savePin() }
        binding.exportButton.setOnClickListener { startExport() }
        binding.importButton.setOnClickListener { startImport() }
        binding.resumeKioskButton.setOnClickListener { resumeKiosk() }
        binding.releaseKioskButton.setOnClickListener { confirmReleaseKiosk() }
        binding.diagnoseKioskButton.setOnClickListener { showKioskDiagnostics() }

        binding.aiSaveButton.setOnClickListener {
            if (saveAiSettings(showMessage = true)) {
                binding.messageText.text = getString(R.string.admin_ai_saved)
            }
        }
        binding.aiTestButton.setOnClickListener { runAiConnectionTest() }
        binding.aiClearKeyButton.setOnClickListener { clearApiKey() }
        binding.auditLogButton.setOnClickListener { showAuditLog() }
    }

    private fun savePin() {
        val pin = binding.newPinEdit.text?.toString()?.trim().orEmpty()
        if (pin.length != KioskPreferences.PIN_LENGTH || !pin.all { it.isDigit() }) {
            message(R.string.admin_pin_invalid)
            return
        }
        prefs.pin = pin
        binding.newPinEdit.setText("")
        message(R.string.admin_pin_saved)
    }

    // --------------------------------------------------------------- AI DLP 설정

    private fun setupAiSection() {
        binding.aiProviderSpinner.adapter = simpleSpinnerAdapter(PROVIDERS.map { providerLabel(it) })
        // 답변 길이 상한: 숫자 직접 입력 대신 4개 선택지 중 고른다.
        binding.aiMaxTokensSpinner.adapter =
            simpleSpinnerAdapter(AiSettings.MAX_TOKEN_OPTIONS.map { maxTokensLabel(it) })

        binding.aiProfileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (suppressListeners || aiProfileSpinnerBusy) return
                val target = config.ai.profiles.getOrNull(position) ?: return
                if (target.id == aiProfileId) return

                // 프로필을 바꾸기 전에 지금 입력한 내용을 저장한다.
                if (!saveAiSettings(showMessage = false, profileId = aiProfileId)) {
                    // 저장 실패(모델명·정규식 오류) 시 스피너를 원래 프로필로 되돌린다.
                    selectAiProfileInSpinner(aiProfileId)
                    return
                }
                aiProfileId = target.id
                loadAiFields()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.aiProviderSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (suppressListeners) return
                val provider = PROVIDERS[position.coerceIn(0, PROVIDERS.lastIndex)]

                val currentUrl = binding.aiBaseUrlEdit.text?.toString()?.trim().orEmpty()
                val defaultUrls = PROVIDERS.map { AiSettings.baseUrlFor(it) }
                if (currentUrl.isBlank() || defaultUrls.contains(currentUrl)) {
                    binding.aiBaseUrlEdit.setText(AiSettings.baseUrlFor(provider))
                }

                val currentModel = binding.aiModelEdit.text?.toString()?.trim().orEmpty()
                val defaultModels = PROVIDERS.map { AiSettings.modelFor(it) }
                if (currentModel.isBlank() || defaultModels.contains(currentModel)) {
                    binding.aiModelEdit.setText(AiSettings.modelFor(provider))
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.aiAddProfileButton.setOnClickListener { addAiProfile() }
        binding.aiDeleteProfileButton.setOnClickListener { confirmDeleteAiProfile() }

        // 첨부 허용 토글은 모델명·정규식 오류와 무관하게 즉시 저장한다.
        binding.aiAllowAttachmentsSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            config = config.copy(ai = config.ai.copy(allowAttachments = isChecked))
            prefs.config = config
            aiStatus(
                if (isChecked) R.string.admin_ai_attachments_on
                else R.string.admin_ai_attachments_off
            )
        }
    }

    private fun providerLabel(provider: String): String = when (provider) {
        AiSettings.PROVIDER_GEMINI -> getString(R.string.ai_provider_gemini)
        AiSettings.PROVIDER_CLAUDE -> getString(R.string.ai_provider_claude)
        else -> getString(R.string.ai_provider_openai)
    }

    private fun maxTokensLabel(tokens: Int): String = getString(
        when (tokens) {
            512 -> R.string.admin_ai_max_tokens_512
            2048 -> R.string.admin_ai_max_tokens_2048
            4096 -> R.string.admin_ai_max_tokens_4096
            else -> R.string.admin_ai_max_tokens_1024
        }
    )

    /** 현재 프로필의 값을 입력칸에 채운다. DLP 규칙은 공통이라 항상 함께 보여 준다. */
    private fun loadAiFields() {
        val profiles = config.ai.profiles
        val profile = profiles.firstOrNull { it.id == aiProfileId } ?: profiles.firstOrNull()

        suppressListeners = true
        if (profile != null) {
            aiProfileId = profile.id
            binding.aiNameEdit.setText(profile.displayName)
            binding.aiProviderSpinner.setSelection(
                PROVIDERS.indexOf(profile.provider).coerceAtLeast(0),
                false,
            )
            binding.aiBaseUrlEdit.setText(profile.baseUrl)
            binding.aiModelEdit.setText(profile.model)
            binding.aiApiKeyEdit.setText("")
            binding.aiApiKeyEdit.hint = if (profile.apiKey.isNotBlank()) {
                getString(R.string.admin_ai_api_key_saved)
            } else {
                getString(R.string.admin_ai_api_key_hint)
            }
            binding.aiSystemPromptEdit.setText(profile.systemPrompt)
            binding.aiWebSearchSwitch.isChecked = profile.webSearchEnabled
            // 저장된 값이 선택지(512/1024/2048/4096)가 아니면 가장 가까운 선택지로 보여 준다.
            binding.aiMaxTokensSpinner.setSelection(
                AiSettings.MAX_TOKEN_OPTIONS.indexOf(
                    AiSettings.nearestMaxTokens(profile.maxTokens)
                ).coerceAtLeast(0),
                false,
            )
        }
        binding.aiKeywordsEdit.setText(config.ai.keywords.joinToString(", "))
        binding.aiRegexEdit.setText(
            config.ai.regexes.joinToString("\n") { rule ->
                if (rule.name.isBlank()) rule.pattern else "${rule.name}=${rule.pattern}"
            }
        )
        binding.aiAllowAttachmentsSwitch.isChecked = config.ai.allowAttachments
        binding.aiDeleteProfileButton.isEnabled = profiles.size > 1
        suppressListeners = false

        selectAiProfileInSpinner(aiProfileId)
    }

    /** 프로필 목록이 바뀌었을 때 스피너 항목을 다시 만든다. */
    private fun refreshAiProfileSpinner() {
        val profiles = config.ai.profiles
        val index = profiles.indexOfFirst { it.id == aiProfileId }.coerceAtLeast(0)
        aiProfileSpinnerBusy = true
        suppressListeners = true
        binding.aiProfileSpinner.adapter = simpleSpinnerAdapter(profiles.map { it.displayName })
        binding.aiProfileSpinner.setSelection(index, false)
        suppressListeners = false
        aiProfileId = profiles.getOrNull(index)?.id.orEmpty()
        binding.aiProfileSpinner.post { aiProfileSpinnerBusy = false }
    }

    private fun selectAiProfileInSpinner(profileId: String) {
        val index = config.ai.profiles.indexOfFirst { it.id == profileId }
        if (index < 0) return
        if (binding.aiProfileSpinner.selectedItemPosition == index) return
        aiProfileSpinnerBusy = true
        suppressListeners = true
        binding.aiProfileSpinner.setSelection(index, false)
        suppressListeners = false
        binding.aiProfileSpinner.post { aiProfileSpinnerBusy = false }
    }

    /** AI 설정을 저장한다. 정규식이 잘못됐으면 false. */
    private fun saveAiSettings(showMessage: Boolean, profileId: String = aiProfileId): Boolean {
        val profiles = config.ai.profiles
        val current = profiles.firstOrNull { it.id == profileId }
            ?: profiles.firstOrNull()
            ?: AiProfile()

        val provider = PROVIDERS[
            binding.aiProviderSpinner.selectedItemPosition.coerceIn(0, PROVIDERS.lastIndex)
        ]
        val name = binding.aiNameEdit.text?.toString()?.trim().orEmpty()
        val baseUrl = binding.aiBaseUrlEdit.text?.toString()?.trim().orEmpty()
        val model = binding.aiModelEdit.text?.toString()?.trim().orEmpty()
        val typedKey = binding.aiApiKeyEdit.text?.toString()?.trim().orEmpty()
        val systemPrompt = binding.aiSystemPromptEdit.text?.toString()?.trim().orEmpty()
        val maxTokens = AiSettings.MAX_TOKEN_OPTIONS[
            binding.aiMaxTokensSpinner.selectedItemPosition
                .coerceIn(0, AiSettings.MAX_TOKEN_OPTIONS.lastIndex)
        ]
        val webSearchEnabled = binding.aiWebSearchSwitch.isChecked
        val keywords = parseKeywords(binding.aiKeywordsEdit.text?.toString().orEmpty())
        val rules = parseRules(binding.aiRegexEdit.text?.toString().orEmpty())

        if (model.isBlank()) {
            aiStatus(R.string.admin_ai_model_required)
            return false
        }
        if (rules == null) {
            aiStatus(R.string.admin_ai_regex_invalid)
            return false
        }

        val updated = current.copy(
            id = current.id.ifBlank { newAiProfileId() },
            name = name,
            provider = provider,
            baseUrl = baseUrl.ifBlank { AiSettings.baseUrlFor(provider) },
            model = model,
            apiKey = if (typedKey.isNotBlank()) typedKey else current.apiKey,
            systemPrompt = systemPrompt.ifBlank { AiSettings.DEFAULT_SYSTEM_PROMPT },
            maxTokens = maxTokens,
            webSearchEnabled = webSearchEnabled,
        )
        aiProfileId = updated.id
        config = config.copy(
            ai = config.ai.withProfile(updated).withDlp(keywords, rules)
        )
        prefs.config = config
        refreshAiProfileSpinner()
        loadAiFields()

        if (showMessage) aiStatus(R.string.admin_ai_saved)
        return true
    }

    private fun newAiProfileId(): String = "ai-" + System.currentTimeMillis().toString(36)

    private fun addAiProfile() {
        if (!saveAiSettings(showMessage = false)) return
        val defaultName = getString(R.string.admin_ai_profile_default_name, config.ai.profiles.size + 1)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = getString(R.string.admin_ai_profile_name_hint)
            setText(defaultName)
            setSelection(text.length)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_ai_profile_add)
            .setView(input)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                val name = input.text.toString().trim().ifBlank { defaultName }
                val profile = AiSettings.newProfile(newAiProfileId(), name)
                config = config.copy(ai = config.ai.withProfile(profile))
                prefs.config = config
                aiProfileId = profile.id
                refreshAiProfileSpinner()
                loadAiFields()
                aiStatus(R.string.admin_ai_profile_added)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmDeleteAiProfile() {
        val profiles = config.ai.profiles
        if (profiles.size <= 1) {
            aiStatus(R.string.admin_ai_profile_last)
            return
        }
        val target = profiles.firstOrNull { it.id == aiProfileId } ?: return

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_ai_profile_delete_title)
            .setMessage(getString(R.string.admin_ai_profile_delete_message, target.displayName))
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                config = config.copy(ai = config.ai.withoutProfile(target.id))
                prefs.config = config
                prefs.clearApiKey(target.id)
                aiProfileId = config.ai.profiles.first().id
                refreshAiProfileSpinner()
                loadAiFields()
                aiStatus(R.string.admin_ai_profile_deleted)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun parseKeywords(text: String): List<String> =
        text.split(',', ';', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /** "이름=정규식" 한 줄씩. 형식이 틀리거나 정규식이 잘못되면 null. */
    private fun parseRules(text: String): List<DlpRule>? {
        val rules = ArrayList<DlpRule>()
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val separator = line.indexOf('=')
            val name: String
            val pattern: String
            if (separator > 0) {
                name = line.substring(0, separator).trim()
                pattern = line.substring(separator + 1).trim()
            } else {
                name = getString(R.string.admin_ai_regex_unnamed, rules.size + 1)
                pattern = line
            }
            if (pattern.isBlank()) return null
            if (runCatching { Regex(pattern) }.isFailure) return null
            rules.add(DlpRule(name = name, pattern = pattern))
        }
        return rules
    }

    private fun runAiConnectionTest() {
        if (!saveAiSettings(showMessage = false)) return
        val settings = config.ai.profileById(aiProfileId)
        if (settings == null || settings.apiKey.isBlank()) {
            aiStatus(R.string.admin_ai_key_required)
            return
        }

        binding.aiTestButton.isEnabled = false
        aiStatus(R.string.admin_ai_testing)
        val ping = getString(R.string.admin_ai_test_message)

        Thread {
            val result = AiClient.send(settings, listOf(ChatMessage("user", ping)))
            runOnUiThread {
                binding.aiTestButton.isEnabled = true
                when (result) {
                    is AiResult.Success -> aiStatus(
                        getString(R.string.admin_ai_test_ok, result.text.take(60))
                    )

                    is AiResult.Failure -> aiStatus(
                        getString(R.string.admin_ai_test_fail, result.message)
                    )
                }
            }
        }.start()
    }

    private fun clearApiKey() {
        val profile = config.ai.profileById(aiProfileId) ?: return
        config = config.copy(ai = config.ai.withProfile(profile.copy(apiKey = "")))
        prefs.config = config
        prefs.clearApiKey(profile.id)
        loadAiFields()
        aiStatus(R.string.admin_ai_key_cleared)
    }

    private fun showAuditLog() {
        val entries = DlpAuditLog.recent(this, 30)
        val text = if (entries.isEmpty()) {
            getString(R.string.admin_ai_audit_empty)
        } else {
            entries.joinToString("\n")
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_ai_audit_log)
            .setMessage(text)
            .setPositiveButton(R.string.action_confirm, null)
            .setNeutralButton(R.string.admin_ai_audit_clear) { _, _ ->
                DlpAuditLog.clear(this)
                aiStatus(R.string.admin_ai_audit_cleared)
            }
            .show()
    }

    // ------------------------------------------------------------ 내보내기/불러오기

    private fun startExport() {
        val checkBox = CheckBox(this).apply {
            text = getString(R.string.admin_export_include_key)
            isChecked = false
        }
        val warning = TextView(this).apply {
            text = getString(R.string.admin_export_include_key_warning)
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(checkBox)
            addView(warning)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_export)
            .setView(container)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                pendingExportIncludeKey = checkBox.isChecked
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.KOREA).format(Date())
                runCatching {
                    exportLauncher.launch("streamdeck-kiosk-config-$stamp.json")
                }.onFailure { message(R.string.admin_export_failed) }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun startImport() {
        val types = arrayOf("application/json", "text/plain", "application/octet-stream")
        runCatching { importLauncher.launch(types) }
            .onFailure { message(R.string.admin_import_failed) }
    }

    private fun writeConfigTo(uri: Uri) {
        val payload = config.normalized()
            .toJsonString(pretty = true, includeApiKey = pendingExportIncludeKey)
            .toByteArray(Charsets.UTF_8)
        val ok = runCatching {
            contentResolver.openOutputStream(uri)?.use { stream -> stream.write(payload) } != null
        }.getOrDefault(false)
        message(if (ok) R.string.admin_export_done else R.string.admin_export_failed)
    }

    private fun readConfigFrom(uri: Uri) {
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()

        val parsed = KioskConfig.fromJsonOrNull(text)
        if (parsed == null) {
            message(R.string.admin_import_failed)
            return
        }

        // 내보낼 때 API Key를 뺐다면, 기기에 저장된 같은 id 프로필의 키는 그대로 유지한다.
        val existingKeys = config.ai.profiles.associate { it.id to it.apiKey }
        val merged = parsed.copy(
            ai = parsed.ai.copy(
                profiles = parsed.ai.profiles.map { profile ->
                    profile.copy(apiKey = profile.apiKey.ifBlank { existingKeys[profile.id].orEmpty() })
                }
            )
        )
        saveConfig(merged)
        refreshAll()

        binding.messageText.text =
            getString(R.string.admin_import_done, merged.rows, merged.cols)
    }

    // ------------------------------------------------------------- 키오스크 제어

    private fun resumeKiosk() {
        applyIdleMinutesFromField()
        prefs.config = config
        prefs.kioskSuspended = false
        if (policy.isDeviceOwner) policy.applyPolicies(config)
        finish()
    }

    private fun confirmReleaseKiosk() {
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_release_confirm_title)
            .setMessage(R.string.admin_release_confirm_message)
            .setPositiveButton(R.string.action_confirm) { _, _ -> releaseKiosk() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /**
     * 키오스크 일시 종료.
     *
     * (1) 일시 종료 플래그를 **동기 커밋**해 어떤 경로로 MainActivity가 떠도 다시 잠기지 않게 하고,
     * (2) 잠금·정책·감시 서비스를 모두 해제한 뒤, (3) 잠금 해제 IPC 가 끝나기를 400ms 기다렸다가
     * **기본(제조사) 런처**를 직접 열고 **이 화면만** 닫는다(`finish`). 기본 런처가 없으면
     * 설정 화면으로 폴백한다.
     *
     * 예전에는 `finishAffinity()` 로 태스크 전체를 닫았다. 그러면 키오스크 화면(MainActivity)까지
     * 함께 사라져 태스크가 재생성되면서 2초 검은 화면이 뜨고, 그 사이 설정 화면 인텐트도 날아갔다.
     * MainActivity 는 일시 종료 상태에서 안내 배너와 상하단 바를 스스로 보여 주므로 살려 둔다.
     */
    private fun releaseKiosk() {
        // 동기 커밋(commit)이라 이 시점에 디스크에 확정된다.
        prefs.config = config
        prefs.kioskSuspended = true

        policy.releaseKiosk(this)
        KioskGuardService.stop(this)

        // stopLockTask() 는 시스템 서비스 IPC 라 곧바로 startActivity 하면 잠금 해제가 반영되기
        // 전에 요청이 들어가 취소될 수 있다. 400ms 뒤에 기본 런처(또는 설정)를 연다.
        window.decorView.postDelayed({
            openHomeOrSettings()
            finish()
        }, RELEASE_SETTINGS_DELAY_MS)
    }

    /** 기본 런처가 있으면 그 런처를, 없으면 설정 화면을 연다. */
    private fun openHomeOrSettings() {
        val launcher = policy.findStockLauncher()
        val intent = if (launcher != null) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(launcher)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "기본 런처/설정 화면 열기 실패", it) }
    }

    // ------------------------------------------------------- 진단 · 설정 직접 열기

    /**
     * 키오스크 진단 팝업.
     *
     * `adb` 를 붙일 수 없는 기기에서 '키오스크 일시 종료' 후 홈·설정이 왜 안 열리는지
     * 화면에서 바로 읽기 위한 화면이다. 본문은 모노스페이스·선택 가능 텍스트라 길게 눌러
     * 복사할 수 있고, 아래에 정책 해제 재시도 버튼을 둔다. 다이얼로그 버튼으로
     * 와이파이 설정·설정 앱을 직접 열 수 있다.
     */
    private fun showKioskDiagnostics() {
        lateinit var dialog: AlertDialog
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(monospaceReport(policy.diagnose(this@AdminActivity)))
            addView(
                TextView(this@AdminActivity).apply {
                    text = getString(R.string.admin_diagnose_hint)
                    textSize = 11f
                    setPadding(0, dp(6), 0, dp(4))
                }
            )
            addView(
                Button(this@AdminActivity).apply {
                    text = getString(R.string.admin_diagnose_retry)
                    setOnClickListener { retryReleaseKiosk() }
                }
            )
            // 공장 초기화 없이 이미 프로비저닝된 기기를 복구하는 수단.
            // 초기 설정이 끝나지 않아 user_setup_complete 가 0 으로 남은 기기에서,
            // 셋업 마법사를 마저 끝내 시스템이 그 플래그를 직접 기록하게 한다.
            addView(
                Button(this@AdminActivity).apply {
                    text = getString(R.string.admin_diagnose_setup_wizard)
                    setOnClickListener {
                        dialog.dismiss()
                        finishSetupWizard()
                    }
                }
            )
        }

        dialog = AlertDialog.Builder(this)
            .setTitle(R.string.admin_diagnose_title)
            .setView(container)
            .setPositiveButton(R.string.admin_diagnose_wifi) { _, _ ->
                openSettingsScreen(Settings.ACTION_WIFI_SETTINGS)
            }
            .setNeutralButton(R.string.admin_diagnose_settings) { _, _ ->
                openSettingsScreen(Settings.ACTION_SETTINGS)
            }
            .setNegativeButton(R.string.admin_diagnose_close, null)
            .show()
    }

    /**
     * 초기 설정 마법사(Setup Wizard)를 다시 띄워 초기 설정을 마저 끝낸다.
     *
     * `user_setup_complete` 는 Device Owner 가 `setSecureSetting` 으로 쓸 수 없다
     * (`SecurityException: Device owners cannot update user_setup_complete`).
     * 그래서 이미 QR 프로비저닝된 기기는 공장 초기화 대신, 시스템 셋업 마법사를
     * 정상 종료시켜 시스템이 그 플래그를 직접 기록하게 한다.
     *
     * 순서: 일시 종료 플래그 저장 → 잠금·정책 해제 → 잠금 해제 IPC 반영(400ms) 대기 →
     * 셋업 마법사 활성화·실행. 마법사를 마치고 홈이 열리면 사용자가 관리자 설정에서
     * `저장하고 키오스크 시작` 을 누르면 다시 잠긴다.
     */
    private fun finishSetupWizard() {
        val wizard = policy.findSetupWizard()
        if (wizard == null) {
            val text = getString(R.string.admin_setup_wizard_not_found)
            binding.messageText.text = text
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            return
        }

        prefs.kioskSuspended = true
        policy.releaseKiosk(this)
        KioskGuardService.stop(this)

        // 꺼져 있는 셋업 마법사도 실행할 수 있게 Device Owner 권한으로 다시 켠다.
        policy.enableSystemApp(wizard.packageName)

        val intent = Intent(Intent.ACTION_MAIN)
            .setComponent(wizard)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        message(R.string.admin_setup_wizard_running)

        // stopLockTask() 는 시스템 서비스 IPC 라 곧바로 startActivity 하면 잠금 해제가
        // 반영되기 전에 요청이 들어가 취소될 수 있다. 일시 종료와 같은 지연을 둔다.
        window.decorView.postDelayed({
            val failure = runCatching { startActivity(intent) }.exceptionOrNull()
            if (failure == null) {
                finish()
            } else {
                Log.w(TAG, "초기 설정 마법사 실행 실패: ${wizard.flattenToShortString()}", failure)
                val text = getString(
                    R.string.admin_setup_wizard_failed,
                    wizard.flattenToShortString(),
                    "${failure.javaClass.simpleName}: ${failure.message ?: "메시지 없음"}",
                )
                binding.messageText.text = text
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            }
        }, SETUP_WIZARD_LAUNCH_DELAY_MS)
    }

    /**
     * 정책 해제를 다시 실행하고 단계별 결과를 다이얼로그로 보여 준다.
     *
     * 일시 종료 플래그나 감시 서비스는 건드리지 않는다(진단·재시도 전용).
     * 결과 팝업에서 바로 와이파이 설정을 열어 해제가 실제로 통했는지 확인할 수 있다.
     */
    private fun retryReleaseKiosk() {
        val report = policy.releaseKioskWithReport(this)

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_diagnose_release_title)
            .setView(monospaceReport(report.joinToString("\n")))
            .setPositiveButton(R.string.admin_diagnose_wifi) { _, _ ->
                openSettingsScreen(Settings.ACTION_WIFI_SETTINGS)
            }
            .setNeutralButton(R.string.admin_diagnose_settings) { _, _ ->
                openSettingsScreen(Settings.ACTION_SETTINGS)
            }
            .setNegativeButton(R.string.admin_diagnose_close, null)
            .show()
    }

    /** 모노스페이스·선택 가능한 보고서 본문을 스크롤 영역에 담아 돌려준다. */
    private fun monospaceReport(text: String): ScrollView {
        val body = TextView(this).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        return ScrollView(this).apply {
            addView(body)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * REPORT_HEIGHT_FRACTION).toInt(),
            )
        }
    }

    /**
     * 설정 인텐트를 직접 연다.
     *
     * 1) `Intent(action)` 을 먼저 시도하고, 2) 실패하면 `com.android.settings` 의 실행
     * 인텐트([android.content.pm.PackageManager.getLaunchIntentForPackage])로 한 번 더
     * 시도한다. 일부 기기에서 `ACTION_SETTINGS`·`ACTION_WIFI_SETTINGS` 해석이
     * 막히는 경우(잠금 태스크·정책 잔여 상태) 둘 다 실패하므로, 그때는 두 예외를 합쳐
     * 화면과 토스트로 알린다.
     */
    private fun openSettingsScreen(action: String) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
            return
        } catch (t: Throwable) {
            Log.w(TAG, "설정 화면 열기 실패: $action — 설정 앱 실행 인텐트로 재시도", t)
        }

        val fallback = packageManager.getLaunchIntentForPackage(SETTINGS_PACKAGE)
        if (fallback != null) {
            try {
                startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (t: Throwable) {
                Log.w(TAG, "설정 앱 실행 인텐트도 실패: $action", t)
                showSettingsOpenFailure(action, t)
                return
            }
        }

        showSettingsOpenFailure(action, null)
    }

    /** 설정 화면 열기 실패를 화면·토스트로 알린다. */
    private fun showSettingsOpenFailure(action: String, cause: Throwable?) {
        val reason = cause?.let { "${it.javaClass.simpleName}: ${it.message ?: "메시지 없음"}" }
            ?: "$SETTINGS_PACKAGE 실행 인텐트 없음"
        val text = getString(R.string.admin_settings_open_failed, action, reason)
        binding.messageText.text = text
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------ 슬롯(버튼) 목록

    private fun refreshSlotList() {
        binding.slotContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (slot in 0 until config.slotCount) {
            val rowBinding = ItemSlotBinding.inflate(inflater, binding.slotContainer, false)
            bindSlotRow(rowBinding, slot)
            binding.slotContainer.addView(rowBinding.root)
        }
    }

    private fun bindSlotRow(row: ItemSlotBinding, slot: Int) {
        val tile = config.tileAt(slot)
        row.slotIndex.text = (slot + 1).toString()

        when {
            tile.isAiChat -> {
                val profile = config.aiProfileFor(tile)
                row.slotIcon.setImageResource(AiIcons.drawableFor(profile?.provider))
                row.slotTitle.text = tile.label.ifBlank {
                    profile?.displayName ?: getString(R.string.ai_chat_title)
                }
                row.slotSubtitle.text = profile?.let {
                    getString(R.string.admin_slot_ai_profile, it.displayName)
                } ?: getString(R.string.admin_slot_builtin_ai)
            }

            tile.isEmpty -> {
                row.slotIcon.setImageResource(R.drawable.ic_tile_empty)
                row.slotTitle.text = getString(R.string.admin_slot_empty_title)
                row.slotSubtitle.text = getString(R.string.admin_slot_empty_subtitle)
            }

            else -> {
                row.slotIcon.setImageDrawable(AppLauncher.iconOf(this, tile.packageName))
                row.slotTitle.text = tile.label.ifBlank {
                    AppLauncher.labelOf(this, tile.packageName)
                }
                row.slotSubtitle.text = tile.packageName
            }
        }

        row.labelButton.isEnabled = !tile.isEmpty
        row.colorButton.isEnabled = !tile.isEmpty
        row.clearButton.isEnabled = !tile.isEmpty

        row.pickAppButton.setOnClickListener { showAppPicker(slot) }
        row.labelButton.setOnClickListener { showLabelDialog(slot) }
        row.colorButton.setOnClickListener { showColorDialog(slot) }
        row.clearButton.setOnClickListener {
            saveConfig(config.withTile(slot, KioskTile()))
            message(R.string.admin_saved)
        }
    }

    private fun showAppPicker(slot: Int) {
        val apps = installedApps
        if (apps.isNullOrEmpty()) {
            message(R.string.admin_apps_loading)
            loadInstalledApps(afterLoad = { showAppPicker(slot) })
            return
        }

        val profiles = config.ai.profiles
        val items = ArrayList<String>()
        profiles.forEach { items.add(getString(R.string.admin_pick_ai_profile, it.displayName)) }
        items.add(getString(R.string.admin_pick_builtin_ai))
        apps.forEach { items.add("${it.label}  ·  ${it.packageName}") }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_pick_app)
            .setItems(items.toTypedArray()) { _, which ->
                val current = config.tileAt(slot)
                if (which < profiles.size) {
                    saveConfig(
                        config.withTile(
                            slot,
                            current.copy(
                                type = KioskTile.TYPE_AI_CHAT,
                                packageName = "",
                                aiProfileId = profiles[which].id,
                                color = if (current.isAiChat) current.color else KioskTile.AI_CHAT_COLOR,
                            )
                        )
                    )
                } else if (which == profiles.size) {
                    // 프로필을 고르지 않은 예전 방식 타일: 첫 프로필을 쓴다.
                    saveConfig(
                        config.withTile(
                            slot,
                            current.copy(
                                type = KioskTile.TYPE_AI_CHAT,
                                packageName = "",
                                aiProfileId = "",
                                color = if (current.isAiChat) current.color else KioskTile.AI_CHAT_COLOR,
                            )
                        )
                    )
                } else {
                    val app = apps[which - profiles.size - 1]
                    val keepLabel = if (current.packageName == app.packageName) current.label else ""
                    saveConfig(
                        config.withTile(
                            slot,
                            current.copy(
                                type = KioskTile.TYPE_APP,
                                packageName = app.packageName,
                                label = keepLabel,
                            )
                        )
                    )
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showLabelDialog(slot: Int) {
        val tile = config.tileAt(slot)
        if (tile.isEmpty) return

        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = getString(R.string.admin_label_hint)
            setText(tile.label)
            setSelection(text.length)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_edit_label)
            .setView(input)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                saveConfig(config.withTile(slot, tile.copy(label = input.text.toString().trim())))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showColorDialog(slot: Int) {
        val tile = config.tileAt(slot)
        if (tile.isEmpty) return

        val names = ColorUtil.PALETTE.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_pick_color)
            .setItems(names) { _, which ->
                saveConfig(config.withTile(slot, tile.copy(color = ColorUtil.PALETTE[which].value)))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ 상태 표시

    private fun refreshAll() {
        suppressListeners = true

        binding.rowsSpinner.setSelection((config.rows - 1).coerceIn(0, KioskConfig.MAX_ROWS - 1), false)
        binding.colsSpinner.setSelection((config.cols - 1).coerceIn(0, KioskConfig.MAX_COLS - 1), false)
        binding.gridSummary.text = getString(
            R.string.admin_grid_summary,
            config.rows,
            config.cols,
            config.slotCount,
        )

        binding.bootSwitch.isChecked = config.options.bootAutostart
        binding.idleSwitch.isChecked = config.options.idleReturnEnabled
        binding.floatingSwitch.isChecked = config.options.floatingHomeEnabled
        binding.keepScreenSwitch.isChecked = config.options.keepScreenOn
        binding.accountSwitch.isChecked = config.options.blockAccountChanges

        val minutes = config.options.idleReturnMinutes.toString()
        if (binding.idleMinutesEdit.text?.toString() != minutes) {
            binding.idleMinutesEdit.setText(minutes)
        }

        val options = config.options
        binding.deviceLabelEdit.setText(options.deviceLabel)
        binding.dlpAlertSwitch.isChecked = options.dlpAlertEnabled
        binding.smtpHostEdit.setText(options.smtpHost)
        binding.smtpPortEdit.setText(options.smtpPort.toString())
        binding.smtpFromEdit.setText(options.smtpFrom)
        binding.smtpToEdit.setText(options.smtpTo)
        binding.includePromptSwitch.isChecked = options.includePromptInAlert
        binding.autoUpdateSwitch.isChecked = options.autoUpdateEnabled
        binding.updateCheckUrlEdit.setText(options.updateCheckUrl)

        suppressListeners = false

        refreshAiProfileSpinner()
        loadAiFields()
        refreshSlotList()
        refreshOverlayState()
        refreshStatusText()
        refreshAccountState()
    }

    private fun refreshStatusText() {
        val ownerText = if (policy.isDeviceOwner) {
            getString(R.string.admin_owner_yes)
        } else {
            getString(R.string.admin_owner_no)
        }
        @Suppress("DEPRECATION")
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "-"

        binding.statusText.text = getString(
            R.string.admin_status_format,
            ownerText,
            versionName,
            Build.VERSION.RELEASE ?: "-",
        )
    }

    private fun refreshAccountState() {
        val restrictedNow = policy.isDeviceOwner && policy.isAccountRestricted()
        binding.accountStateText.text = when {
            !config.options.blockAccountChanges -> getString(R.string.admin_account_state_off)
            restrictedNow -> getString(R.string.admin_account_state_on)
            else -> getString(R.string.admin_account_state_pending)
        }
    }

    private fun refreshOverlayState() {
        val granted = Settings.canDrawOverlays(this)
        binding.overlayPermissionButton.isEnabled = !granted
        binding.overlayPermissionButton.text = getString(
            if (granted) R.string.admin_overlay_granted else R.string.admin_overlay_missing
        )
    }

    private fun ensureOverlayPermission() {
        if (Settings.canDrawOverlays(this)) return
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { overlayPermissionLauncher.launch(intent) }
            .onFailure { message(R.string.admin_overlay_failed) }
    }

    private fun syncGuardService() {
        if (prefs.kioskSuspended) return
        KioskGuardService.sync(this, config.options)
    }

    // ------------------------------------------------------------------ 유틸

    private fun saveConfig(newConfig: KioskConfig) {
        config = newConfig.normalized()
        prefs.config = config
        refreshSlotList()
        binding.gridSummary.text = getString(
            R.string.admin_grid_summary,
            config.rows,
            config.cols,
            config.slotCount,
        )
        // 슬롯 앱이 바뀌면 잠금 태스크 허용 목록만 즉시 갱신한다.
        policy.updateLockTaskPackages(config)
    }

    private fun loadInstalledApps(afterLoad: (() -> Unit)? = null) {
        if (loadingApps) return
        loadingApps = true
        Thread {
            val apps = runCatching { InstalledApps.load(this) }.getOrDefault(emptyList())
            runOnUiThread {
                loadingApps = false
                installedApps = apps
                afterLoad?.invoke()
            }
        }.start()
    }

    private fun message(@StringRes resId: Int) {
        binding.messageText.text = getString(resId)
    }

    private fun aiStatus(@StringRes resId: Int) {
        binding.aiStatusText.text = getString(resId)
    }

    private fun aiStatus(text: String) {
        binding.aiStatusText.text = text
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "AdminActivity"

        /** 설정 앱 패키지(실행 인텐트 폴백용). */
        private const val SETTINGS_PACKAGE = "com.android.settings"

        /** 잠금 해제(stopLockTask) IPC 가 끝나기를 기다리는 시간. */
        private const val RELEASE_SETTINGS_DELAY_MS = 400L

        /** 초기 설정 마법사를 띄우기 전 잠금 해제 IPC 반영 대기 시간. */
        private const val SETUP_WIZARD_LAUNCH_DELAY_MS = 400L

        /** 진단 팝업 본문 스크롤 영역 높이(화면 높이 대비). */
        private const val REPORT_HEIGHT_FRACTION = 0.5f

        private val PROVIDERS = listOf(
            AiSettings.PROVIDER_OPENAI,
            AiSettings.PROVIDER_GEMINI,
            AiSettings.PROVIDER_CLAUDE,
        )
    }
}
