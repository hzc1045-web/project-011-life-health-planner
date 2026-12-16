package com.project011.lifehealthplanner.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockControllerTest {

    @Test
    fun coldStartStartsLockedWhenAppLockEnabled() {
        val controller = AppLockController(elapsedRealtimeProvider = { 1_000L })

        assertFalse(controller.sessionUnlocked.value)
        assertTrue(controller.isLocked(appLockEnabled = true))
        assertFalse(controller.isLocked(appLockEnabled = false))
    }

    @Test
    fun authenticationSucceededUnlocksSession() {
        val controller = AppLockController(elapsedRealtimeProvider = { 1_000L })

        controller.onAuthenticationSucceeded()

        assertTrue(controller.sessionUnlocked.value)
        assertFalse(controller.isLocked(appLockEnabled = true))
    }

    @Test
    fun backgroundBelow60SecondsStaysUnlocked() {
        var now = 10_000L
        val controller = AppLockController(elapsedRealtimeProvider = { now })
        controller.onAuthenticationSucceeded()

        controller.onEnterBackground()
        now += AppLockController.DEFAULT_TIMEOUT_MILLIS - 1L // 59,999 ms
        controller.onEnterForeground()

        assertTrue(controller.sessionUnlocked.value)
        assertFalse(controller.isLocked(appLockEnabled = true))
    }

    @Test
    fun backgroundAtOrAbove60SecondsRelocksSession() {
        var now = 20_000L
        val controller = AppLockController(elapsedRealtimeProvider = { now })
        controller.onAuthenticationSucceeded()

        controller.onEnterBackground()
        now += AppLockController.DEFAULT_TIMEOUT_MILLIS // exactly 60,000 ms
        controller.onEnterForeground()

        assertFalse(controller.sessionUnlocked.value)
        assertTrue(controller.isLocked(appLockEnabled = true))

        // Re-unlock and verify > 60,000 ms also relocks.
        controller.onAuthenticationSucceeded()
        assertFalse(controller.isLocked(appLockEnabled = true))

        controller.onEnterBackground()
        now += AppLockController.DEFAULT_TIMEOUT_MILLIS + 15_000L
        controller.onEnterForeground()

        assertFalse(controller.sessionUnlocked.value)
        assertTrue(controller.isLocked(appLockEnabled = true))
    }

    @Test
    fun configurationChangeWithoutBackgroundDoesNotRelock() {
        var now = 5_000L
        val processController = AppLockController(elapsedRealtimeProvider = { now })
        processController.onAuthenticationSucceeded()

        // Simulate Activity recreation on rotation / dark mode / multi-window:
        // ProcessLifecycleOwner does not emit ON_STOP, and the new Activity
        // reads the same Application-scoped controller.
        now += AppLockController.DEFAULT_TIMEOUT_MILLIS * 5
        processController.onEnterForeground()

        assertTrue(processController.sessionUnlocked.value)
        assertFalse(processController.isLocked(appLockEnabled = true))
    }

    @Test
    fun evaluateAppLockToggleRequiresDeviceCredentialToEnable() {
        assertEquals(
            AppLockToggleDecision.REJECTED_NO_CREDENTIAL,
            evaluateAppLockToggle(targetEnabled = true, hasDeviceCredential = false),
        )
        assertEquals(
            AppLockToggleDecision.ENABLED,
            evaluateAppLockToggle(targetEnabled = true, hasDeviceCredential = true),
        )
        assertEquals(
            AppLockToggleDecision.DISABLED,
            evaluateAppLockToggle(targetEnabled = false, hasDeviceCredential = false),
        )
        assertEquals(
            AppLockToggleDecision.DISABLED,
            evaluateAppLockToggle(targetEnabled = false, hasDeviceCredential = true),
        )
    }

    @Test
    fun enablingAppLockInSessionKeepsCurrentSessionUnlockedUntilTimeout() {
        var now = 100_000L
        val controller = AppLockController(elapsedRealtimeProvider = { now })
        assertFalse(controller.sessionUnlocked.value)

        controller.onAppLockEnabledInSession()
        assertTrue(controller.sessionUnlocked.value)
        assertFalse(controller.isLocked(appLockEnabled = true))

        // Short background stays unlocked.
        controller.onEnterBackground()
        now += 30_000L
        controller.onEnterForeground()
        assertFalse(controller.isLocked(appLockEnabled = true))

        // Background >= 60s relocks as expected.
        controller.onEnterBackground()
        now += AppLockController.DEFAULT_TIMEOUT_MILLIS
        controller.onEnterForeground()
        assertTrue(controller.isLocked(appLockEnabled = true))
    }

    @Test
    fun negativeElapsedTimeRelocksDefensively() {
        var now = 50_000L
        val controller = AppLockController(elapsedRealtimeProvider = { now })
        controller.onAuthenticationSucceeded()

        controller.onEnterBackground()
        now = 49_999L // Clock rollback anomaly: elapsed == -1L
        controller.onEnterForeground()

        assertFalse(controller.sessionUnlocked.value)
        assertTrue(controller.isLocked(appLockEnabled = true))
    }

    @Test
    fun repeatedEnterBackgroundDoesNotResetInitialTimestamp() {
        var now = 10_000L
        val controller = AppLockController(elapsedRealtimeProvider = { now })
        controller.onAuthenticationSucceeded()

        controller.onEnterBackground()
        now += 50_000L
        controller.onEnterBackground() // Must not overwrite original 10_000L
        now += 10_000L // Total 60_000L since first background
        controller.onEnterForeground()

        assertFalse(controller.sessionUnlocked.value)
        assertTrue(controller.isLocked(appLockEnabled = true))
    }

    @Test
    fun disablingAppLockClearsPendingBackgroundTimestamp() {
        var now = 10_000L
        val controller = AppLockController(elapsedRealtimeProvider = { now })
        controller.onAuthenticationSucceeded()

        controller.onEnterBackground()
        controller.onAppLockDisabled()
        now += AppLockController.DEFAULT_TIMEOUT_MILLIS * 2
        controller.onEnterForeground()

        assertTrue(controller.sessionUnlocked.value)
    }
}
