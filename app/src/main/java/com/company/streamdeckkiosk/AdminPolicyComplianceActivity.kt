package com.company.streamdeckkiosk

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.company.streamdeckkiosk.data.KioskPreferences
import com.company.streamdeckkiosk.policy.KioskPolicyManager

/**
 * Android 12(API 31)+ QR 프로비저닝 진입점 2단계.
 *
 * 이 앱이 Device Owner가 된 뒤 시스템이 이 액티비티를 실행한다.
 * 여기서 키오스크 정책(잠금 태스크·상단바 차단·계정 고정 등)을 적용하고
 * 곧바로 스트림덱 화면으로 넘어간다.
 */
class AdminPolicyComplianceActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_policy_compliance)

        val policyManager = KioskPolicyManager(this)
        val preferences = KioskPreferences(this)

        if (policyManager.isDeviceOwner) {
            Log.i(TAG, "Device Owner 확인. 초기 정책을 적용합니다.")
            policyManager.applyPolicies(preferences.config)
            preferences.kioskSuspended = false
        } else {
            Log.w(TAG, "Device Owner가 아닙니다. QR 프로비저닝 방식으로 다시 설치해야 합니다.")
        }

        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    companion object {
        private const val TAG = "AdminPolicyCompliance"
    }
}
