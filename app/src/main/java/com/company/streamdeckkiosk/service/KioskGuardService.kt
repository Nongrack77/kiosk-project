package com.company.streamdeckkiosk.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.company.streamdeckkiosk.MainActivity
import com.company.streamdeckkiosk.R
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.util.KioskRuntime
import kotlin.math.abs

/**
 * 키오스크 보조 서비스.
 *
 * 1) 허용 앱을 쓰는 동안 화면 위에 작은 플로팅 홈 버튼을 띄워 언제든 키오스크로 돌아올 수 있게 한다.
 * 2) 키오스크 화면을 벗어난 채 설정한 시간이 지나면 자동으로 키오스크 화면을 다시 띄운다.
 *
 * 두 기능 모두 '다른 앱 위에 표시(SYSTEM_ALERT_WINDOW)' 권한이 있어야
 * 백그라운드에서도 화면을 띄울 수 있다. 권한이 없으면 조용히 동작하지 않는다.
 */
class KioskGuardService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private lateinit var preferences: KioskPreferences

    private var overlayView: View? = null

    private val idleCheck = object : Runnable {
        override fun run() {
            checkIdleReturn()
            handler.postDelayed(this, IDLE_CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = KioskPreferences(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ensureNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        applyOverlay(preferences.config.options.floatingHomeEnabled)

        handler.removeCallbacks(idleCheck)
        handler.postDelayed(idleCheck, IDLE_CHECK_INTERVAL_MS)

        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- 알림

    private fun startForegroundNotification() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_kiosk_notification)
            .setContentTitle(getString(R.string.guard_notification_title))
            .setContentText(getString(R.string.guard_notification_text))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    // ------------------------------------------------------- 플로팅 홈 버튼

    private fun applyOverlay(show: Boolean) {
        if (!show || !Settings.canDrawOverlays(this)) {
            removeOverlay()
            return
        }
        if (overlayView != null) return

        val size = dp(56)
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val metrics = resources.displayMetrics
            x = (metrics.widthPixels - size - dp(12)).coerceAtLeast(0)
            y = (metrics.heightPixels * 0.68f).toInt()
        }

        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_floating_home)
            contentDescription = getString(R.string.guard_floating_home_description)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#D91E5FD9"))
                setStroke(dp(1), Color.parseColor("#66FFFFFF"))
            }
            elevation = dp(6).toFloat()
        }

        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f

        view.setOnTouchListener { touched, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downX = event.rawX
                    downY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downX).toInt()
                    params.y = startY + (event.rawY - downY).toInt()
                    runCatching { windowManager.updateViewLayout(touched, params) }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - downX) + abs(event.rawY - downY)
                    if (moved < dp(8)) {
                        KioskRuntime.markInteraction()
                        bringKioskToFront()
                    }
                    true
                }

                else -> false
            }
        }

        runCatching { windowManager.addView(view, params) }
            .onSuccess { overlayView = view }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        runCatching { windowManager.removeView(view) }
    }

    // ---------------------------------------------------- 무조작 자동 복귀

    private fun checkIdleReturn() {
        val options = preferences.config.options
        if (!options.idleReturnEnabled) return
        if (preferences.kioskSuspended) return
        if (KioskRuntime.adminSessionActive) return
        if (KioskRuntime.kioskScreenVisible || KioskRuntime.chatScreenVisible) return

        val hiddenSince = KioskRuntime.kioskHiddenSince
        if (hiddenSince <= 0L) return

        val idleMillis = options.idleReturnMinutes.coerceIn(1, 120) * 60_000L
        if (SystemClock.elapsedRealtime() - hiddenSince >= idleMillis) {
            KioskRuntime.kioskHiddenSince = 0L
            bringKioskToFront()
        }
    }

    private fun bringKioskToFront() {
        val intent = Intent(this, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        )
        runCatching { startActivity(intent) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 사용자가 최근 앱에서 지웠더라도 키오스크 감시는 계속 유지한다.
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        const val ACTION_START = "com.company.streamdeckkiosk.action.START_GUARD"
        const val ACTION_STOP = "com.company.streamdeckkiosk.action.STOP_GUARD"

        private const val CHANNEL_ID = "kiosk_guard"
        private const val NOTIFICATION_ID = 1001
        private const val IDLE_CHECK_INTERVAL_MS = 15_000L

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return

            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.guard_channel_name),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = context.getString(R.string.guard_channel_description)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        fun start(context: Context) {
            val intent = Intent(context, KioskGuardService::class.java).setAction(ACTION_START)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, KioskGuardService::class.java)) }
        }

        /** 옵션에 맞춰 서비스를 켜거나 끈다. */
        fun sync(context: Context, options: com.company.streamdeckkiosk.data.KioskOptions) {
            if (options.floatingHomeEnabled || options.idleReturnEnabled) start(context) else stop(context)
        }
    }
}
