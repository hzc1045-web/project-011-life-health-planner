package com.project011.lifehealthplanner.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.project011.lifehealthplanner.backup.SafBackupPolicy
import com.project011.lifehealthplanner.calendar.CalendarReadStatus
import com.project011.lifehealthplanner.data.TodayReplanPreview
import com.project011.lifehealthplanner.data.command.PlanItemStatus
import com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.domain.calibration.DailyRegimeTag
import com.project011.lifehealthplanner.domain.planner.PlanOption
import com.project011.lifehealthplanner.domain.planner.PlanningOutcome
import com.project011.lifehealthplanner.domain.planner.ScheduleDiffKind
import com.project011.lifehealthplanner.domain.planner.ScheduledBlock
import com.project011.lifehealthplanner.domain.planner.WeekCapacityShortfall
import com.project011.lifehealthplanner.notifications.ReminderDeliveryMode
import com.project011.lifehealthplanner.ui.AppUiState
import com.project011.lifehealthplanner.ui.BusyRangeValidation
import com.project011.lifehealthplanner.ui.TodayUiPolicy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** All Today-cockpit callbacks; every execution action is one tap with zero modal dialogs. */
data class TodayScreenActions(
    val onCompleteOneTap: (PlanItemEntity) -> Unit,
    val onPartial: (PlanItemEntity, Int) -> Unit,
    val onSkip: (PlanItemEntity) -> Unit,
    val onPostpone: (PlanItemEntity) -> Unit,
    val onPreviewReplan: (Boolean) -> Unit,
    val onSelectReplanOption: (String) -> Unit,
    val onRejectAssignment: (String, String?) -> Unit,
    val onConfirmReplanOption: (PlanOption) -> Unit,
    val onDismissReplan: () -> Unit,
    val onUndoLastReplan: (String) -> Unit,
    val onBusyOneHourFromNow: () -> Unit,
    val onAddAdHocBusyBlock: (Int, Int, String) -> Unit,
    val onDeleteAdHocBusyBlock: (String) -> Unit,
    val onAddManualTask: (String, String, Int, Int) -> Unit,
    val onDismissFreshStart: () -> Unit,
    val onRestoreShelved: (String) -> Unit,
    val onOpenExactAlarmSettings: () -> Unit,
    val onSetCalendarFallback: (Boolean) -> Unit,
    val onRetryOutbox: () -> Unit,
    val onSaveDailyReview: (LocalDate, String?, String, String) -> Unit = { _, _, _, _ -> },
    val onMarkAnomalyPeriod: (LocalDate, LocalDate, String) -> Unit = { _, _, _ -> },
    val onDismissAnomalyPrompt: () -> Unit = {},
    val onOpenBackupSettings: () -> Unit = {},
    val onDismissBackupReminder: () -> Unit = {},
)

