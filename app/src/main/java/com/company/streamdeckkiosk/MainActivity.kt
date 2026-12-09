package com.company.streamdeckkiosk

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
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

        // 앱 서랍에서 'Kdind Kiosk'를 직접 눌러 실행했다면 키오스크를 다시 켠다.
        resumeKioskIfLaunchedFromDrawer(intent)

        SystemUi.applyImmersive(window)
        binding.tileGrid.gap = resources.getDimensionPixelSize(R.dimen.tile_gap)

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
            policy.exitLockTask(this)
        } else {
            policy.enterKiosk(this, config)
        }

        syncGuardService()
        KioskRuntime.markKioskShown()
    }

    override fun onPause() {
        KioskRuntime.markKioskHidden()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        resumeKioskIfLaunchedFromDrawer(intent)
    }

    /**
     * 앱 서랍(LAUNCHER)에서 직접 실행한 경우, 일시 종료 상태였다면 키오스크를 다시 켠다.
     * 홈(별칭)으로 복귀한 경우에는 일시 종료 상태를 그대로 둔다.
     */
    private fun resumeKioskIfLaunchedFromDrawer(intent: Intent?) {
        val categories = intent?.categories ?: return
        val fromDrawer = categories.contains(Intent.CATEGORY_LAUNCHER) &&
            !categories.contains(Intent.CATEGORY_HOME)
        if (fromDrawer && prefs.kioskSuspended) {
            prefs.kioskSuspended = false
        }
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
            itemBinding.tileIcon.setImageResource(R.drawable.ic_ai_chat)
            itemBinding.tileIcon.visibility = View.VISIBLE
            itemBinding.tileLabel.text = tile.label.ifBlank {
                profile?.displayName ?: getString(R.string.ai_chat_title)
            }
            itemBinding.tileLabel.setTextColor(ColorUtil.contrastTextColor(tileColor))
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
            binding.statusText.visibility = View.VISIBLE
            binding.statusText.text = getString(R.string.main_suspended_banner)
        } else {
            binding.statusText.visibility = View.GONE
        }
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
