package com.company.streamdeckkiosk

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.company.streamdeckkiosk.data.KioskConfig
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.data.KioskTile
import com.company.streamdeckkiosk.databinding.ActivityMainBinding
import com.company.streamdeckkiosk.databinding.ItemTileBinding
import com.company.streamdeckkiosk.policy.KioskPolicyManager
import com.company.streamdeckkiosk.service.KioskGuardService
import com.company.streamdeckkiosk.ui.PinDialog
import com.company.streamdeckkiosk.update.AppUpdater
import com.company.streamdeckkiosk.util.AiIcons
import com.company.streamdeckkiosk.util.AppLauncher
import com.company.streamdeckkiosk.util.ColorUtil
import com.company.streamdeckkiosk.util.KioskRuntime
import com.company.streamdeckkiosk.util.SystemUi

/**
 * 스트림덱 스타일 키오스크 런처(홈) 화면.
 *
 * - 설정된 행×열(1×1~3×3)에 등록된 앱 타일을 표시한다.
 * - Device Owner라면 잠금 태스크로 들어가 홈·최근 앱·상단바·설정 진입을 막는다.
 * - 화면 오른쪽 위 모서리를 5번 두드리면 관리자 PIN 입력창이 뜨고,
 *   PIN이 맞으면 관리자 설정으로 들어간다.
 * - 일시 종료 상태([KioskPreferences.kioskSuspended])에서는 어떤 인텐트로 열려도 자동으로
 *   다시 잠그지 않는다. 재개는 관리자 설정의 '저장하고 키오스크 시작'으로만 한다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: KioskPreferences
    private lateinit var policy: KioskPolicyManager

    private var config: KioskConfig = KioskConfig()
    private var cornerTapCount = 0
    private var cornerTapFirstAt = 0L
    private var pinDialogShowing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = KioskPreferences(this)
        policy = KioskPolicyManager(this)
        config = prefs.config

        // 시작 시 자동 업데이트 확인(6시간 쿨다운). 새 버전이 있으면 Device Owner 권한으로
        // 백그라운드에서 조용히 내려받아 설치한다.
        AppUpdater(this).maybeAutoCheck(config.options, policy.isDeviceOwner)

        // 일시 종료 상태라면 상단바·하단 내비게이션바를 살린 일반 화면으로, 아니면 전체 화면으로.
        if (prefs.kioskSuspended) SystemUi.clearImmersive(window) else SystemUi.applyImmersive(window)
        binding.tileGrid.gap = resources.getDimensionPixelSize(R.dimen.tile_gap)

        setupSuspendedBanner()

        // 뒤로가기로 키오스크 밖으로 나가지 못하게 막는다.
        onBackPressedDispatcher.addCallback(this) { /* no-op */ }

        renderTiles()
        updateStatusBanner()
    }

    override fun onResume() {
        super.onResume()
        config = prefs.config
        applyWindowFlags()
        renderTiles()
        updateStatusBanner()

        if (prefs.kioskSuspended) {
            // 일시 종료 상태: 어떤 경로(홈 버튼·런처 아이콘·알림)로 이 화면이 다시 떠도
            // 잠금 태스크와 감시 서비스를 확실히 풀어 두고, enterKiosk 는 절대 호출하지 않는다.
            // 상단바·홈/뒤로가기 내비게이션바도 즉시 되살린다.
            SystemUi.clearImmersive(window)
            // stopLockTask 는 포커스가 없거나 다른 태스크가 잠겨 있으면 무시되므로,
            // 이 태스크에서 잠금이 감지되면 정책까지 풀어 OS 가 강제로 벗어나게 한다.
            val wasInLockTask = policy.isInLockTask(this)
            if (wasInLockTask) policy.exitLockTask(this)
            if (wasInLockTask && policy.isDeviceOwner) policy.releaseKiosk(this)
            KioskGuardService.stop(this)
        } else {
            SystemUi.applyImmersive(window)
            policy.enterKiosk(this, config)
            syncGuardService()
        }

        KioskRuntime.markKioskShown()
    }

    override fun onPause() {
        KioskRuntime.markKioskHidden()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 일시 종료 상태는 앱을 다시 열어도 풀지 않는다(관리자 설정에서만 재개).
        updateStatusBanner()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !pinDialogShowing) {
            handleCornerTap(ev.x, ev.y)
        }
        return super.dispatchTouchEvent(ev)
    }

    // ----------------------------------------------------------- 화면 그리기

    private fun renderTiles() {
        val count = config.slotCount
        binding.tileGrid.columns = config.cols
        binding.tileGrid.removeAllViews()

        val inflater = LayoutInflater.from(this)
        for (slot in 0 until count) {
            val tile = config.tileAt(slot)
            val itemBinding = ItemTileBinding.inflate(inflater, binding.tileGrid, false)
            bindTile(itemBinding, tile)
            binding.tileGrid.addView(itemBinding.root)
        }

        val hasAnyTile = (0 until count).any { !config.tileAt(it).isEmpty }
        binding.emptyHint.visibility = if (hasAnyTile) View.GONE else View.VISIBLE
    }

    private fun bindTile(itemBinding: ItemTileBinding, tile: KioskTile) {
        val fallbackColor = ContextCompat.getColor(this, R.color.kiosk_tile_default)
        val tileColor = ColorUtil.parse(tile.color, fallbackColor)

        itemBinding.root.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = resources.getDimension(R.dimen.tile_corner)
            setColor(tileColor)
        }

        if (tile.isEmpty) {
            itemBinding.tileIcon.setImageDrawable(null)
            itemBinding.tileIcon.visibility = View.GONE
            itemBinding.tileLabel.text = getString(R.string.main_tile_empty)
            itemBinding.tileLabel.setTextColor(ContextCompat.getColor(this, R.color.kiosk_text_dim))
            itemBinding.root.alpha = 0.35f
            itemBinding.root.setOnClickListener {
                KioskRuntime.markInteraction()
                Toast.makeText(this, R.string.main_tile_empty_toast, Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (tile.isAiChat) {
            val profile = config.aiProfileFor(tile)
            val contentColor = ColorUtil.contrastTextColor(tileColor)
            // 프로바이더별 브랜드 스타일 아이콘(OpenAI·Gemini·Claude) + 배경 대비 틴트.
            itemBinding.tileIcon.setImageResource(AiIcons.drawableFor(profile?.provider))
            itemBinding.tileIcon.imageTintList = ColorStateList.valueOf(contentColor)
            itemBinding.tileIcon.visibility = View.VISIBLE
            itemBinding.tileLabel.text = tile.label.ifBlank {
                profile?.displayName ?: getString(R.string.ai_chat_title)
            }
            itemBinding.tileLabel.setTextColor(contentColor)
            itemBinding.root.alpha = 1f
            itemBinding.root.setOnClickListener {
                KioskRuntime.markInteraction()
                startActivity(
                    Intent(this, AiDlpChatActivity::class.java).putExtra(
                        AiDlpChatActivity.EXTRA_AI_PROFILE_ID,
                        tile.aiProfileId,
                    )
                )
            }
            return
        }

        itemBinding.tileIcon.imageTintList = null
        itemBinding.tileIcon.setImageDrawable(AppLauncher.iconOf(this, tile.packageName))
        itemBinding.tileIcon.visibility = View.VISIBLE
        itemBinding.tileLabel.text =
            tile.label.ifBlank { AppLauncher.labelOf(this, tile.packageName) }
        itemBinding.tileLabel.setTextColor(ColorUtil.contrastTextColor(tileColor))
        itemBinding.root.alpha = 1f
        itemBinding.root.setOnClickListener {
            KioskRuntime.markInteraction()
            val launched = AppLauncher.launch(this, tile.packageName)
            if (!launched) {
                Toast.makeText(
                    this,
                    getString(
                        R.string.main_launch_failed,
                        AppLauncher.labelOf(this, tile.packageName)
                    ),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun applyWindowFlags() {
        if (config.options.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun updateStatusBanner() {
        if (prefs.kioskSuspended) {
            binding.suspendedBanner.visibility = View.VISIBLE
            binding.statusText.text = getString(R.string.main_suspended_banner)
        } else {
            binding.suspendedBanner.visibility = View.GONE
        }
    }

    /**
     * 일시 종료 배너의 동작.
     *
     * - 배너 글씨를 누르거나 ‘설정 앱 열기’를 누르면 태블릿 설정 화면이 열린다.
     * - ‘키오스크 다시 시작’을 누르면 잠금 없이 다시 키오스크 모드로 돌아간다.
     */
    private fun setupSuspendedBanner() {
        binding.statusText.setOnClickListener { openSystemSettings() }
        binding.openSettingsButton.setOnClickListener { openSystemSettings() }
        binding.resumeKioskButton.setOnClickListener { resumeKioskFromBanner() }
    }

    /** 태블릿 설정 화면을 직접 연다. (홈 런처를 거치지 않아 검은 화면이 끼지 않는다) */
    private fun openSystemSettings() {
        val intent = Intent(Settings.ACTION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching {
            startActivity(intent)
            true
        }.getOrDefault(false)
        if (!opened) {
            Toast.makeText(this, R.string.main_open_settings_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** 배너의 ‘키오스크 다시 시작’: 일시 종료를 풀고 곧바로 다시 잠근다. */
    private fun resumeKioskFromBanner() {
        prefs.kioskSuspended = false
        config = prefs.config
        SystemUi.applyImmersive(window)
        policy.enterKiosk(this, config)
        syncGuardService()
        updateStatusBanner()
    }

    private fun syncGuardService() {
        if (prefs.kioskSuspended) {
            KioskGuardService.stop(this)
        } else {
            KioskGuardService.sync(this, config.options)
        }
    }

    // ------------------------------------------------------- 관리자 진입(히든)

    private fun handleCornerTap(x: Float, y: Float) {
        val hotspot = resources.getDimensionPixelSize(R.dimen.admin_hotspot).toFloat()
        val width = binding.root.width
        if (width <= 0 || x < width - hotspot || y > hotspot) return

        val now = SystemClock.elapsedRealtime()
        if (now - cornerTapFirstAt > CORNER_TAP_WINDOW_MS) {
            cornerTapFirstAt = now
            cornerTapCount = 0
        }
        cornerTapCount++
        if (cornerTapCount >= CORNER_TAP_COUNT) {
            cornerTapCount = 0
            cornerTapFirstAt = 0L
            requestAdminAccess()
        }
    }

    private fun requestAdminAccess() {
        pinDialogShowing = true
        PinDialog.show(
            context = this,
            prefs = prefs,
            onSuccess = {
                pinDialogShowing = false
                openAdmin()
            },
            onCancel = { pinDialogShowing = false },
        )
    }

    private fun openAdmin() {
        // 관리자 화면에서는 상단바·설정을 써야 하므로 잠금만 잠시 푼다.
        policy.prepareForAdmin(this)
        startActivity(Intent(this, AdminActivity::class.java))
    }

    companion object {
        private const val CORNER_TAP_COUNT = 5
        private const val CORNER_TAP_WINDOW_MS = 3_000L
    }
}
