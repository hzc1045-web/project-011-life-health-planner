package com.project011.lifehealthplanner.ui

import com.project011.lifehealthplanner.data.local.DatabaseFailureInfo
import com.project011.lifehealthplanner.data.local.DatabaseFailureKind
import com.project011.lifehealthplanner.data.local.DatabaseInitState
import com.project011.lifehealthplanner.data.local.UserProfileEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class AppStartupStateTest {

    @Test
    fun openingDatabaseResolvesToLoading() {
        assertEquals(
            AppStartupState.Loading,
            resolveAppStartupState(
                databaseState = DatabaseInitState.Opening,
                profileLoaded = false,
                profile = null,
            ),
        )
        assertEquals(
            AppStartupState.Loading,
            resolveAppStartupState(
                databaseState = DatabaseInitState.Opening,
                profileLoaded = true,
                profile = UserProfileEntity(onboardingComplete = true, appLockEnabled = true),
            ),
        )
    }

    @Test
    fun readyDatabaseBeforeProfileEmissionStaysLoadingAndNeverFlashesOnboarding() {
        assertEquals(
            AppStartupState.Loading,
            resolveAppStartupState(
                databaseState = DatabaseInitState.Ready("repo"),
                profileLoaded = false,
                profile = null,
            ),
        )
        assertEquals(
            AppStartupState.Loading,
            resolveAppStartupState(
                databaseState = DatabaseInitState.Ready("repo"),
                profileLoaded = false,
                profile = UserProfileEntity(onboardingComplete = false),
            ),
        )
    }

    @Test
    fun readyDatabaseWithNullProfileResolvesToOnboarding() {
        assertEquals(
            AppStartupState.Onboarding,
            resolveAppStartupState(
                databaseState = DatabaseInitState.Ready("repo"),
                profileLoaded = true,
                profile = null,
            ),
        )
    }

    @Test
    fun readyDatabaseWithIncompleteProfileResolvesToOnboarding() {
        assertEquals(
            AppStartupState.Onboarding,
            resolveAppStartupState(
                databaseState = DatabaseInitState.Ready("repo"),
                profileLoaded = true,
                profile = UserProfileEntity(
                    onboardingComplete = false,
                    appLockEnabled = true,
                ),
            ),
        )
    }

    @Test
    fun readyDatabaseWithCompletedProfileResolvesToReadyWithLockFlag() {
        assertEquals(
            AppStartupState.Ready(appLockEnabled = true),
            resolveAppStartupState(
                databaseState = DatabaseInitState.Ready("repo"),
                profileLoaded = true,
                profile = UserProfileEntity(
                    onboardingComplete = true,
                    appLockEnabled = true,
                ),
            ),
        )
        assertEquals(
            AppStartupState.Ready(appLockEnabled = false),
            resolveAppStartupState(
                databaseState = DatabaseInitState.Ready("repo"),
                profileLoaded = true,
                profile = UserProfileEntity(
                    onboardingComplete = true,
                    appLockEnabled = false,
                ),
            ),
        )
    }

    @Test
    fun failedDatabaseResolvesToRecoveryRequired() {
        val keystoreFailure = DatabaseFailureInfo(
            kind = DatabaseFailureKind.KEYSTORE_UNAVAILABLE,
            title = "本地安全密钥暂不可用",
            userMessage = "原数据库已保留",
            technicalSummary = "DatabaseKeyUnavailableException",
            databaseFileExists = true,
            databaseFileSizeBytes = 4096L,
            originalDatabasePreserved = true,
        )
        assertEquals(
            AppStartupState.RecoveryRequired(keystoreFailure),
            resolveAppStartupState(
                databaseState = DatabaseInitState.Failed(keystoreFailure),
                profileLoaded = false,
                profile = null,
            ),
        )

        val openFailure = DatabaseFailureInfo(
            kind = DatabaseFailureKind.OPEN_OR_MIGRATION_FAILED,
            title = "本地数据库暂时无法打开",
            userMessage = "原数据库已保留",
            technicalSummary = "IllegalStateException",
            databaseFileExists = true,
            databaseFileSizeBytes = 8192L,
            originalDatabasePreserved = true,
        )
        assertEquals(
            AppStartupState.RecoveryRequired(openFailure),
            resolveAppStartupState(
                databaseState = DatabaseInitState.Failed(openFailure),
                profileLoaded = true,
                profile = UserProfileEntity(onboardingComplete = true),
            ),
        )
    }
}