@Composable
fun TodayScreen(
    state: AppUiState,
    actions: TodayScreenActions,
    padding: PaddingValues,
) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val todayItems = state.planItems
        .filter { item ->
            Instant.ofEpochMilli(item.startAt).atZone(zone).toLocalDate() == today &&
                item.status != PlanItemStatus.DELETED &&
                item.status != PlanItemStatus.SHELVED
        }
        .sortedBy { it.startAt }
    val shelvedItems = state.planItems
        .filter { it.status == PlanItemStatus.SHELVED }
        .sortedByDescending { it.startAt }
    val todayBusyBlocks = state.adHocBusyBlocks
        .filter { it.logicalDate == today.toString() }
        .sortedBy { it.startMin }
    val doneCount = todayItems.count {
        it.status == PlanItemStatus.COMPLETED || it.status == PlanItemStatus.PARTIAL
    }
    val pendingCount = todayItems.count { it.status == PlanItemStatus.PLANNED }
    var showManualAdd by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            CockpitHeader(
                today = today,
                totalCount = todayItems.size,
                doneCount = doneCount,
                pendingCount = pendingCount,
                computing = state.replanComputing,
                onReplan = { actions.onPreviewReplan(state.replanUserRestMode) },
                onToggleManualAdd = { showManualAdd = !showManualAdd },
            )
        }
        if (showManualAdd) {
            item(key = "manual-add") {
                ManualTaskInlineForm(
                    onSubmit = { title, domain, startMin, duration ->
                        actions.onAddManualTask(title, domain, startMin, duration)
                        showManualAdd = false
                    },
                    onCancel = { showManualAdd = false },
                )
            }
        }
        item(key = "status-strip") {
            StatusStrip(state = state, actions = actions)
        }
        // F9: 14-day gentle encrypted backup reminder when unbacked-up writes exist
        val safState = state.safBackupState
        val showBackupBanner = !state.backupReminderDismissed && safState != null &&
            SafBackupPolicy.shouldShowBackupReminder(
                lastBackupAtMs = safState.lastBackupAtMs,
                lastDataWriteAtMs = safState.lastDataWriteAtMs,
                firstDataWriteAtMs = safState.firstDataWriteAtMs,
                nowMs = System.currentTimeMillis(),
            )
        if (showBackupBanner) {
            item(key = "f9-backup-reminder") {
                val days = SafBackupPolicy.daysSinceLastBackup(
                    safState!!.lastBackupAtMs,
                    System.currentTimeMillis(),
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (days != null) {
                                    "已 $days 天未导出加密备份"
                                } else {
                                    "已使用超 14 天，尚未导出加密备份"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "本地库未开启系统云备份，建议前往设置 1 键存至 .lhpenc 文件夹防换机丢失。",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = actions.onOpenBackupSettings) { Text("去备份") }
                        IconButton(onClick = actions.onDismissBackupReminder) {
                            Icon(Icons.Default.Close, contentDescription = "稍后提醒")
                        }
                    }
                }
            }
        }
        // F5: automatic 5-day anomaly period gentle prompt
        val anomaly = state.calibrationReport?.anomalyPeriodPrompt
        if (anomaly != null && !state.anomalyPromptDismissed) {
            item(key = "f5-anomaly-prompt") {
                AnomalyPeriodCard(
                    prompt = anomaly,
                    onIsolate = { tag -> actions.onMarkAnomalyPeriod(anomaly.startDate, anomaly.endDate, tag) },
                    onDismiss = actions.onDismissAnomalyPrompt,
                )
            }
        }
        state.lastReplanUndoOperationId?.let { operationId ->
            item(key = "undo-last-replan") {
                FilledTonalButton(
                    onClick = { actions.onUndoLastReplan(operationId) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null)
                    Text("撤回上次重排（还原重排前快照）", Modifier.padding(start = 8.dp))
                }
            }
        }
        val freshStart = state.freshStartAssessment
        if (freshStart?.triggered == true && !state.freshStartDismissed) {
            item(key = "fresh-start") {
                FreshStartCard(
                    inactiveDays = freshStart.inactiveDays,
                    shelvedCount = maxOf(freshStart.itemsToShelve.size, shelvedItems.size),
                    message = freshStart.bannerMessage,
                    onDismiss = actions.onDismissFreshStart,
                )
            }
        }
        if (shelvedItems.isNotEmpty()) {
            item(key = "shelved-box") {
                ShelvedBox(items = shelvedItems, onRestore = actions.onRestoreShelved)
            }
        }
        item(key = "busy-card") {
            BusyBlocksCard(
                blocks = todayBusyBlocks,
                onBusyOneHour = actions.onBusyOneHourFromNow,
                onAddBlock = actions.onAddAdHocBusyBlock,
                onDelete = actions.onDeleteAdHocBusyBlock,
            )
        }
        state.replanPreview?.let { preview ->
            item(key = "replan-preview") {
                ReplanPreviewSection(
                    preview = preview,
                    selectedOptionId = state.selectedReplanOptionId,
                    rejectedCount = state.rejectedReplanPairs.size,
                    computing = state.replanComputing,
                    restMode = state.replanUserRestMode,
                    shortfalls = state.weekShortfalls.ifEmpty { preview.weekShortfalls },
                    actions = actions,
                )
            }
        }
        if (todayItems.isEmpty()) {
            item(key = "empty") {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("今天还没有安排", style = MaterialTheme.typography.titleMedium)
                        Text("点「+ 添加安排」立即记一件事，或点「局部重排」让周承诺自动排进空档。")
                    }
                }
            }
        } else {
            item(key = "timeline-title") {
                Text("今日时间线", style = MaterialTheme.typography.titleMedium)
            }
            items(todayItems, key = { it.id }) { item ->
                TodayTimelineItem(item = item, actions = actions)
                HorizontalDivider()
            }
        }
        // Stage 2: Evening 30-second micro-review card (nullable energy + abnormal regime tag + rest-day mode)
        item(key = "evening-micro-review") {
            val todayReview = state.dailyReviews.firstOrNull { it.logicalDate == today.toString() }
            EveningMicroReviewCard(
                logicalDate = today,
                initialEnergy = todayReview?.overallEnergy,
                initialRegimeTag = todayReview?.regimeTag ?: DailyRegimeTag.NORMAL,
                initialNote = todayReview?.note.orEmpty(),
                onSave = { energy, regime, note ->
                    actions.onSaveDailyReview(today, energy, regime, note)
                },
            )
        }
    }
}

