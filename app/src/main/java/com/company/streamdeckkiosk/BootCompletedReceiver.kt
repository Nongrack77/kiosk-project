package com.company.streamdeckkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.install.SilentApkInstaller

/**
 * 부팅 완료(또는 앱 업데이트) 후 키오스크 화면을 자동으로 띄운다.
 *
 * 홈 앱이 이 앱으로 고정되어 있으면 부팅 후 시스템이 알아서 띄우지만,
 * 혹시 다른 런처로 뜨는 기기를 위해 직접 실행을 한 번 더 시도한다.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != ACTION_QUICKBOOT_POWERON &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val preferences = KioskPreferences(context)

        // QR 프로비저닝 때 받은 회사 앱 설치가 남아 있으면 한 번 더 시도한다.
        runCatching { SilentApkInstaller.installPending(context) }
            .onFailure { Log.w(TAG, "대기 중인 추가 앱 설치 재시도 실패", it) }

        if (preferences.kioskSuspended) return
        if (!preferences.config.options.bootAutostart) return

        Log.i(TAG, "부팅 후 키오스크 화면을 실행합니다. ($action)")
        val launchIntent = Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
        runCatching { context.startActivity(launchIntent) }
            .onFailure { Log.w(TAG, "부팅 후 자동 실행 실패", it) }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}
