package com.company.streamdeckkiosk.policy

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.util.Log
import com.company.streamdeckkiosk.KioskDeviceAdminReceiver
import com.company.streamdeckkiosk.data.KioskConfig
import com.company.streamdeckkiosk.util.AppLauncher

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
        if (isDeviceOwner) {
            // 1) 잠금 태스크 허용 목록을 비워 OS 가 어느 태스크든 잠금을 강제 종료하게 한다.
            //    (stopLockTask 는 화면이 포커스가 없으면 무시되므로 이 호출을 가장 먼저 둔다.)
            runCatching { devicePolicyManager.setLockTaskPackages(adminComponent, emptyArray()) }
                .onFailure { Log.w(TAG, "잠금 태스크 허용 목록 해제 실패", it) }

            // 2) 잠금 태스크 중 막아 두었던 시스템 기능(홈·최근 앱·알림·전원 메뉴)을 기본값으로 되돌린다.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    devicePolicyManager.setLockTaskFeatures(
                        adminComponent,
                        DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                            DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW or
                            DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or
                            DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                            DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
                    )
                }.onFailure { Log.w(TAG, "잠금 태스크 기능 복원 실패", it) }
            }

            // 3) 상단바·시스템 제한 해제.
            runCatching { devicePolicyManager.setStatusBarDisabled(adminComponent, false) }
                .onFailure { Log.w(TAG, "상태 표시줄 복원 실패", it) }
            (HARDENING_RESTRICTIONS + UserManager.DISALLOW_MODIFY_ACCOUNTS).forEach { restriction ->
                runCatching { devicePolicyManager.clearUserRestriction(adminComponent, restriction) }
                    .onFailure { Log.w(TAG, "사용자 제한 해제 실패: $restriction", it) }
            }

            // 4) 우리 앱(HomeAlias)의 영구 기본 홈 고정을 푼다.
            runCatching {
                devicePolicyManager.clearPackagePersistentPreferredActivities(
                    adminComponent,
                    appContext.packageName
                )
            }.onFailure { Log.w(TAG, "기본 홈 고정 해제 실패", it) }

            // 5) 기기 고유 런처를 다시 켜고 기본 홈으로 고정해 일반 태블릿처럼 돌려놓는다.
            findStockLauncher()?.let { launcher ->
                runCatching {
                    devicePolicyManager.enableSystemApp(adminComponent, launcher.packageName)
                }.onFailure { Log.w(TAG, "기본 런처 활성화 실패(이미 활성일 수 있음)", it) }
                runCatching {
                    devicePolicyManager.addPersistentPreferredActivity(
                        adminComponent,
                        homeIntentFilter(),
                        launcher
                    )
                }.onFailure { Log.w(TAG, "기본 런처 홈 고정 실패", it) }
            }
        }

        // 6) 보조 수단: 이 화면이 포커스가 있으면 OS 잠금 화면을 즉시 벗어난다.
        exitLockTask(activity)
    }

    /**
     * 기기에 들어 있는 기본(제조사) 런처를 찾는다. 홈 인텐트를 처리하는 앱 중
     * 우리 앱과 설정 앱을 뺀 첫 번째 앱이며, 없으면 null.
     *
     * 비활성화된 런처도 후보로 잡아야 일시 종료 때 다시 켤 수 있어
     * [PackageManager.MATCH_DISABLED_COMPONENTS] 로 조회한다.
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

        val candidate = activities.firstOrNull { info ->
            val packageName = info.activityInfo.packageName
            packageName != appContext.packageName && packageName != SETTINGS_PACKAGE
        } ?: return null

        val packageName = candidate.activityInfo.packageName
        return ComponentName(packageName, candidate.activityInfo.name)
    }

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

        /** 홈 인텐트 필터만 가진 activity-alias(MainActivity 를 가리킴). */
        const val HOME_ALIAS_CLASS = "com.company.streamdeckkiosk.HomeAlias"

        /** 기본 런처 후보에서 제외할 설정 앱 패키지. */
        private const val SETTINGS_PACKAGE = "com.android.settings"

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