// region Header & status strip
@Composable
private fun CockpitHeader(
    today: LocalDate,
    totalCount: Int,
    doneCount: Int,
    pendingCount: Int,
    computing: Boolean,
    onReplan: () -> Unit,
    onToggleManualAdd: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val weekday = today.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA)
        Text(
            text = "${today.monthValue}月${today.dayOfMonth}日 $weekday",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = if (totalCount == 0) {
                "今天暂无安排"
            } else {
                "共 $totalCount 项 · 已完成 $doneCount · 待执行 $pendingCount"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onReplan, enabled = !computing) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Text("局部重排", Modifier.padding(start = 6.dp))
            }
            OutlinedButton(onClick = onToggleManualAdd) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("添加安排", Modifier.padding(start = 6.dp))
            }
            if (computing) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun StatusStrip(state: AppUiState, actions: TodayScreenActions) {
    val preview = state.replanPreview
    val unsynced = TodayUiPolicy.unsyncedOutbox(state.syncOutbox)
    val failedCount = TodayUiPolicy.failedOutboxCount(state.syncOutbox)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (preview?.calendarStatus == CalendarReadStatus.UNVERIFIED_NO_PERMISSION) {
            AssistChip(onClick = {}, label = { Text("外部日程未核验（未授权日历读取）") })
        }
        when {
            state.reminderDeliveryMode == ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE -> {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("精确闹钟未开启", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "OriginOS 等系统默认会延迟后台提醒。可开启精确闹钟，或改用系统日历提醒兜底（本地闹钟会全部撤销，不会双响）。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(onClick = actions.onOpenExactAlarmSettings) { Text("开启精确闹钟") }
                            OutlinedButton(onClick = { actions.onSetCalendarFallback(true) }) {
                                Text("切换日历兜底（零双响）")
                            }
                        }
                    }
                }
            }
            state.calendarFallbackPreferred || state.reminderDeliveryMode == ReminderDeliveryMode.CALENDAR_FALLBACK -> {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "提醒由系统日历兜底（本地闹钟已停用，零双响）",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { actions.onSetCalendarFallback(false) }) { Text("切回精确提醒") }
                    }
                }
            }
        }
        if (unsynced.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = buildString {
                            append("${unsynced.size} 项日历/提醒待同步")
                            if (failedCount > 0) append("（$failedCount 项需处理）")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = actions.onRetryOutbox) { Text("重试同步") }
                }
            }
        }
        preview?.allDayBanners?.forEach { banner ->
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                Text(
                    text = "全天 · ${banner.title.ifBlank { "日程" }}（全天事件，不阻塞排程）",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}
// endregion

// region Fresh start & shelved box
@Composable
private fun FreshStartCard(
    inactiveDays: Long,
    shelvedCount: Int,
    message: String?,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "欢迎回来，今天轻装开始",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "收起") }
            }
            Text(
                message?.takeIf { it.isNotBlank() }
                    ?: "离开了 $inactiveDays 天，之前没赶上的 $shelvedCount 项已安静收进搁置盒，不算失败，也不用补。",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "想做哪件，随时从下方「近期搁置盒」1 键拾回今日。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ShelvedBox(items: List<PlanItemEntity>, onRestore: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "近期搁置盒 (${items.size})",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "收起搁置盒" else "展开搁置盒",
                    )
                }
            }
            if (expanded) {
                items.take(20).forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${formatEpochDate(item.startAt)} · ${TodayUiPolicy.domainLabel(item.domain)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onRestore(item.id) }) { Text("拾回今日") }
                    }
                }
            }
        }
    }
}
// endregion

