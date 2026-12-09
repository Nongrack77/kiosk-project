package com.company.streamdeckkiosk.util

import android.os.SystemClock

/**
 * MainActivity(키오스크 화면)·AI 채팅 화면·KioskGuardService(백그라운드 감시)가
 * 같은 프로세스 안에서 화면 상태를 공유하는 곳.
 */
object KioskRuntime {

    /** 키오스크 메인 화면이 현재 보이는가. */
    @Volatile
    var kioskScreenVisible: Boolean = false

    /** 내장 AI 채팅 화면이 보이는가 (키오스크 앱 안의 화면이므로 자동 복귀 대상이 아니다). */
    @Volatile
    var chatScreenVisible: Boolean = false

    /**
     * 관리자 세션이 진행 중인가. 관리자 설정을 열면 켜지고, 키오스크 화면으로
     * 돌아오면 꺼진다. 켜져 있는 동안에는 무조작 자동 복귀가 동작하지 않는다.
     */
    @Volatile
    var adminSessionActive: Boolean = false

    /** 키오스크 화면을 벗어난 시각(elapsedRealtime). 0이면 벗어난 상태가 아님. */
    @Volatile
    var kioskHiddenSince: Long = 0L

    /** 마지막으로 키오스크 화면에서 조작한 시각. */
    @Volatile
    var lastKioskInteractionAt: Long = 0L

    fun markKioskShown() {
        kioskScreenVisible = true
        adminSessionActive = false
        kioskHiddenSince = 0L
        lastKioskInteractionAt = SystemClock.elapsedRealtime()
    }

    fun markKioskHidden() {
        kioskScreenVisible = false
        if (kioskHiddenSince <= 0L) {
            kioskHiddenSince = SystemClock.elapsedRealtime()
        }
    }

    fun markInteraction() {
        lastKioskInteractionAt = SystemClock.elapsedRealtime()
    }
}
