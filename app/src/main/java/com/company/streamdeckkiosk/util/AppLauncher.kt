package com.company.streamdeckkiosk.util

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.provider.Settings

/** 허용 앱 실행과 이름/아이콘 조회. */
object AppLauncher {

    fun launch(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false

        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            if (runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
            ) {
                return true
            }
        }

        // 설정 앱은 제조사·잠금 태스크 환경에서 런처 인텐트가 없거나 실행이 거부되는 경우가 있다.
        // 설정 슬롯은 반드시 열려야 하므로 시스템 설정 인텐트로 한 번 더 시도한다.
        if (isSettingsPackage(packageName)) {
            val settingsIntent = Intent(Settings.ACTION_SETTINGS).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            return runCatching {
                context.startActivity(settingsIntent)
                true
            }.getOrDefault(false)
        }

        return false
    }

    fun labelOf(context: Context, packageName: String): String = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)

    fun iconOf(context: Context, packageName: String): Drawable? = runCatching {
        context.packageManager.getApplicationIcon(packageName)
    }.getOrNull()

    fun isInstalled(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getApplicationInfo(packageName, 0)
        true
    }.getOrDefault(false)

    /** 설정 앱 패키지인가(안드로이드 기본 · 삼성 One UI). */
    private fun isSettingsPackage(packageName: String): Boolean =
        packageName in SETTINGS_PACKAGES

    private val SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
    )
}
