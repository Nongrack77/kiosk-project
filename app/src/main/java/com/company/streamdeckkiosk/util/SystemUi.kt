package com.company.streamdeckkiosk.util

import android.view.Window
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** 키오스크 화면의 전체 화면(몰입) 모드를 켜고 끈다. */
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

    /**
     * 몰입 모드를 풀어 상단 상태바와 하단 내비게이션(홈·뒤로·최근)을 되살린다.
     *
     * 키오스크 일시 종료 상태에서는 이 화면이 다시 떠도 잠기지 않고 일반 화면처럼 쓰여야 하므로,
     * 시스템 바를 보이게 하고 콘텐츠가 그 아래로 들어가지 않도록(decorFitsSystemWindows=true)
     * 되돌린다.
     */
    fun clearImmersive(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        runCatching {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
