package com.project011.lifehealthplanner.security

import android.content.Context
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface DeviceCredentialChecker {
    fun canAuthenticate(): Boolean
}

class AndroidDeviceCredentialChecker(private val context: Context) : DeviceCredentialChecker {
    override fun canAuthenticate(): Boolean =
        BiometricManager.from(context).canAuthenticate(ALLOWED_AUTHENTICATORS) ==
            BiometricManager.BIOMETRIC_SUCCESS

    companion object {
        const val ALLOWED_AUTHENTICATORS: Int =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}

enum class AppLockToggleDecision {
    ENABLED,
    DISABLED,
    REJECTED_NO_CREDENTIAL,
}

fun evaluateAppLockToggle(
    targetEnabled: Boolean,
    hasDeviceCredential: Boolean,
): AppLockToggleDecision = when {
    !targetEnabled -> AppLockToggleDecision.DISABLED
    hasDeviceCredential -> AppLockToggleDecision.ENABLED
    else -> AppLockToggleDecision.REJECTED_NO_CREDENTIAL
}

class AppLockController(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val elapsedRealtimeProvider: () -> Long = { SystemClock.elapsedRealtime() },
) {
    init {
        require(timeoutMillis >= 0L) { "timeoutMillis must be non-negative" }
    }

    private val lock = Any()
    private val _sessionUnlocked = MutableStateFlow(false)
    val sessionUnlocked: StateFlow<Boolean> = _sessionUnlocked.asStateFlow()

    private var backgroundedAtElapsedMs: Long? = null
    private var lifecycleAttached = false

    fun onAuthenticationSucceeded() {
        synchronized(lock) {
            backgroundedAtElapsedMs = null
            _sessionUnlocked.value = true
        }
    }

    fun onAppLockEnabledInSession() {
        synchronized(lock) {
            backgroundedAtElapsedMs = null
            _sessionUnlocked.value = true
        }
    }

    fun onAppLockDisabled() {
        synchronized(lock) {
            backgroundedAtElapsedMs = null
        }
    }

    fun onEnterBackground() {
        synchronized(lock) {
            if (_sessionUnlocked.value && backgroundedAtElapsedMs == null) {
                backgroundedAtElapsedMs = elapsedRealtimeProvider()
            }
        }
    }

    fun onEnterForeground() {
        synchronized(lock) {
            val backgroundedAt = backgroundedAtElapsedMs
            backgroundedAtElapsedMs = null
            if (_sessionUnlocked.value && backgroundedAt != null) {
                val elapsed = elapsedRealtimeProvider() - backgroundedAt
                if (elapsed >= timeoutMillis || elapsed < 0L) {
                    _sessionUnlocked.value = false
                }
            }
        }
    }

    fun isLocked(appLockEnabled: Boolean): Boolean =
        appLockEnabled && !_sessionUnlocked.value

    fun attachToProcessLifecycle(lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle) {
        synchronized(lock) {
            if (lifecycleAttached) return
            lifecycleAttached = true
        }
        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> onEnterBackground()
                    Lifecycle.Event.ON_START -> onEnterForeground()
                    else -> Unit
                }
            },
        )
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 60_000L
    }
}
