package com.company.streamdeckkiosk

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 기기 관리자 리시버. QR 프로비저닝에서 이 컴포넌트가 Device Owner로 지정된다.
 *
 * QR 코드의 PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME 값과 반드시 일치해야 한다:
 *   com.company.streamdeckkiosk/.KioskDeviceAdminReceiver
 */
class KioskDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.i(TAG, "기기 관리자가 활성화되었습니다.")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Log.i(TAG, "기기 관리자가 비활성화되었습니다.")
    }

    /**
     * 프로비저닝이 끝난 직후.
     *
     * 여기서는 정책을 걸지 않는다. 예전에는 `applyPolicies()` 로 홈을 바로 가로채
     * 초기 설정 마법사가 끝나기 전에 키오스크 화면이 떴고, 그 때문에 마법사가
     * `user_setup_complete=1` 을 기록하지 못했다. 마법사가 정상 종료되고 홈이 열리면
     * [com.company.streamdeckkiosk.MainActivity.onResume] 이 `enterKiosk` 로 잠금을 건다.
     */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        Log.i(
            TAG,
            "프로비저닝이 완료되었습니다. 초기 설정 마법사가 끝나면 홈에서 키오스크 잠금을 적용합니다."
        )
    }

    companion object {
        private const val TAG = "KioskDeviceAdminReceiver"

        fun componentName(context: Context): ComponentName =
            ComponentName(context, KioskDeviceAdminReceiver::class.java)
    }
}
