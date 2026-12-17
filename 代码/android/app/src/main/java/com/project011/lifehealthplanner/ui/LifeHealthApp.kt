package com.project011.lifehealthplanner.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.project011.lifehealthplanner.ui.screens.GoalsScreen
import com.project011.lifehealthplanner.ui.screens.HealthScreen
import com.project011.lifehealthplanner.ui.screens.ReviewCalibrationScreen
import com.project011.lifehealthplanner.ui.screens.SettingsScreen
import com.project011.lifehealthplanner.ui.screens.TodayScreen
import com.project011.lifehealthplanner.ui.screens.TodayScreenActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private enum class Destination(val label: String, val icon: ImageVector) {
    TODAY("今日", Icons.Default.Home),
    GOALS("承诺", Icons.Default.Flag),
    HEALTH("健康", Icons.Default.FavoriteBorder),
    REVIEW("校准", Icons.Default.Insights),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LifeHealthApp(
    viewModel: AppViewModel,
    state: AppUiState,
    navigateToTodayToken: Int = 0,
    onNavigateToTodayConsumed: () -> Unit = {},
) {
    var destination by rememberSaveable { mutableStateOf(Destination.TODAY) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val messageSnackbar = remember { SnackbarHostState() }
    val undoSnackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnNavigateConsumed by rememberUpdatedState(onNavigateToTodayConsumed)

    DisposableEffect(lifecycleOwner, viewModel) {
        // LifecycleRegistry replays ON_RESUME to a freshly added observer when the host is
        // already resumed, so this also covers the very first composition.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshHealthConnectStatus()
                viewModel.refreshReminderMode()
                viewModel.refreshOriginOsDiagnostics()
                viewModel.runStartupHousekeeping()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Reminder notification tap → jump straight to「今日」.
    LaunchedEffect(navigateToTodayToken) {
        if (navigateToTodayToken > 0) {
            destination = Destination.TODAY
            showSettings = false
            currentOnNavigateConsumed()
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            messageSnackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    // 5-second undo snackbar (latest one-tap / replan action wins).
    val undoBanner = state.undoBanner
    LaunchedEffect(undoBanner?.operationId) {
        val banner = undoBanner ?: return@LaunchedEffect
        val remaining = TodayUiPolicy.remainingMs(
            createdAtMs = banner.createdAtMs,
            timeoutMs = TodayUiPolicy.UNDO_BANNER_TIMEOUT_MS,
            nowMs = System.currentTimeMillis(),
        )
        if (remaining <= 0L) {
            viewModel.clearUndoBanner(banner.operationId)
            return@LaunchedEffect
        }
        val result = withTimeoutOrNull(remaining) {
            undoSnackbar.showSnackbar(
                message = banner.message,
                actionLabel = "撤销",
                withDismissAction = true,
                duration = SnackbarDuration.Indefinite,
            )
        }
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.undoAction(banner.operationId)
        } else {
            viewModel.clearUndoBanner(banner.operationId)
        }
    }

    // 3-second optional attribution chips: auto-dismiss keeps the reason NULL.
    val deferralBanner = state.deferralBanner
    LaunchedEffect(deferralBanner?.ledgerOperationId) {
        val banner = deferralBanner ?: return@LaunchedEffect
        delay(
            TodayUiPolicy.remainingMs(
                createdAtMs = banner.createdAtMs,
                timeoutMs = TodayUiPolicy.DEFERRAL_BANNER_TIMEOUT_MS,
                nowMs = System.currentTimeMillis(),
            ),
        )
        viewModel.clearDeferralBanner(banner.ledgerOperationId)
    }

    val todayActions = remember(viewModel, context) {
        TodayScreenActions(
            onCompleteOneTap = viewModel::completePlanItemOneTap,
            onPartial = viewModel::partialPlanItem,
            onSkip = viewModel::skipPlanItem,
            onPostpone = viewModel::postponePlanItem,
            onPreviewReplan = { restMode -> viewModel.previewReplanToday(restMode) },
            onSelectReplanOption = viewModel::selectReplanOption,
            onRejectAssignment = viewModel::rejectReplanAssignment,
            onConfirmReplanOption = viewModel::confirmReplanOption,
            onDismissReplan = viewModel::dismissReplanPreview,
            onUndoLastReplan = viewModel::undoAction,
            onBusyOneHourFromNow = { viewModel.addBusyOneHourFromNow() },
            onAddAdHocBusyBlock = viewModel::addAdHocBusyBlock,
            onDeleteAdHocBusyBlock = viewModel::deleteAdHocBusyBlock,
            onAddManualTask = { title, domain, startMin, duration ->
                viewModel.addTodayManualTask(title, domain, startMin, duration)
            },
            onDismissFreshStart = viewModel::dismissFreshStart,
            onRestoreShelved = viewModel::restoreShelvedPlanItem,
            onOpenExactAlarmSettings = {
                viewModel.createExactAlarmSettingsIntent()?.let { intent ->
                    runCatching { context.startActivity(intent) }
                }
            },
            onSetCalendarFallback = viewModel::setCalendarFallbackPreferred,
            onRetryOutbox = viewModel::retryOutboxReconciliation,
            onSaveDailyReview = viewModel::saveDailyMicroReview,
            onMarkAnomalyPeriod = viewModel::markAnomalyPeriod,
            onDismissAnomalyPrompt = viewModel::dismissAnomalyPrompt,
            onOpenBackupSettings = { showSettings = true },
            onDismissBackupReminder = viewModel::dismissBackupReminder,
        )
    }

    if (showSettings) {
        Box(Modifier.fillMaxSize()) {
            SettingsScreen(state = state, viewModel = viewModel, onDismiss = { showSettings = false })
            SnackbarHost(
                hostState = messageSnackbar,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            )
            if (state.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(destination.label) },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Destination.entries.forEach { item ->
                    NavigationBarItem(
                        selected = destination == item,
                        onClick = { destination = item },
                        icon = { Icon(item.icon, contentDescription = null) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
        snackbarHost = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                deferralBanner?.let { banner ->
                    DeferralAttributionBar(
                        banner = banner,
                        onPick = { reason -> viewModel.attachDeferralReason(banner.ledgerOperationId, reason) },
                        onClose = { viewModel.clearDeferralBanner(banner.ledgerOperationId) },
                    )
                }
                SnackbarHost(undoSnackbar)
                SnackbarHost(messageSnackbar)
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            when (destination) {
                Destination.TODAY -> TodayScreen(state, todayActions, padding)
                Destination.GOALS -> GoalsScreen(state, viewModel, padding)
                Destination.HEALTH -> HealthScreen(state, viewModel, padding)
                Destination.REVIEW -> ReviewCalibrationScreen(state, viewModel, padding)
            }
            if (state.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

/**
 * Non-blocking optional attribution strip shown right after a 1-tap postpone. It never steals
 * focus, never blocks the screen and disappears by itself after 3 seconds (reason stays NULL).
 */
@Composable
private fun DeferralAttributionBar(
    banner: DeferralBannerState,
    onPick: (String) -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "已顺延「${banner.itemTitle}」· 原因可选，不点也行",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "关闭归因")
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TodayUiPolicy.DEFERRAL_REASONS.forEach { option ->
                    AssistChip(onClick = { onPick(option.key) }, label = { Text(option.label) })
                }
            }
        }
    }
}
