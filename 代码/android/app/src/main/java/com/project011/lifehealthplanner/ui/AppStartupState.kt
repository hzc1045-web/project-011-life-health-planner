package com.project011.lifehealthplanner.ui

import com.project011.lifehealthplanner.data.local.DatabaseFailureInfo
import com.project011.lifehealthplanner.data.local.DatabaseInitState
import com.project011.lifehealthplanner.data.local.UserProfileEntity

sealed interface AppStartupState {
    data object Loading : AppStartupState
    data class RecoveryRequired(val failure: DatabaseFailureInfo) : AppStartupState
    data object Onboarding : AppStartupState
    data class Ready(val appLockEnabled: Boolean) : AppStartupState
}

fun resolveAppStartupState(
    databaseState: DatabaseInitState<*>,
    profileLoaded: Boolean,
    profile: UserProfileEntity?,
): AppStartupState = when (databaseState) {
    is DatabaseInitState.Opening -> AppStartupState.Loading
    is DatabaseInitState.Failed -> AppStartupState.RecoveryRequired(databaseState.info)
    is DatabaseInitState.Ready<*> -> when {
        !profileLoaded -> AppStartupState.Loading
        profile?.onboardingComplete == true -> AppStartupState.Ready(
            appLockEnabled = profile.appLockEnabled,
        )
        else -> AppStartupState.Onboarding
    }
}
