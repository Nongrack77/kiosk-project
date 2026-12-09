package com.company.streamdeckkiosk.policy

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.company.streamdeckkiosk.KioskDeviceAdminReceiver
import com.company.streamdeckkiosk.data.KioskConfig
import com.company.streamdeckkiosk.util.AppLauncher

/**
 * 홈 인텐트(CATEGORY_HOME)를 처리하는 런처 후보 하나.
 *
 * `ResolveInfo` 를 그대로 넘기면 단위 테스트에서 만들 수 없어, 선택 로직이 쓰는 값만 담는다.
 * [enabled] 는 매니페스트 상태와 `getComponentEnabledSetting`·`getApplicationEnabledSetting`
 * 까지 반영한 "지금 실제로 켜져 있는가" 이다.
 */
data class LauncherCandidate(
    val packageName: String,
    val className: String,
    val enabled: Boolean,
)

/**
 * Device Owner 권한으로 키오스크 정책(잠금 태스크, 상단바 차단, 시스템 제한)을 적용/해제한다.
 *
 * QR 프로비저닝으로 이 앱이 Device Owner가 되면 아래 정책이 OS 레벨에서 동작한다.
 * Device Owner가 아니면(일반 APK로만 설치한 경우) 정책 호출은 조용히 무시되고,
 * 앱은 '홈 런처 + 전체 화면' 수준으로만 동작한다.
 */
class KioskPolicyManager(context: Context) {

    private val appContext: Context = context.applicationContext
    private val devicePolicyManager: DevicePolicyManager =
        appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val adminComponent = ComponentName(appContext, KioskDeviceAdminReceiver::class.java)

    /** 이 앱이 Device Owner인가. */
    val isDeviceOwner: Boolean
        get() = runCatching { devicePolicyManager.isDeviceOwnerApp(appContext.packageName) }
            .getOrDefault(false)

    /** 기기 관리자(레거시)로 활성화되어 있는가. */
    val isDeviceAdminActive: Boolean
        get() = runCatching { devicePolicyManager.isAdminActive(adminComponent) }
            .getOrDefault(false)

    /** 잠금 태스크에서 허용할 패키지: 이 앱 + 슬롯에 등록된 앱(설치된 것만). */
    fun lockTaskPackages(config: KioskConfig): List<String> {
        val candidates = ArrayList<String>()
        candidates.add(appContext.packageName)
        candidates.addAll(config.allowedPackages())
        return candidates
            .distinct()
            .filter { AppLauncher.isInstalled(appContext, it) }
    }

