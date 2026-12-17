package com.project011.lifehealthplanner

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.project011.lifehealthplanner.notifications.ExactReminderScheduler
import com.project011.lifehealthplanner.pairing.PairingLinkParser
import com.project011.lifehealthplanner.pairing.PairingLinkResult
import com.project011.lifehealthplanner.pairing.PairingRequest
import com.project011.lifehealthplanner.security.AndroidDeviceCredentialChecker
import com.project011.lifehealthplanner.ui.AppStartupState
import com.project011.lifehealthplanner.ui.AppViewModel
import com.project011.lifehealthplanner.ui.LifeHealthApp
import com.project011.lifehealthplanner.ui.screens.DatabaseRecoveryScreen
import com.project011.lifehealthplanner.ui.screens.OnboardingScreen
import com.project011.lifehealthplanner.ui.theme.LifeHealthTheme

class MainActivity : FragmentActivity() {
    private var pendingPairing by mutableStateOf<PairingRequest?>(null)
    private var pairingLinkError by mutableStateOf<String?>(null)

    /** Monotonic token: every reminder-notification tap bumps it so the UI jumps to 「今日」. */
    private var navigateToTodayToken by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handlePairingIntent(intent)
        // A recreated activity (configuration change / process restore) must not replay
        // the original notification navigation.
        if (savedInstanceState == null) {
            handleNavigationIntent(intent)
        } else {
            intent?.removeExtra(ExactReminderScheduler.EXTRA_NAVIGATE_DESTINATION)
        }
        setContent {
            LifeHealthTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    val viewModel: AppViewModel = viewModel()
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    when (val startup = state.startupState) {
                        AppStartupState.Loading -> StartupLoadingScreen()
                        is AppStartupState.RecoveryRequired -> DatabaseRecoveryScreen(
                            failure = startup.failure,
                            onRetry = viewModel::retryDatabaseInit,
                            loading = state.loading,
                            message = state.message,
                            onRecoverFromLhpEnc = viewModel::recoverDatabaseFromLhpEnc,
                        )
                        AppStartupState.Onboarding -> OnboardingScreen(
                            loading = state.loading,
                            message = state.message,
                            onSave = viewModel::saveOnboarding,
                        )
                        is AppStartupState.Ready -> {
                            if (state.isAppLocked) {
                                BiometricGate(
                                    activity = this@MainActivity,
                                    onAuthenticated = viewModel::onAppUnlocked,
                                )
                            } else {
                                LifeHealthApp(
                                    viewModel = viewModel,
                                    state = state,
                                    navigateToTodayToken = navigateToTodayToken,
                                    onNavigateToTodayConsumed = { navigateToTodayToken = 0 },
                                )
                                PairingLinkDialogs(
                                    request = pendingPairing,
                                    error = pairingLinkError,
                                    currentlyPaired = state.paired,
                                    currentServer = state.companionServer,
                                    onConfirm = { request ->
                                        pendingPairing = null
                                        viewModel.pair(request.serverUrl, request.code)
                                    },
                                    onDismissRequest = { pendingPairing = null },
                                    onDismissError = { pairingLinkError = null },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingIntent(intent)
        handleNavigationIntent(intent)
    }

    private fun handleNavigationIntent(intent: Intent?) {
        val destination = intent?.getStringExtra(ExactReminderScheduler.EXTRA_NAVIGATE_DESTINATION) ?: return
        // Consume the extra so that configuration changes never trigger a duplicate jump.
        intent.removeExtra(ExactReminderScheduler.EXTRA_NAVIGATE_DESTINATION)
        if (destination == ExactReminderScheduler.DESTINATION_TODAY) {
            navigateToTodayToken += 1
        }
    }

    private fun handlePairingIntent(intent: Intent?) {
        val rawLink = intent?.dataString ?: return
        intent.data = null
        when (val result = PairingLinkParser.parse(rawLink)) {
            is PairingLinkResult.Valid -> {
                pendingPairing = result.request
                pairingLinkError = null
            }
            is PairingLinkResult.Invalid -> {
                pendingPairing = null
                pairingLinkError = result.message
            }
        }
    }
}

@Composable
private fun StartupLoadingScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        CircularProgressIndicator()
        Text(
            text = "人生健康规划助手",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = "正在安全加载本地数据…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PairingLinkDialogs(
    request: PairingRequest?,
    error: String?,
    currentlyPaired: Boolean,
    currentServer: String,
    onConfirm: (PairingRequest) -> Unit,
    onDismissRequest: () -> Unit,
    onDismissError: () -> Unit,
) {
    if (request != null) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text("确认电脑配对") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("待配对电脑地址")
                    Text(
                        request.serverUrl,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (currentlyPaired) {
                        Text(
                            "当前已配对 ${currentServer.ifBlank { "另一台电脑" }}。确认后将替换现有配对。",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text("请只确认你刚刚在可信电脑上生成的配对二维码。")
                }
            },
            confirmButton = {
                Button(onClick = { onConfirm(request) }) { Text("确认配对") }
            },
            dismissButton = {
                TextButton(onClick = onDismissRequest) { Text("取消") }
            },
        )
    }
    if (error != null) {
        AlertDialog(
            onDismissRequest = onDismissError,
            title = { Text("无法使用配对链接") },
            text = { Text(error) },
            confirmButton = {
                TextButton(onClick = onDismissError) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun BiometricGate(
    activity: FragmentActivity,
    onAuthenticated: () -> Unit,
) {
    var error by remember { mutableStateOf<String?>(null) }
    var authenticating by remember { mutableStateOf(false) }
    val currentOnAuthenticated by rememberUpdatedState(onAuthenticated)
    val lifecycleOwner = LocalLifecycleOwner.current

    fun authenticate() {
        if (authenticating) return
        val authenticators = AndroidDeviceCredentialChecker.ALLOWED_AUTHENTICATORS
        val manager = BiometricManager.from(activity)
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            error = "设备未设置可用的指纹、面容或锁屏凭据，请先在系统设置中启用。"
            return
        }
        authenticating = true
        error = null
        val prompt = BiometricPrompt(
            activity,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    error = null
                    currentOnAuthenticated()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authenticating = false
                    error = errString.toString().ifBlank { "身份验证未完成，请重试" }
                }
            },
        )
        runCatching {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle("解锁人生健康规划助手")
                    .setSubtitle("验证身份后查看个人健康与生活数据")
                    .setAllowedAuthenticators(authenticators)
                    .build(),
            )
        }.onFailure { throwable ->
            authenticating = false
            error = throwable.message ?: "无法启动身份验证，请点击重试"
        }
    }

    LaunchedEffect(Unit) {
        lifecycleOwner.lifecycle.withResumed {
            authenticate()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text("个人数据已锁定", style = MaterialTheme.typography.headlineSmall)
        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Button(
            onClick = ::authenticate,
            enabled = !authenticating,
            modifier = Modifier.padding(top = 20.dp),
        ) {
            Text("重新验证")
        }
    }
}
