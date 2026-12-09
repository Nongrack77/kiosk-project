package com.company.streamdeckkiosk.util

import android.view.Window
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** 키오스크 화면을 전체 화면(상태바·내비게이션바 숨김)으로 만든다. */
object SystemUi {

    fun applyImmersive(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        runCatching {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
