package com.company.streamdeckkiosk.data

import android.content.Context
import android.content.Intent

/** 실행 가능한(런처 아이콘이 있는) 앱 한 개. */
data class AppEntry(
    val packageName: String,
    val label: String,
)

/** 태블릿에 설치된 앱 목록을 훑어 슬롯에 지정할 수 있게 한다. */
object InstalledApps {

    fun load(context: Context): List<AppEntry> {
        val packageManager = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        @Suppress("DEPRECATION")
        val activities = packageManager.queryIntentActivities(launcherIntent, 0)

        val selfPackage = context.packageName
        return activities
            .mapNotNull { it.activityInfo?.applicationInfo }
            .filter { it.packageName != selfPackage }
            .distinctBy { it.packageName }
            .map { info ->
                AppEntry(
                    packageName = info.packageName,
                    label = packageManager.getApplicationLabel(info).toString(),
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}
