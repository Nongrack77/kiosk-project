package com.company.streamdeckkiosk

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.company.streamdeckkiosk.policy.KioskPolicyManager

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

    /** 프로비저닝이 끝난 직후: 바로 키오스크 정책을 걸어 둔다. */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        Log.i(TAG, "프로비저닝이 완료되었습니다. 키오스크 정책을 적용합니다.")
        val policyManager = KioskPolicyManager(context)
        val preferences = com.company.streamdeckkiosk.data.KioskPreferences(context)
        policyManager.applyPolicies(preferences.config)
    }

    companion object {
        private const val TAG = "KioskDeviceAdminReceiver"

        fun componentName(context: Context): ComponentName =
            ComponentName(context, KioskDeviceAdminReceiver::class.java)
    }
}