// region Ad-hoc busy blocks (1-tap "busy 1h" + 2-second quick range)
@Composable
private fun BusyBlocksCard(
    blocks: List<AdHocBusyBlockEntity>,
    onBusyOneHour: () -> Unit,
    onAddBlock: (Int, Int, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var showQuickRange by rememberSaveable { mutableStateOf(false) }
    var startText by rememberSaveable { mutableStateOf("14:00") }
    var endText by rememberSaveable { mutableStateOf("16:00") }
    var label by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("今日临时忙时", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onBusyOneHour) {
                    Icon(Icons.Default.Schedule, contentDescription = null)
                    Text("现在起忙 1 小时", Modifier.padding(start = 6.dp))
                }
                OutlinedButton(onClick = { showQuickRange = !showQuickRange }) {
                    Text(if (showQuickRange) "收起快划" else "快划今日忙时段")
                }
            }
            if (showQuickRange) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TodayUiPolicy.BUSY_RANGE_PRESETS.forEach { (start, end) ->
                        val presetStart = TodayUiPolicy.formatMinuteOfDay(start)
                        val presetEnd = TodayUiPolicy.formatMinuteOfDay(end)
                        FilterChip(
                            selected = startText == presetStart && endText == presetEnd,
                            onClick = {
                                startText = presetStart
                                endText = presetEnd
                                error = null
                            },
                            label = { Text(TodayUiPolicy.formatMinuteRange(start, end)) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startText,
                        onValueChange = { startText = it; error = null },
                        label = { Text("开始 HH:mm") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = endText,
                        onValueChange = { endText = it; error = null },
                        label = { Text("结束 HH:mm") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(TodayUiPolicy.MAX_BUSY_LABEL_LENGTH); error = null },
                    label = { Text("标签（可选，如 开会 / 接孩子）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall) }
                Button(
                    onClick = {
                        when (val validation = TodayUiPolicy.validateBusyRangeText(startText, endText, label)) {
                            is BusyRangeValidation.Invalid -> error = validation.message
                            is BusyRangeValidation.Valid -> {
                                onAddBlock(validation.startMin, validation.endMin, validation.label)
                                label = ""
                                error = null
                                showQuickRange = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("划出并局部重排")
                }
            }
            if (blocks.isEmpty()) {
                Text(
                    "还没有划出今日忙时段。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                blocks.forEach { block ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${TodayUiPolicy.formatMinuteRange(block.startMin, block.endMin)} · ${block.label}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onDelete(block.id) }) {
                            Icon(Icons.Default.Close, contentDescription = "删除忙时段 ${block.label}")
                        }
                    }
                }
            }
        }
    }
}
// endregion

// region Manual quick add (offline, works without any plan)
@Composable
private fun ManualTaskInlineForm(
    onSubmit: (String, String, Int, Int) -> Unit,
    onCancel: () -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var domain by rememberSaveable { mutableStateOf("health") }
    var startText by rememberSaveable { mutableStateOf(defaultNextQuarterText()) }
    var duration by rememberSaveable { mutableIntStateOf(30) }
    var error by remember { mutableStateOf<String?>(null) }

    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("快速添加今日安排", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = title,
                onValueChange = { title = it; error = null },
                label = { Text("做什么") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TodayUiPolicy.DOMAINS.forEach { option ->
                    FilterChip(
                        selected = domain == option.key,
                        onClick = { domain = option.key },
                        label = { Text(option.label) },
                    )
                }
            }
            OutlinedTextField(
                value = startText,
                onValueChange = { startText = it; error = null },
                label = { Text("开始 HH:mm") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(15, 30, 45, 60, 90).forEach { minutes ->
                    FilterChip(
                        selected = duration == minutes,
                        onClick = { duration = minutes },
                        label = { Text("$minutes 分钟") },
                    )
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val startMin = TodayUiPolicy.parseHhMm(startText)
                    when {
                        title.isBlank() -> error = "请输入事项标题"
                        startMin == null || startMin >= 24 * 60 -> error = "开始时间格式应为 HH:mm"
                        else -> {
                            onSubmit(title.trim(), domain, startMin, duration)
                            title = ""
                        }
                    }
                }) { Text("添加") }
                TextButton(onClick = onCancel) { Text("取消") }
            }
        }
    }
}
// endregion

// region Replan preview (2–3 Pareto-diverse options)
@Composable
private fun ReplanPreviewSection(
    preview: TodayReplanPreview,
    selectedOptionId: String?,
    rejectedCount: Int,
    computing: Boolean,
    restMode: Boolean,
    shortfalls: List<WeekCapacityShortfall>,
    actions: TodayScreenActions,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("局部重排方案", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (computing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                IconButton(onClick = actions.onDismissReplan) {
                    Icon(Icons.Default.Close, contentDescription = "关闭重排预览")
                }
            }
            when (val outcome = preview.outcome) {
                is PlanningOutcome.UrgentBlocked -> UrgentBlockedNotice(outcome, actions.onDismissReplan)
                is PlanningOutcome.Ready -> ReadyOptions(
                    preview = preview,
                    outcome = outcome,
                    selectedOptionId = selectedOptionId,
                    rejectedCount = rejectedCount,
                    computing = computing,
                    restMode = restMode,
                    shortfalls = shortfalls,
                    actions = actions,
                )
            }
        }
    }
}

@Composable
private fun UrgentBlockedNotice(outcome: PlanningOutcome.UrgentBlocked, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("已安全暂停普通排程", style = MaterialTheme.typography.titleSmall)
            Text(outcome.message.ifBlank { "检测到可能需要紧急处理的健康风险。" })
            Text(
                "如身体不适或出现紧急情况，请立即拨打 ${outcome.emergencyNumber.ifBlank { "120" }} 或联系身边的人。",
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    }
}

@Composable
private fun ReadyOptions(
    preview: TodayReplanPreview,
    outcome: PlanningOutcome.Ready,
    selectedOptionId: String?,
    rejectedCount: Int,
    computing: Boolean,
    restMode: Boolean,
    shortfalls: List<WeekCapacityShortfall>,
    actions: TodayScreenActions,
) {
    val options = (listOf(outcome.primaryOption) + outcome.alternatives).distinctBy { it.id }
    val selected = options.firstOrNull { it.id == selectedOptionId } ?: options.first()

    if (shortfalls.isNotEmpty()) {
        WeekShortfallNotice(shortfalls)
    }
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            FilterChip(
                selected = option.id == selected.id,
                onClick = { actions.onSelectReplanOption(option.id) },
                label = { Text("${option.label} · ${TodayUiPolicy.solveStatusLabel(option.status)}") },
            )
        }
        FilterChip(
            selected = restMode,
            onClick = { actions.onPreviewReplan(!restMode) },
            label = { Text("今天想轻松点") },
        )
    }
    Text(
        text = buildString {
            append("策略：${selected.strategyTag.ifBlank { selected.label }}")
            append(" · ${TodayUiPolicy.solveStatusLabel(selected.status)}")
            if (selected.unscheduledTaskIds.isNotEmpty()) append(" · ${selected.unscheduledTaskIds.size} 项暂未排入")
            if (rejectedCount > 0) append(" · 已否决 $rejectedCount 处")
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    DiffSummaryRow(selected)

    val diffByTask = selected.diffs.associateBy { it.taskId }
    val todayBlocks = selected.blocks
        .filter { it.logicalDate == preview.logicalDate }
        .sortedBy { it.startMin }
    val futureBlocks = selected.blocks
        .filter { it.logicalDate.isAfter(preview.logicalDate) }
        .sortedWith(compareBy<ScheduledBlock>({ it.logicalDate }, { it.startMin }))

    if (todayBlocks.isEmpty()) {
        Text("今天剩余时段不再安排新事项，给自己留白。", style = MaterialTheme.typography.bodyMedium)
    } else {
        todayBlocks.forEach { block ->
            ReplanBlockRow(
                block = block,
                diffKind = diffByTask[block.taskId]?.kind,
                onRejectSlot = { actions.onRejectAssignment(block.taskId, block.windowId) },
                onSkipToday = { actions.onRejectAssignment(block.taskId, null) },
                enabled = !computing,
            )
        }
    }
    if (futureBlocks.isNotEmpty()) {
        Text(
            "本周后续：" + futureBlocks.take(6).joinToString("；") { block ->
                val day = block.logicalDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA)
                "$day ${TodayUiPolicy.formatMinuteRange(block.startMin, block.endMin)} ${block.title}"
            } + if (futureBlocks.size > 6) " 等 ${futureBlocks.size} 段" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    selected.diffs.filter { it.kind == ScheduleDiffKind.DROPPED }.forEach { diff ->
        Text(
            "暂移出：${diff.title}${diff.summary.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    ExplanationBlock(selected)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { actions.onConfirmReplanOption(selected) }, enabled = !computing) {
            Icon(Icons.Default.Check, contentDescription = null)
            Text("确认采用此方案", Modifier.padding(start = 6.dp))
        }
        OutlinedButton(onClick = actions.onDismissReplan) { Text("暂不调整") }
    }
}

@Composable
private fun WeekShortfallNotice(shortfalls: List<WeekCapacityShortfall>) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("本周容量缺口预警", style = MaterialTheme.typography.titleSmall)
            shortfalls.forEach { shortfall ->
                Text(shortfall.message, style = MaterialTheme.typography.bodySmall)
                shortfall.suggestedDecisions.take(3).forEachIndexed { index, decision ->
                    Text("${index + 1}. $decision", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun DiffSummaryRow(option: PlanOption) {
    val counts = option.diffs.groupingBy { it.kind }.eachCount()
    if (counts.isEmpty()) return
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ScheduleDiffKind.entries.forEach { kind ->
            val count = counts[kind] ?: 0
            if (count > 0) DiffTag(kind = kind, text = "${TodayUiPolicy.diffKindLabel(kind)} $count")
        }
    }
}

@Composable
private fun DiffTag(kind: ScheduleDiffKind, text: String) {
    val (container, content) = diffColors(kind)
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.extraSmall) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun diffColors(kind: ScheduleDiffKind): Pair<Color, Color> = when (kind) {
    ScheduleDiffKind.UNCHANGED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    ScheduleDiffKind.MOVED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    ScheduleDiffKind.SPLIT -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    ScheduleDiffKind.ADDED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    ScheduleDiffKind.DROPPED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.outline
}

@Composable
private fun ReplanBlockRow(
    block: ScheduledBlock,
    diffKind: ScheduleDiffKind?,
    onRejectSlot: () -> Unit,
    onSkipToday: () -> Unit,
    enabled: Boolean,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                TodayUiPolicy.formatMinuteRange(block.startMin, block.endMin),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.width(96.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(block.title, style = MaterialTheme.typography.bodyMedium)
                Text(
                    buildString {
                        append(TodayUiPolicy.domainLabel(block.domain))
                        if (block.totalChunks > 1) append(" · 第 ${block.chunkIndex}/${block.totalChunks} 段")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            diffKind?.let { DiffTag(kind = it, text = TodayUiPolicy.diffKindLabel(it)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Spacer(Modifier.width(88.dp))
            TextButton(onClick = onRejectSlot, enabled = enabled) { Text("拒绝此槽") }
            TextButton(onClick = onSkipToday, enabled = enabled) { Text("今日不做") }
        }
    }
}

@Composable
private fun ExplanationBlock(option: PlanOption) {
    val explanation = option.explanation
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (explanation.summary.isNotBlank()) {
            Text(explanation.summary, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            "留白 ${explanation.reservedSlackMinutes} 分钟（${(explanation.reservedSlackRatio * 100).toInt()}%）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        explanation.placementReasons.take(3).forEach {
            Text("· $it", style = MaterialTheme.typography.bodySmall)
        }
        if (explanation.sacrificedPreferences.isNotEmpty()) {
            Text(
                "牺牲的软偏好：" + explanation.sacrificedPreferences.joinToString("；"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        explanation.postponeReflections.forEach {
            Text("反思提示：$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        explanation.shortfallSummaries.forEach {
            Text("缺口：$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
// endregion

// region Today timeline item (1-tap complete / postpone / partial chips / skip)
@Composable
private fun TodayTimelineItem(item: PlanItemEntity, actions: TodayScreenActions) {
    var showPartial by remember(item.id, item.version) { mutableStateOf(false) }
    val actionable = item.status == PlanItemStatus.PLANNED
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.isLocked) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = "已锁定",
                            modifier = Modifier.size(16.dp).padding(end = 2.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    "${formatEpochTime(item.startAt)}–${formatEpochTime(item.endAt)} · ${TodayUiPolicy.domainLabel(item.domain)}" +
                        if (item.isLocked) " · 已锁定" else "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                TodayUiPolicy.planItemStatusLabel(item.status),
                color = statusColor(item.status),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (item.description.isNotBlank()) {
            Text(item.description, style = MaterialTheme.typography.bodySmall)
        }
        if (item.postponeCount > 0) {
            Text(
                "已顺延 ${item.postponeCount} 次，可以拆小一点或换个时段试试",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actionable) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { actions.onCompleteOneTap(item) }) {
                    Icon(Icons.Default.Check, contentDescription = null)
                    Text("完成", Modifier.padding(start = 4.dp))
                }
                OutlinedButton(onClick = { actions.onPostpone(item) }) { Text("顺延") }
                OutlinedButton(onClick = { showPartial = !showPartial }) { Text("部分") }
                TextButton(onClick = { actions.onSkip(item) }) { Text("跳过") }
            }
            if (showPartial) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TodayUiPolicy.PARTIAL_MINUTE_PRESETS.forEach { minutes ->
                        AssistChip(
                            onClick = {
                                showPartial = false
                                actions.onPartial(item, minutes)
                            },
                            label = { Text("${minutes}m") },
                        )
                    }
                }
            }
        } else if (item.status == PlanItemStatus.RESCHEDULED) {
            Text(
                "已顺延，点「局部重排」重新找个空档",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
// endregion

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

private fun formatEpochTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(TIME_FORMATTER)

private fun formatEpochDate(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DATE_FORMATTER)

private fun defaultNextQuarterText(): String {
    val now = ZonedDateTime.now()
    val minuteOfDay = now.hour * 60 + now.minute
    val rounded = ((minuteOfDay + 14) / 15 * 15).coerceAtMost(23 * 60 + 45)
    return TodayUiPolicy.formatMinuteOfDay(rounded)
}

@Composable
private fun statusColor(value: String): Color = when (value) {
    PlanItemStatus.COMPLETED -> MaterialTheme.colorScheme.primary
    PlanItemStatus.PARTIAL -> MaterialTheme.colorScheme.tertiary
    PlanItemStatus.RESCHEDULED -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
