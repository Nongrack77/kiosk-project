package com.company.streamdeckkiosk.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 기본 런처 선택([KioskPolicyManager.selectStockLauncherCandidate]) 단위 테스트.
 *
 * v1.0.7까지는 `queryIntentActivities(CATEGORY_HOME, MATCH_DISABLED_COMPONENTS)` 의
 * 첫 항목을 그대로 기본 런처로 골랐다. 삼성 태블릿(One UI 홈)에서는 그 첫 항목이
 * 비활성 더미(`com.google.android.apps.restore/...StubLauncherActivity`)여서
 * 기본 홈 설정·실행이 모두 실패했다. 아래 `samsungOneUiHome()` 목록은 실기기 진단
 * 화면에서 확인한 순서·상태를 그대로 옮긴 것이다.
 */
class StockLauncherSelectionTest {

    private val ownPackage = "com.company.streamdeckkiosk"

    private fun candidate(packageName: String, className: String, enabled: Boolean = true) =
        LauncherCandidate(packageName = packageName, className = className, enabled = enabled)

    /**
     * 실기기(삼성 태블릿) 홈 후보 목록.
     * 비활성 더미가 맨 앞에 오고, 셋업 마법사·설정이 섞여 있으며, 실제 런처는 One UI 홈이다.
     */
    private fun samsungOneUiHome(): List<LauncherCandidate> = listOf(
        candidate(
            "com.google.android.apps.restore",
            "com.google.android.apps.restore.StubLauncherActivity",
            enabled = false,
        ),
        candidate(
            "com.google.android.apps.restore",
            "com.google.android.apps.restore.PostEncryptionActivity",
            enabled = false,
        ),
        candidate(
            "com.sec.android.app.SecSetupWizard",
            "com.sec.android.app.SecSetupWizard.SecSetupWizardLauncher",
            enabled = true,
        ),
        candidate(
            "com.sec.android.app.launcher",
            "com.sec.android.app.launcher.activities.LauncherActivity",
            enabled = true,
        ),
        candidate(ownPackage, "$ownPackage.HomeAlias", enabled = true),
        candidate(
            "com.android.settings",
            "com.android.settings.Settings",
            enabled = true,
        ),
    )

    @Test
    fun picksOneUiHomeFromRealSamsungTabletList() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            samsungOneUiHome(),
            ownPackage,
        )

        assertEquals("com.sec.android.app.launcher", picked?.packageName)
        assertEquals(
            "com.sec.android.app.launcher.activities.LauncherActivity",
            picked?.className,
        )
    }

    @Test
    fun disabledStubAtTheTopIsNeverPicked() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            samsungOneUiHome(),
            ownPackage,
        )

        assertEquals(false, picked?.packageName?.startsWith("com.google.android.apps.restore"))
    }

    @Test
    fun ownHomeAliasAndSettingsAreExcluded() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            listOf(
                candidate(ownPackage, "$ownPackage.HomeAlias"),
                candidate("com.android.settings", "com.android.settings.Settings"),
                candidate("com.example.other", "com.example.other.Home"),
            ),
            ownPackage,
        )

        assertEquals("com.example.other", picked?.packageName)
    }

    @Test
    fun setupAndProvisioningPackagesAreExcludedEvenWhenOnlyEnabledOnes() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            listOf(
                candidate("com.sec.android.app.SecSetupWizard", "SecSetupWizardLauncher"),
                candidate("com.google.android.setupwizard", "SetupWizardActivity"),
                candidate("com.android.managedprovisioning", "ProvisioningActivity"),
                candidate("com.google.android.apps.restore", "RestoreActivity"),
                candidate("com.google.android.gms", "GmsHomeActivity"),
            ),
            ownPackage,
        )

        assertNull(picked)
    }

    @Test
    fun knownLauncherWinsOverUnknownHomeAppThatComesFirst() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            listOf(
                candidate("com.vendor.kioskbrowser", "com.vendor.kioskbrowser.Home"),
                candidate("com.sec.android.app.launcher", "LauncherActivity"),
            ),
            ownPackage,
        )

        assertEquals("com.sec.android.app.launcher", picked?.packageName)
    }

    @Test
    fun preferredLauncherOrderIsOneUiHomeThenEasyLauncherThenLauncher3ThenNexus() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            listOf(
                candidate("com.google.android.apps.nexuslauncher", "NexusLauncherActivity"),
                candidate("com.android.launcher3", "Launcher3"),
                candidate("com.sec.android.app.easylauncher", "EasyLauncher"),
                candidate("com.sec.android.app.launcher", "LauncherActivity"),
            ),
            ownPackage,
        )

        assertEquals("com.sec.android.app.launcher", picked?.packageName)
    }

    @Test
    fun firstRemainingEnabledCandidateIsUsedWhenNoKnownLauncher() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            listOf(
                candidate("com.vendor.first", "FirstHome"),
                candidate("com.vendor.second", "SecondHome"),
            ),
            ownPackage,
        )

        assertEquals("com.vendor.first", picked?.packageName)
    }

    @Test
    fun disabledKnownLauncherIsFallbackOnlyWhenNothingIsEnabled() {
        val picked = KioskPolicyManager.selectStockLauncherCandidate(
            listOf(
                candidate("com.google.android.apps.restore", "StubLauncherActivity", enabled = false),
                candidate("com.sec.android.app.launcher", "LauncherActivity", enabled = false),
            ),
            ownPackage,
        )

        assertEquals("com.sec.android.app.launcher", picked?.packageName)
    }

    @Test
    fun returnNullWhenListIsEmpty() {
        assertNull(KioskPolicyManager.selectStockLauncherCandidate(emptyList(), ownPackage))
        assertNull(KioskPolicyManager.selectStockLauncher(emptyList(), ownPackage))
    }
}
