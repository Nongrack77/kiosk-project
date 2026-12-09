package com.company.streamdeckkiosk

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.company.streamdeckkiosk.ai.AiClient
import com.company.streamdeckkiosk.ai.AiResult
import com.company.streamdeckkiosk.ai.ChatMessage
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
 * - AI 채팅(DLP) 설정: 프로바이더/Base URL/모델/API Key/시스템 프롬프트/DLP 규칙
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

    // ------------------------------------------------------------------ 버튼들

    private fun setupButtons() {
        binding.overlayPermissionButton.setOnClickListener { ensureOverlayPermission() }
        binding.savePinButton.setOnClickListener { savePin() }
        binding.exportButton.setOnClickListener { startExport() }
        binding.importButton.setOnClickListener { startImport() }
        binding.resumeKioskButton.setOnClickListener { resumeKiosk() }
        binding.releaseKioskButton.setOnClickListener { confirmReleaseKiosk() }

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
        binding.aiProviderSpinner.adapter = simpleSpinnerAdapter(
            listOf(
                getString(R.string.ai_provider_openai),
                getString(R.string.ai_provider_gemini),
                getString(R.string.ai_provider_claude),
            )
        )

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
    }

    private fun loadAiFields() {
        val ai = config.ai
        suppressListeners = true
        binding.aiProviderSpinner.setSelection(
            PROVIDERS.indexOf(ai.provider).coerceAtLeast(0),
            false,
        )
        binding.aiBaseUrlEdit.setText(ai.baseUrl)
        binding.aiModelEdit.setText(ai.model)
        binding.aiApiKeyEdit.setText("")
        binding.aiApiKeyEdit.hint = if (ai.apiKey.isNotBlank()) {
            getString(R.string.admin_ai_api_key_saved)
        } else {
            getString(R.string.admin_ai_api_key_hint)
        }
        binding.aiSystemPromptEdit.setText(ai.systemPrompt)
        binding.aiKeywordsEdit.setText(ai.keywords.joinToString(", "))
        binding.aiRegexEdit.setText(
            ai.regexes.joinToString("\n") { rule ->
                if (rule.name.isBlank()) rule.pattern else "${rule.name}=${rule.pattern}"
            }
        )
        suppressListeners = false
    }

    /** AI 설정을 저장한다. 정규식이 잘못됐으면 false. */
    private fun saveAiSettings(showMessage: Boolean): Boolean {
        val provider = PROVIDERS[
            binding.aiProviderSpinner.selectedItemPosition.coerceIn(0, PROVIDERS.lastIndex)
        ]
        val baseUrl = binding.aiBaseUrlEdit.text?.toString()?.trim().orEmpty()
        val model = binding.aiModelEdit.text?.toString()?.trim().orEmpty()
        val typedKey = binding.aiApiKeyEdit.text?.toString()?.trim().orEmpty()
        val systemPrompt = binding.aiSystemPromptEdit.text?.toString()?.trim().orEmpty()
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

        val effectiveKey = if (typedKey.isNotBlank()) typedKey else config.ai.apiKey
        config = config.copy(
            ai = config.ai.copy(
                provider = provider,
                baseUrl = baseUrl.ifBlank { AiSettings.baseUrlFor(provider) },
                model = model,
                apiKey = effectiveKey,
                systemPrompt = systemPrompt.ifBlank { AiSettings.DEFAULT_SYSTEM_PROMPT },
                keywords = keywords,
                regexes = rules,
            )
        )
        prefs.config = config
        loadAiFields()

        if (showMessage) aiStatus(R.string.admin_ai_saved)
        return true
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
        val settings = config.ai
        if (settings.apiKey.isBlank()) {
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
        prefs.clearApiKey()
        config = config.copy(ai = config.ai.copy(apiKey = ""))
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

        // 내보낼 때 API Key를 뺐다면, 기기에 저장된 키는 그대로 유지한다.
        val merged = parsed.copy(
            ai = parsed.ai.copy(apiKey = parsed.ai.apiKey.ifBlank { config.ai.apiKey })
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

    private fun releaseKiosk() {
        prefs.config = config
        prefs.kioskSuspended = true
        policy.releaseKiosk(this)
        KioskGuardService.stop(this)

        // 잠금이 풀린 상태이므로 IT 담당자가 바로 쓸 수 있게 설정 화면을 열어 준다.
        val settingsIntent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(settingsIntent) }
        finishAffinity()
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
                row.slotIcon.setImageResource(R.drawable.ic_ai_chat)
                row.slotTitle.text = tile.label.ifBlank { getString(R.string.ai_chat_title) }
                row.slotSubtitle.text = getString(R.string.admin_slot_builtin_ai)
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

        val items = ArrayList<String>()
        items.add(getString(R.string.admin_pick_builtin_ai))
        apps.forEach { items.add("${it.label}  ·  ${it.packageName}") }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_pick_app)
            .setItems(items.toTypedArray()) { _, which ->
                val current = config.tileAt(slot)
                if (which == 0) {
                    saveConfig(
                        config.withTile(
                            slot,
                            current.copy(
                                type = KioskTile.TYPE_AI_CHAT,
                                packageName = "",
                                color = if (current.isAiChat) current.color else KioskTile.AI_CHAT_COLOR,
                            )
                        )
                    )
                } else {
                    val app = apps[which - 1]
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

        suppressListeners = false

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
        private val PROVIDERS = listOf(
            AiSettings.PROVIDER_OPENAI,
            AiSettings.PROVIDER_GEMINI,
            AiSettings.PROVIDER_CLAUDE,
        )
    }
}
