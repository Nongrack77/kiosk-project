package com.company.streamdeckkiosk

import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity

/**
 * Android 12(API 31)+ QR 프로비저닝 진입점 1단계.
 *
 * 설정 마법사가 이 액티비티를 띄우면 "완전 관리 기기(Device Owner)" 모드를
 * 골라 결과로 돌려준다. 이후 시스템이 [AdminPolicyComplianceActivity]를 실행한다.
 *
 * Android 12 미만에서는 이 액티비티가 호출되지 않는다(무해).
 */
class GetProvisioningModeActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "프로비저닝 모드 요청을 받았습니다.")

        @Suppress("DEPRECATION")
        val allowedModes: List<Int>? =
            intent.getIntegerArrayListExtra(EXTRA_ALLOWED_PROVISIONING_MODES)

        val mode = when {
            allowedModes == null -> MODE_FULLY_MANAGED_DEVICE
            allowedModes.contains(MODE_FULLY_MANAGED_DEVICE) -> MODE_FULLY_MANAGED_DEVICE
            allowedModes.contains(MODE_MANAGED_PROFILE) -> MODE_MANAGED_PROFILE
            else -> MODE_FULLY_MANAGED_DEVICE
        }

        val result = Intent()
        result.putExtra(EXTRA_PROVISIONING_MODE, mode)
        result.putExtra(EXTRA_SKIP_EDUCATION_SCREENS, true)

        @Suppress("DEPRECATION")
        val adminExtras: PersistableBundle? =
            intent.getParcelableExtra(EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
        if (adminExtras != null) {
            result.putExtra(EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, adminExtras)
        }

        setResult(RESULT_OK, result)
        finish()
    }

    companion object {
        private const val TAG = "GetProvisioningMode"

        // DevicePolicyManager 상수와 같은 값. (minSdk 26에서도 안전하게 쓰려고 문자열/정수로 둔다)
        private const val EXTRA_PROVISIONING_MODE = "android.app.extra.PROVISIONING_MODE"
        private const val EXTRA_ALLOWED_PROVISIONING_MODES =
            "android.app.extra.PROVISIONING_ALLOWED_PROVISIONING_MODES"
        private const val EXTRA_SKIP_EDUCATION_SCREENS =
            "android.app.extra.PROVISIONING_SKIP_EDUCATION_SCREENS"
        private const val EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE =
            "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE"

        private const val MODE_FULLY_MANAGED_DEVICE = 1
        private const val MODE_MANAGED_PROFILE = 2
    }
}