    /**
     * Device Owner 정책을 적용한다. 잠금 태스크 허용 목록, 상단바 차단,
     * 안전모드·초기화·앱 제어 차단, 계정 변경 차단, 홈 앱 고정을 설정한다.
     */
    fun applyPolicies(config: KioskConfig): Boolean {
        if (!isDeviceOwner) return false

        updateLockTaskPackages(config)

        runCatching { devicePolicyManager.setStatusBarDisabled(adminComponent, true) }
            .onFailure { Log.w(TAG, "상태 표시줄 비활성화 실패", it) }

        HARDENING_RESTRICTIONS.forEach { restriction ->
            runCatching { devicePolicyManager.addUserRestriction(adminComponent, restriction) }
                .onFailure { Log.w(TAG, "사용자 제한 적용 실패: $restriction", it) }
        }

        applyAccountRestriction(config.options.blockAccountChanges)

        // 초기 설정 플래그(user_setup_complete·device_provisioned)는 여기서 건드리지 않는다.
        // Device Owner 는 setSecureSetting 으로 두 값을 쓸 수 없고(SecurityException:
        // "Device owners cannot update user_setup_complete"), 그 플래그는 초기 설정 마법사가
        // 정상 종료하면서 직접 기록한다. 우리는 마법사를 가로막지 않는 것만 책임진다.

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                // 잠금 태스크 중 홈·최근 앱·알림·전원 메뉴 등 시스템 기능을 모두 막는다.
                devicePolicyManager.setLockTaskFeatures(
                    adminComponent,
                    DevicePolicyManager.LOCK_TASK_FEATURE_NONE
                )
            }.onFailure { Log.w(TAG, "잠금 태스크 기능 설정 실패", it) }
        }

        // OEM 기본 런처가 영구 기본 홈으로 남아 있으면 우리 별칭 고정이 먹지 않는다.
        // 우리 HomeAlias 를 고정하기 전에 기본 런처 쪽 고정을 먼저 지운다.
        findStockLauncher()?.let { launcher ->
            runCatching {
                devicePolicyManager.clearPackagePersistentPreferredActivities(
                    adminComponent,
                    launcher.packageName
                )
            }.onFailure { Log.w(TAG, "기본 런처 홈 고정 해제 실패", it) }
        }

        runCatching {
            // 홈 후보 별칭을 먼저 켠 뒤, 그 별칭을 영구 기본 홈으로 고정한다.
            setHomeAliasEnabled(true)
            devicePolicyManager.addPersistentPreferredActivity(
                adminComponent,
                homeIntentFilter(),
                ComponentName(appContext, HOME_ALIAS_CLASS)
            )
        }.onFailure { Log.w(TAG, "홈 앱 고정 실패", it) }

        return true
    }

    /**
     * 홈 런처 후보 별칭(`.HomeAlias`)을 켜고 끈다.
     *
     * 키오스크 시작 시 켜서 홈 버튼이 이 앱으로 돌아오게 한다.
     * 주의: 실행 중에 끄면 OS 가 이 앱의 Home 태스크를 정리하며 화면이 깜빡이고 진행 중이던
     * 화면 전환이 취소된다. 그래서 키오스크 일시 종료([releaseKiosk])에서는 끄지 않는다.
     */
    fun setHomeAliasEnabled(enabled: Boolean): Boolean = runCatching {
        appContext.packageManager.setComponentEnabledSetting(
            homeAliasComponent(),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        true
    }.onFailure { Log.w(TAG, "홈 별칭 ${if (enabled) "활성화" else "비활성화"} 실패", it) }
        .getOrDefault(false)

    /** 홈 별칭이 꺼져 있지 않은지(켜져 있는지). */
    fun isHomeAliasEnabled(): Boolean = runCatching {
        appContext.packageManager.getComponentEnabledSetting(homeAliasComponent()) !=
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }.getOrDefault(false)

    /**
     * 슬롯에 등록된 앱 목록만 잠금 태스크 허용 목록으로 갱신한다.
     * (관리자 화면에서 앱을 바꿨을 때, 잠금을 풀지 않고 목록만 갱신하는 용도)
     */
    fun updateLockTaskPackages(config: KioskConfig): Boolean {
        if (!isDeviceOwner) return false
        val packages = lockTaskPackages(config)
        return runCatching {
            devicePolicyManager.setLockTaskPackages(adminComponent, packages.toTypedArray())
            true
        }.onFailure { Log.w(TAG, "잠금 태스크 허용 목록 설정 실패", it) }
            .getOrDefault(false)
    }

    /**
     * 기기에 들어 있는 초기 설정 마법사(Setup Wizard)를 찾는다.
     *
     * 공장 초기화 없이 이미 프로비저닝된 기기를 복구하려면, 초기 설정을 마저 끝내
     * `user_setup_complete=1` 을 시스템이 직접 기록하게 해야 한다(Device Owner 는 이 값을
     * 쓸 수 없다). 찾는 순서:
     *
     * 1) `CATEGORY_HOME`(+`MATCH_DISABLED_COMPONENTS`) 결과 중 셋업 마법사 패키지
     *    (삼성 `com.sec.android.app.SecSetupWizard` → 구글 `com.google.android.setupwizard`)
     * 2) `CATEGORY_SETUP_WIZARD` 로 등록된 액티비티 — 셋업 마법사의 실제 진입점
     * 3) 패키지 매니저의 실행 인텐트(`getLaunchIntentForPackage`)
     *
     * 셋업 마법사가 없거나 꺼져 있으면 null 을 돌려준다. 실행은 호출하는 쪽에서 한다.
     */
    fun findSetupWizard(): ComponentName? {
        val packageManager = appContext.packageManager

        // 1) 홈 인텐트를 처리하는 셋업 마법사(삼성·구글 모두 홈 후보로 등록돼 있다).
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val homeActivities = runCatching {
            packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_DISABLED_COMPONENTS)
        }.onFailure { Log.w(TAG, "셋업 마법사 홈 후보 조회 실패", it) }
            .getOrDefault(emptyList())
        homeActivities.firstOrNull { it.activityInfo.packageName in SETUP_WIZARD_PACKAGES }?.let {
            return ComponentName(it.activityInfo.packageName, it.activityInfo.name)
        }

        // 2) CATEGORY_SETUP_WIZARD 로 등록된 액티비티.
        val wizardIntent = Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_SETUP_WIZARD)
        val wizardActivities = runCatching {
            packageManager.queryIntentActivities(wizardIntent, PackageManager.MATCH_DISABLED_COMPONENTS)
        }.getOrDefault(emptyList())
        for (packageName in SETUP_WIZARD_PACKAGES) {
            wizardActivities.firstOrNull { it.activityInfo.packageName == packageName }?.let {
                return ComponentName(it.activityInfo.packageName, it.activityInfo.name)
            }
        }

        // 3) 패키지 실행 인텐트(MAIN/LAUNCHER).
        for (packageName in SETUP_WIZARD_PACKAGES) {
            val launch = runCatching { packageManager.getLaunchIntentForPackage(packageName) }
                .getOrNull()
            val component = launch?.component
            if (component != null) return component
        }

        return null
    }

    /**
     * 꺼져 있는 시스템 앱(셋업 마법사)을 다시 켠다.
     *
     * Device Owner 만 `enableSystemApp` 을 쓸 수 있으므로 아니면 false 를 돌려준다.
     * 이미 켜져 있어도 예외 없이 지나간다.
     */
    fun enableSystemApp(packageName: String): Boolean {
        if (!isDeviceOwner) {
            Log.w(TAG, "enableSystemApp($packageName): Device Owner 아님 — 건너뜀")
            return false
        }
        return runCatching {
            devicePolicyManager.enableSystemApp(adminComponent, packageName)
            true
        }.onFailure { Log.w(TAG, "시스템 앱 활성화 실패: $packageName", it) }
            .getOrDefault(false)
    }

    /**
     * 계정 추가·삭제 차단(DISALLOW_MODIFY_ACCOUNTS)만 따로 켜고 끈다.
     * 회사 Google 계정을 새로 로그인할 때는 잠시 끄고, 로그인 후 다시 켠다.
     */
    fun applyAccountRestriction(blocked: Boolean): Boolean {
        if (!isDeviceOwner) return false
        return runCatching {
            if (blocked) {
                devicePolicyManager.addUserRestriction(
                    adminComponent,
                    UserManager.DISALLOW_MODIFY_ACCOUNTS
                )
            } else {
                devicePolicyManager.clearUserRestriction(
                    adminComponent,
                    UserManager.DISALLOW_MODIFY_ACCOUNTS
                )
            }
            true
        }.onFailure { Log.w(TAG, "계정 변경 제한 적용 실패", it) }
            .getOrDefault(false)
    }

    /** 현재 계정 변경 차단이 걸려 있는지. */
    fun isAccountRestricted(): Boolean = runCatching {
        devicePolicyManager.getUserRestrictions(adminComponent)
            .getBoolean(UserManager.DISALLOW_MODIFY_ACCOUNTS, false)
    }.getOrDefault(false)

    /** 키오스크 시작: 정책을 적용하고 잠금 태스크로 들어간다. */
    fun enterKiosk(activity: Activity, config: KioskConfig) {
        // Device Owner 가 아니어도 홈 후보 별칭은 켜 둔다(홈 버튼으로 키오스크에 돌아오게).
        setHomeAliasEnabled(true)
        if (!isDeviceOwner) return
        applyPolicies(config)
        if (!isInLockTask(activity)) {
            runCatching { activity.startLockTask() }
                .onFailure { Log.w(TAG, "잠금 태스크 시작 실패", it) }
        }
    }

    /** 잠금 태스크만 해제한다(정책은 유지). */
    fun exitLockTask(activity: Activity) {
        if (isInLockTask(activity)) {
            runCatching { activity.stopLockTask() }
                .onFailure { Log.w(TAG, "잠금 태스크 해제 실패", it) }
        }
    }

    /** 관리자 설정 화면 진입: 잠금을 풀고 상단바를 되살린다(정책은 그대로). */
    fun prepareForAdmin(activity: Activity) {
        exitLockTask(activity)
        if (!isDeviceOwner) return
        runCatching { devicePolicyManager.setStatusBarDisabled(adminComponent, false) }
    }

    /**
     * 키오스크 일시 종료: 잠금·정책을 모두 풀어 일반 태블릿처럼 쓸 수 있게 한다.
     *
     * 여기서 홈 별칭([setHomeAliasEnabled])을 끄지 않는다. 별칭을 끄면 PackageManager 가
     * 이 앱의 Home 태스크를 강제로 정리/재시작하면서 2초 검은 화면이 뜨고, 그 직후에 보낸
     * 설정 화면 인텐트가 사라졌다. 영구 기본 홈 고정은 아래
     * [DevicePolicyManager.clearPackagePersistentPreferredActivities] 만으로 풀리므로,
     * 홈 별칭은 켜 둔 채로 두고 [com.company.streamdeckkiosk.MainActivity] 가
     * 일시 종료 상태([com.company.streamdeckkiosk.data.KioskPreferences.kioskSuspended])에서
     * 안내 배너와 `설정 앱 열기`·상하단 바를 보여 준다.
     */
    fun releaseKiosk(activity: Activity) {
        releaseKioskWithReport(activity)
    }

    /**
     * 키오스크 일시 종료를 실행하면서 **단계별 성공/실패를 그대로 기록해 돌려준다**.
     *
     * 실기기에서 '일시 종료' 후에도 홈 화면·설정 앱이 열리지 않는 문제를 화면에서 바로
     * 확인하기 위한 진단용 경로다(`adb` 를 붙일 수 없는 기기). 각 단계는
     * `✓ 단계` / `✗ 단계 — 예외클래스: 메시지` / `- 단계 (건너뜀)` 형태의 한 줄로 남는다.
     *
     * 단계 순서는 [releaseKiosk] 주석의 1~6단계와 같다. 한 단계가 예외로 실패해도 나머지
     * 단계는 계속 진행한다(예전 `runCatching` 동작 유지).
     */
    fun releaseKioskWithReport(activity: Activity): List<String> {
        val report = ArrayList<String>()

        if (!isDeviceOwner) {
            report.add("- Device Owner 아님 — 정책 해제 단계를 모두 건너뜁니다.")
        } else {
            // 1) 잠금 태스크 허용 목록을 비워 OS 가 어느 태스크든 잠금을 강제 종료하게 한다.
            //    (stopLockTask 는 화면이 포커스가 없으면 무시되므로 이 호출을 가장 먼저 둔다.)
            report.step("setLockTaskPackages([])") {
                devicePolicyManager.setLockTaskPackages(adminComponent, emptyArray())
            }

            // 2) 잠금 태스크 중 막아 두었던 시스템 기능(홈·최근 앱·알림·전원 메뉴)을 기본값으로 되돌린다.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                report.step("setLockTaskFeatures(HOME|OVERVIEW|NOTIFICATIONS|SYSTEM_INFO|ACTIONS)") {
                    devicePolicyManager.setLockTaskFeatures(
                        adminComponent,
                        DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                            DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW or
                            DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or
                            DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                            DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
                    )
                }
            } else {
                report.add("- setLockTaskFeatures: API ${Build.VERSION.SDK_INT} — 건너뜀(API 28+)")
            }

            // 3) 상단바·시스템 제한 해제.
            report.step("setStatusBarDisabled(false)") {
                devicePolicyManager.setStatusBarDisabled(adminComponent, false)
            }
            (HARDENING_RESTRICTIONS + UserManager.DISALLOW_MODIFY_ACCOUNTS).forEach { restriction ->
                report.step("clearUserRestriction(${restriction.removePrefix("no_")})") {
                    devicePolicyManager.clearUserRestriction(adminComponent, restriction)
                }
            }

            // 4) 우리 앱(HomeAlias)의 영구 기본 홈 고정을 푼다.
            report.step("clearPackagePersistentPreferredActivities(${appContext.packageName})") {
                devicePolicyManager.clearPackagePersistentPreferredActivities(
                    adminComponent,
                    appContext.packageName
                )
            }

            // 5) 기기 고유 런처를 다시 켜고 기본 홈으로 고정해 일반 태블릿처럼 돌려놓는다.
            val launcher = findStockLauncher()
            if (launcher == null) {
                report.add("✗ findStockLauncher — 홈 앱 후보를 찾지 못해 기본 런처 복구를 건너뜁니다.")
            } else {
                report.step("enableSystemApp(${launcher.packageName})") {
                    devicePolicyManager.enableSystemApp(adminComponent, launcher.packageName)
                }
                report.step("addPersistentPreferredActivity(${launcher.flattenToShortString()})") {
                    devicePolicyManager.addPersistentPreferredActivity(
                        adminComponent,
                        homeIntentFilter(),
                        launcher
                    )
                }
            }
        }

        // 6) 보조 수단: 이 화면이 포커스가 있으면 OS 잠금 화면을 즉시 벗어난다.
        if (isInLockTask(activity)) {
            report.step("stopLockTask()") { activity.stopLockTask() }
        } else {
            report.add("- stopLockTask(): 이미 잠금 태스크 아님 — 건너뜀")
        }

        val failures = report.count { it.startsWith("✗") }
        report.add("")
        report.add(
            if (failures == 0) "결과: 실패 없음 (${report.count { it.startsWith("✓") }}단계 성공)"
            else "결과: 실패 ${failures}건 — 위 ✗ 줄의 예외 메시지를 확인하세요."
        )
        Log.i(TAG, "키오스크 일시 종료 결과\n" + report.joinToString("\n"))
        return report
    }

    /**
     * 기기 상태를 한 화면에 진단한다. 실기기에서 홈·설정이 열리지 않는 원인을
     * `adb` 없이 확인하기 위한 문자열 보고서다.
     *
     * 담는 항목: Device Owner/기기 관리자 여부, 잠금 태스크 상태, 홈 별칭 활성 여부,
     * 홈 인텐트를 처리하는 **모든** 앱(비활성 포함)의 패키지·컴포넌트·사용 상태,
     * 설정/와이파이 설정 인텐트 해석 결과, 지금 켜져 있는 사용자 제한 목록.
     */
    fun diagnose(activity: Activity): String {
        val packageManager = appContext.packageManager
        val builder = StringBuilder()

        builder.append("[키오스크 진단] ")
            .append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.KOREA)
                .format(java.util.Date()))
            .append('\n')
        builder.append("패키지: ").append(appContext.packageName).append('\n')
        builder.append("Device Owner: ").append(isDeviceOwner).append('\n')
        builder.append("기기 관리자 활성: ").append(isDeviceAdminActive).append('\n')
        val userSetupComplete = runCatching {
            Settings.Secure.getInt(appContext.contentResolver, SETTING_USER_SETUP_COMPLETE, -1)
        }.getOrDefault(-1)
        builder.append("user_setup_complete: ").append(userSetupComplete)
            .append(if (userSetupComplete == 1) " (초기 설정 완료)" else " (초기 설정 미완료 — 설정 앱 일부 항목 숨김)")
            .append('\n')

        val activityManager =
            activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val lockTaskState = activityManager.lockTaskModeState
        builder.append("잠금 태스크 상태: ").append(
            when (lockTaskState) {
                ActivityManager.LOCK_TASK_MODE_NONE -> "NONE"
                ActivityManager.LOCK_TASK_MODE_LOCKED -> "LOCKED"
                ActivityManager.LOCK_TASK_MODE_PINNED -> "PINNED"
                else -> lockTaskState.toString()
            }
        ).append('\n')

        builder.append("홈 별칭(.HomeAlias): ").append(
            if (isHomeAliasEnabled()) "활성" else "비활성"
        ).append(" (컴포넌트 ").append(componentStateLabel(packageManager, homeAliasComponent()))
            .append(")\n")

        if (isDeviceOwner) {
            val allowed = runCatching {
                devicePolicyManager.getLockTaskPackages(adminComponent).toList()
            }.getOrElse { listOf("조회 실패: ${it.javaClass.simpleName}") }
            builder.append("잠금 태스크 허용 목록: ")
                .append(if (allowed.isEmpty()) "(비어 있음 — 잠금 강제 해제 상태)" else allowed.joinToString(", "))
                .append('\n')
        }

        // 홈 앱 후보 전체(비활성 컴포넌트 포함).
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val homeApps = runCatching {
            packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_DISABLED_COMPONENTS)
        }.getOrElse { emptyList() }

        builder.append("\n[홈 앱 후보 — CATEGORY_HOME, 비활성 포함] ")
            .append(homeApps.size).append("개\n")
        if (homeApps.isEmpty()) {
            builder.append("  없음 ← 홈 인텐트를 처리하는 앱이 하나도 없습니다.\n")
        } else {
            homeApps.forEachIndexed { index, info ->
                val packageName = info.activityInfo.packageName
                val component = ComponentName(packageName, info.activityInfo.name)
                builder.append(index + 1).append(") ").append(packageName).append('/')
                    .append(info.activityInfo.name).append('\n')
                builder.append("     컴포넌트: ").append(componentStateLabel(packageManager, component))
                    .append(" · 앱: ").append(appStateLabel(packageManager, packageName))
                    .append(if (info.activityInfo.enabled) " · 매니페스트: enabled" else " · 매니페스트: disabled")
                    .append(if (packageName == appContext.packageName) "  ← 이 앱" else "")
                    .append('\n')
            }
        }

        builder.append("\n[설정 인텐트 해석]\n")
        builder.append("ACTION_SETTINGS → ").append(resolveActivityLabel(packageManager, Settings.ACTION_SETTINGS)).append('\n')
        builder.append("ACTION_WIFI_SETTINGS → ").append(resolveActivityLabel(packageManager, Settings.ACTION_WIFI_SETTINGS)).append('\n')

        builder.append("\n[현재 켜진 사용자 제한]")
        val restrictions = runCatching {
            devicePolicyManager.getUserRestrictions(adminComponent)
        }.getOrNull()
        if (restrictions == null) {
            builder.append(" 조회 실패\n")
        } else {
            val active = activeRestrictions(restrictions)
            builder.append(' ').append(active.size).append("개\n")
            if (active.isEmpty()) builder.append("  없음\n")
            active.forEach { builder.append("  · ").append(it).append('\n') }
        }

        return builder.toString().trimEnd()
    }

    /** `getUserRestrictions` 결과에서 값이 true 인 키만 뽑는다. */
    private fun activeRestrictions(restrictions: Bundle): List<String> =
        restrictions.keySet()
            .filter { runCatching { restrictions.getBoolean(it, false) }.getOrDefault(false) }
            .sorted()

    /** 컴포넌트의 활성 설정 상태를 사람이 읽는 문자열로 바꾼다. */
    private fun componentStateLabel(packageManager: PackageManager, component: ComponentName): String =
        when (runCatching { packageManager.getComponentEnabledSetting(component) }.getOrDefault(-1)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "ENABLED"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "DISABLED"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "DISABLED_USER"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "DISABLED_UNTIL_USED"
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "DEFAULT"
            else -> "조회 불가(-1)"
        }

    /** 앱(패키지) 자체의 활성 설정 상태. */
    private fun appStateLabel(packageManager: PackageManager, packageName: String): String =
        when (runCatching { packageManager.getApplicationEnabledSetting(packageName) }.getOrDefault(-1)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "ENABLED"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "DISABLED"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "DISABLED_USER"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "DISABLED_UNTIL_USED"
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "DEFAULT"
            else -> "조회 불가(-1)"
        }

    /** 설정 인텐트를 실제로 처리할 앱이 있는지 확인한다. */
    private fun resolveActivityLabel(packageManager: PackageManager, action: String): String =
        runCatching {
            val info = packageManager.resolveActivity(
                Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PackageManager.MATCH_DEFAULT_ONLY
            )
            if (info == null) {
                "해석 실패(null) — 이 인텐트를 처리할 앱이 없습니다"
            } else {
                "${info.activityInfo.packageName}/${info.activityInfo.name}"
            }
        }.getOrElse { "예외 ${it.javaClass.simpleName}: ${it.message}" }

    /** [releaseKioskWithReport] 의 한 단계를 실행하고 결과를 report 에 한 줄로 남긴다. */
    private inline fun MutableList<String>.step(label: String, block: () -> Unit) {
        try {
            block()
            add("✓ $label")
        } catch (t: Throwable) {
            add("✗ $label — ${t.javaClass.simpleName}: ${t.message ?: "메시지 없음"}")
            Log.w(TAG, "정책 해제 실패: $label", t)
        }
    }

    /**
     * 기기에 들어 있는 기본(제조사) 런처를 찾는다.
     *
     * 홈 인텐트를 처리하는 앱 중 우리 앱·설정 앱·셋업/복원 계열을 빼고 고른다. 선택 규칙은
     * 순수 함수 [selectStockLauncher] 에 있고, 여기서는 `ResolveInfo` 를 [LauncherCandidate] 로
     * 바꾸는 일만 한다.
     *
     * 비활성화된 런처도 후보로 잡아야 일시 종료 때 다시 켤 수 있어
     * [PackageManager.MATCH_DISABLED_COMPONENTS] 로 조회한다. 다만 실제 선택에서는
     * `MATCH_DISABLED_COMPONENTS` 가 맨 앞에 넣어 주는 비활성 더미(예: 삼성 One UI 홈의
     * `com.google.android.apps.restore/...StubLauncherActivity`)를 걸러야 한다.
     */
    fun findStockLauncher(): ComponentName? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val activities = runCatching {
            appContext.packageManager.queryIntentActivities(
                home,
                PackageManager.MATCH_DISABLED_COMPONENTS
            )
        }.onFailure { Log.w(TAG, "기본 런처 조회 실패", it) }
            .getOrDefault(emptyList())

        val candidates = activities.map { info ->
            val activityInfo = info.activityInfo
            LauncherCandidate(
                packageName = activityInfo.packageName,
                className = activityInfo.name,
                enabled = isComponentActuallyEnabled(activityInfo),
            )
        }
        return selectStockLauncher(candidates, appContext.packageName)
    }

    /**
     * 컴포넌트가 지금 실제로 켜져 있는지 판정한다.
     *
     * 매니페스트 `enabled` 만 보면 사용자가 꺼 둔 런처나 비활성 더미를 걸러 내지 못하므로,
     * 앱 설정(`getApplicationEnabledSetting`)·컴포넌트 설정(`getComponentEnabledSetting`)을
     * 함께 본다. 조회에 실패하면 매니페스트 값만 따른다.
     */
    private fun isComponentActuallyEnabled(activityInfo: ActivityInfo): Boolean {
        val packageManager = appContext.packageManager

        val appState = runCatching {
            packageManager.getApplicationEnabledSetting(activityInfo.packageName)
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        if (appState.isDisabledState()) return false

        val componentState = runCatching {
            packageManager.getComponentEnabledSetting(
                ComponentName(activityInfo.packageName, activityInfo.name)
            )
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        when {
            componentState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> return true
            componentState.isDisabledState() -> return false
        }

        val appEnabled = activityInfo.applicationInfo?.enabled ?: true
        return activityInfo.enabled && appEnabled
    }

    /** `COMPONENT_ENABLED_STATE_DISABLED*` 계열인지. */
    private fun Int.isDisabledState(): Boolean =
        this == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            this == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            this == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED

    fun isInLockTask(activity: Activity): Boolean {
        val activityManager =
            activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return activityManager.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    }

    private fun homeIntentFilter(): IntentFilter {
        val filter = IntentFilter(Intent.ACTION_MAIN)
        filter.addCategory(Intent.CATEGORY_HOME)
        filter.addCategory(Intent.CATEGORY_DEFAULT)
        return filter
    }

    private fun homeAliasComponent(): ComponentName = ComponentName(appContext, HOME_ALIAS_CLASS)

    companion object {
        private const val TAG = "KioskPolicyManager"

        /** 초기 설정 완료 여부를 담는 secure 설정 이름(진단 표시용으로만 읽는다). */
        const val SETTING_USER_SETUP_COMPLETE = "user_setup_complete"

        /** 셋업 마법사를 찾을 때 쓰는 `CATEGORY_SETUP_WIZARD` 문자열. */
        private const val CATEGORY_SETUP_WIZARD = "android.intent.category.SETUP_WIZARD"

        /** 셋업 마법사 패키지. 삼성(One UI)을 먼저, 그다음 구글(AOSP) 셋업 마법사. */
        private val SETUP_WIZARD_PACKAGES: List<String> = listOf(
            "com.sec.android.app.SecSetupWizard",
            "com.google.android.setupwizard",
        )

        /** 홈 인텐트 필터만 가진 activity-alias(MainActivity 를 가리킴). */
        const val HOME_ALIAS_CLASS = "com.company.streamdeckkiosk.HomeAlias"

        /** 기본 런처 후보에서 제외할 설정 앱 패키지. */
        private const val SETTINGS_PACKAGE = "com.android.settings"

        /**
         * 기본 런처 후보에서 뺄 셋업·복원·프로비저닝·구글 서비스 패키지.
         *
         * 이들은 홈 인텐트를 처리하도록 매니페스트에 등록돼 있지만 런처가 아니다.
         * 삼성 태블릿에서는 `com.google.android.apps.restore/...StubLauncherActivity` 가
         * `MATCH_DISABLED_COMPONENTS` 결과의 맨 앞에 오기 때문에, 이걸 기본 런처로 고르면
         * `addPersistentPreferredActivity` 가 실패하고 홈 버튼이 먹통이 된다.
         */
        private val EXCLUDED_LAUNCHER_PACKAGES: Set<String> = setOf(
            SETTINGS_PACKAGE,
            "com.google.android.apps.restore",
            "com.android.managedprovisioning",
            "com.google.android.setupwizard",
            "com.sec.android.app.SecSetupWizard",
            "com.google.android.gms",
        )

        /** 실제 런처로 인정하는 패키지. 이 순서대로 먼저 찾는다. */
        private val KNOWN_LAUNCHER_PACKAGES: List<String> = listOf(
            "com.sec.android.app.launcher",
            "com.sec.android.app.easylauncher",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
        )

        /**
         * 후보 목록에서 기본 런처로 쓸 컴포넌트를 고른다. 순수 함수라 단위 테스트로 검증한다.
         *
         * 1) [ownPackage]·설정 앱·셋업/복원 계열은 제외한다.
         * 2) 활성 후보 중 [KNOWN_LAUNCHER_PACKAGES] 순서로 먼저 찾는다.
         * 3) 없으면 남은 활성 후보의 첫 번째를 쓴다.
         * 4) 활성 후보가 하나도 없을 때만, 비활성 후보 중 알려진 런처를 차선으로 쓴다
         *    (일시 종료 때 `enableSystemApp` 으로 다시 켤 대상이 필요하다).
         * 5) 그마저 없으면 null.
         */
        fun selectStockLauncher(
            candidates: List<LauncherCandidate>,
            ownPackage: String,
        ): ComponentName? {
            val picked = selectStockLauncherCandidate(candidates, ownPackage) ?: return null
            return ComponentName(picked.packageName, picked.className)
        }

        /** [selectStockLauncher] 의 선택 로직. 고른 후보를 그대로 돌려준다. */
        fun selectStockLauncherCandidate(
            candidates: List<LauncherCandidate>,
            ownPackage: String,
        ): LauncherCandidate? {
            val usable = candidates.filter { candidate ->
                candidate.packageName != ownPackage &&
                    candidate.packageName !in EXCLUDED_LAUNCHER_PACKAGES
            }

            val enabled = usable.filter { it.enabled }
            if (enabled.isNotEmpty()) {
                for (knownLauncher in KNOWN_LAUNCHER_PACKAGES) {
                    enabled.firstOrNull { it.packageName == knownLauncher }?.let { return it }
                }
                return enabled.first()
            }

            // 활성 후보가 하나도 없을 때만, 꺼져 있는 알려진 런처를 차선으로 고른다.
            for (knownLauncher in KNOWN_LAUNCHER_PACKAGES) {
                usable.firstOrNull { it.packageName == knownLauncher }?.let { return it }
            }
            return null
        }

        /**
         * 강제 종료·우회를 막는 기본 시스템 제한.
         * DISALLOW_MODIFY_ACCOUNTS 는 관리자 토글로 따로 켜고 끈다.
         */
        val HARDENING_RESTRICTIONS: List<String> = listOf(
            UserManager.DISALLOW_SAFE_BOOT,
            UserManager.DISALLOW_FACTORY_RESET,
            UserManager.DISALLOW_APPS_CONTROL,
            UserManager.DISALLOW_UNINSTALL_APPS,
        )
    }
}
