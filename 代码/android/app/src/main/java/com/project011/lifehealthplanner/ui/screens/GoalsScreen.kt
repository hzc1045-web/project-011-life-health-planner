package com.project011.lifehealthplanner.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.LifeGoalEntity
import com.project011.lifehealthplanner.data.local.RoutineBusyTemplateEntity
import com.project011.lifehealthplanner.domain.ledger.CommitmentKind
import com.project011.lifehealthplanner.domain.ledger.CommitmentLedgerEngine
import com.project011.lifehealthplanner.domain.ledger.CommitmentProgress
import com.project011.lifehealthplanner.domain.ledger.CommitmentUnit
import com.project011.lifehealthplanner.domain.planner.WeekCapacityShortfall
import com.project011.lifehealthplanner.ui.AppUiState
import com.project011.lifehealthplanner.ui.AppViewModel
import com.project011.lifehealthplanner.ui.BusyRangeValidation
import com.project011.lifehealthplanner.ui.TodayUiPolicy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private enum class CommitmentsSection(val label: String) {
    COMMITMENTS("周承诺与里程碑"),
    GOALS("长期目标"),
    ROUTINE_BUSY("固定作息忙时"),
}

@Composable
fun GoalsScreen(
    state: AppUiState,
    viewModel: AppViewModel,
    padding: PaddingValues,
) {
    var activeSection by rememberSaveable { mutableStateOf(CommitmentsSection.COMMITMENTS) }
    val currentWeekKey = remember { CommitmentLedgerEngine.weekKeyOf(LocalDate.now()) }
    val goalsList = state.allGoals.ifEmpty { state.goals }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("承诺与作息模板", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "当前周 $currentWeekKey · 周进度一律从完成账本实时重算",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (state.weekShortfalls.isNotEmpty()) {
            item(key = "week-shortfalls") {
                CommitmentsShortfallBanner(state.weekShortfalls)
            }
        }

        if (state.rolledOverCommitmentCount > 0) {
            item(key = "rollover-notice") {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        text = "本周已自动延续 ${state.rolledOverCommitmentCount} 项常驻周配额草稿，可随时编辑、暂停或归档。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                    )
                }
            }
        }

        item(key = "section-tabs") {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CommitmentsSection.entries.forEach { section ->
                    FilterChip(
                        selected = activeSection == section,
                        onClick = { activeSection = section },
                        label = { Text(section.label) },
                    )
                }
            }
        }

        when (activeSection) {
            CommitmentsSection.COMMITMENTS -> {
                item(key = "commitments-editor") {
                    CommitmentsSectionContent(
                        commitments = state.commitments,
                        goals = goalsList,
                        weekProgress = state.weekProgress,
                        currentWeekKey = currentWeekKey,
                        onSave = viewModel::upsertCommitment,
                        onStatusChange = viewModel::updateCommitmentStatus,
                        onDelete = viewModel::deleteCommitment,
                    )
                }
            }
            CommitmentsSection.GOALS -> {
                item(key = "goals-editor") {
                    LongTermGoalsSectionContent(
                        goals = goalsList,
                        onSave = viewModel::upsertGoal,
                        onStatusChange = viewModel::updateGoalStatus,
                        onDelete = viewModel::deleteGoal,
                    )
                }
            }
            CommitmentsSection.ROUTINE_BUSY -> {
                item(key = "routine-busy-editor") {
                    RoutineBusySectionContent(
                        templates = state.routineBusyTemplates,
                        onSave = viewModel::upsertRoutineBusyTemplate,
                        onToggle = viewModel::toggleRoutineBusyTemplate,
                        onDelete = viewModel::deleteRoutineBusyTemplate,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommitmentsShortfallBanner(shortfalls: List<WeekCapacityShortfall>) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("周内容量缺口预警", style = MaterialTheme.typography.titleSmall)
            shortfalls.forEach { shortfall ->
                Text(shortfall.message, style = MaterialTheme.typography.bodySmall)
                shortfall.suggestedDecisions.take(3).forEachIndexed { idx, advice ->
                    Text("${idx + 1}. $advice", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun CommitmentsSectionContent(
    commitments: List<CommitmentEntity>,
    goals: List<LifeGoalEntity>,
    weekProgress: Map<String, CommitmentProgress>,
    currentWeekKey: String,
    onSave: (CommitmentEntity) -> Unit,
    onStatusChange: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var editing by remember { mutableStateOf<CommitmentEntity?>(null) }
    var kind by rememberSaveable { mutableStateOf(CommitmentKind.WEEKLY_QUOTA) }
    var unit by rememberSaveable { mutableStateOf(CommitmentUnit.MINUTES) }
    var domain by rememberSaveable { mutableStateOf("health") }
    var title by rememberSaveable { mutableStateOf("") }
    var targetAmountText by rememberSaveable { mutableStateOf("120") }
    var defaultDurationText by rememberSaveable { mutableStateOf("30") }
    var priority by rememberSaveable { mutableIntStateOf(4) }
    var splittable by rememberSaveable { mutableStateOf(true) }
    var minChunkText by rememberSaveable { mutableStateOf("25") }
    var intensity by rememberSaveable { mutableStateOf("light") }
    var linkedGoalId by rememberSaveable { mutableStateOf<String?>(null) }
    var deadlineDateText by rememberSaveable { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }

    fun resetForm() {
        editing = null
        kind = CommitmentKind.WEEKLY_QUOTA
        unit = CommitmentUnit.MINUTES
        domain = "health"
        title = ""
        targetAmountText = "120"
        defaultDurationText = "30"
        priority = 4
        splittable = true
        minChunkText = "25"
        intensity = "light"
        linkedGoalId = null
        deadlineDateText = ""
        formError = null
    }

    fun loadForEdit(item: CommitmentEntity) {
        editing = item
        kind = item.kind
        unit = item.unit
        domain = item.domain
        title = item.title
        targetAmountText = item.targetAmount.toString()
        defaultDurationText = item.defaultDurationMinutes.toString()
        priority = item.priority
        splittable = item.splittable
        minChunkText = item.minChunkMinutes.toString()
        intensity = item.intensityLevel
        linkedGoalId = item.goalId
        deadlineDateText = item.deadlineAt?.let { millis ->
            Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        }.orEmpty()
        formError = null
    }

    val goalTitleById = goals.associate { it.id to it.title }
    val sortedCommitments = commitments.sortedWith(
        compareBy<CommitmentEntity> { TodayUiPolicy.COMMITMENT_STATUS_ORDER.indexOf(it.status).let { idx -> if (idx < 0) 99 else idx } }
            .thenByDescending { it.priority }
            .thenByDescending { it.updatedAt },
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (editing == null) "新增承诺（周配额 / 一次性里程碑）" else "编辑承诺",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (editing != null) {
                        TextButton(onClick = ::resetForm) { Text("取消编辑") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = kind == CommitmentKind.WEEKLY_QUOTA,
                        onClick = { kind = CommitmentKind.WEEKLY_QUOTA },
                        label = { Text("周配额") },
                    )
                    FilterChip(
                        selected = kind == CommitmentKind.ONE_OFF_MILESTONE,
                        onClick = {
                            kind = CommitmentKind.ONE_OFF_MILESTONE
                            unit = CommitmentUnit.MINUTES
                        },
                        label = { Text("一次性里程碑") },
                    )
                }
                if (kind == CommitmentKind.WEEKLY_QUOTA) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = unit == CommitmentUnit.MINUTES,
                            onClick = {
                                unit = CommitmentUnit.MINUTES
                                if (targetAmountText == "3") targetAmountText = "120"
                            },
                            label = { Text("按分钟计") },
                        )
                        FilterChip(
                            selected = unit == CommitmentUnit.SESSIONS,
                            onClick = {
                                unit = CommitmentUnit.SESSIONS
                                if (targetAmountText == "120") targetAmountText = "3"
                            },
                            label = { Text("按次数计") },
                        )
                    }
                }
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
                    value = title,
                    onValueChange = { title = it; formError = null },
                    label = { Text("承诺标题（如 每周有氧 / 完成研究报告）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = targetAmountText,
                        onValueChange = { targetAmountText = it; formError = null },
                        label = { Text("目标量（${TodayUiPolicy.unitLabel(unit)}）") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = defaultDurationText,
                        onValueChange = { defaultDurationText = it; formError = null },
                        label = { Text("单次时长（分钟）") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (kind == CommitmentKind.ONE_OFF_MILESTONE) {
                    OutlinedTextField(
                        value = deadlineDateText,
                        onValueChange = { deadlineDateText = it; formError = null },
                        label = { Text("截止日期（可选，YYYY-MM-DD）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text("优先级", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { value ->
                        FilterChip(
                            selected = priority == value,
                            onClick = { priority = value },
                            label = { Text("P$value") },
                        )
                    }
                }
                Text("身体/活动强度", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("rest" to "静休", "light" to "轻量", "moderate" to "中等", "vigorous" to "高强度").forEach { (key, label) ->
                        FilterChip(
                            selected = intensity == key,
                            onClick = { intensity = key },
                            label = { Text(label) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("允许拆分为多段执行", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = splittable, onCheckedChange = { splittable = it })
                }
                if (splittable) {
                    OutlinedTextField(
                        value = minChunkText,
                        onValueChange = { minChunkText = it; formError = null },
                        label = { Text("最小拆分块（分钟，默认 25）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val activeGoals = goals.filter { it.status == "active" }
                if (activeGoals.isNotEmpty()) {
                    Text("关联长期目标（可选）", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = linkedGoalId == null,
                            onClick = { linkedGoalId = null },
                            label = { Text("不关联") },
                        )
                        activeGoals.forEach { goal ->
                            FilterChip(
                                selected = linkedGoalId == goal.id,
                                onClick = { linkedGoalId = goal.id },
                                label = { Text(goal.title) },
                            )
                        }
                    }
                }
                formError?.let {
                    Text(it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        val trimmedTitle = title.trim()
                        val targetAmount = targetAmountText.trim().toIntOrNull()
                        val defaultDur = defaultDurationText.trim().toIntOrNull()
                        val minChunk = minChunkText.trim().toIntOrNull() ?: 25
                        val parsedDeadline: Long? = if (deadlineDateText.isBlank()) {
                            null
                        } else {
                            runCatching {
                                LocalDate.parse(deadlineDateText.trim())
                                    .atTime(23, 59)
                                    .atZone(ZoneId.systemDefault())
                                    .toInstant()
                                    .toEpochMilli()
                            }.getOrElse {
                                formError = "截止日期格式应为 YYYY-MM-DD"
                                return@Button
                            }
                        }
                        when {
                            trimmedTitle.isBlank() -> formError = "请输入承诺标题"
                            targetAmount == null || targetAmount <= 0 -> formError = "目标量须为正整数"
                            defaultDur == null || defaultDur !in 5..480 -> formError = "单次时长须在 5–480 分钟之间"
                            splittable && minChunk !in 10..defaultDur -> formError = "最小拆分块须在 10–$defaultDur 分钟之间"
                            else -> {
                                val now = System.currentTimeMillis()
                                val existing = editing
                                val entity = if (existing != null) {
                                    existing.copy(
                                        goalId = linkedGoalId,
                                        kind = kind,
                                        unit = unit,
                                        targetAmount = targetAmount,
                                        minSessionMinutes = minOf(15, defaultDur),
                                        domain = domain,
                                        title = trimmedTitle,
                                        priority = priority.coerceIn(1, 5),
                                        splittable = splittable,
                                        minChunkMinutes = minChunk,
                                        defaultDurationMinutes = defaultDur,
                                        intensityLevel = intensity,
                                        deadlineAt = parsedDeadline,
                                        version = existing.version + 1,
                                        updatedAt = now,
                                    )
                                } else {
                                    CommitmentEntity(
                                        id = "cmt-${UUID.randomUUID()}",
                                        goalId = linkedGoalId,
                                        kind = kind,
                                        unit = unit,
                                        targetAmount = targetAmount,
                                        minSessionMinutes = minOf(15, defaultDur),
                                        periodKey = currentWeekKey,
                                        timezone = ZoneId.systemDefault().id,
                                        domain = domain,
                                        title = trimmedTitle,
                                        priority = priority.coerceIn(1, 5),
                                        splittable = splittable,
                                        minChunkMinutes = minChunk,
                                        defaultDurationMinutes = defaultDur,
                                        intensityLevel = intensity,
                                        deadlineAt = parsedDeadline,
                                        status = "active",
                                        version = 1,
                                        createdAt = now,
                                        updatedAt = now,
                                    )
                                }
                                onSave(entity)
                                resetForm()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(if (editing == null) "保存承诺" else "保存修改", Modifier.padding(start = 6.dp))
                }
            }
        }

        if (sortedCommitments.isEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                Text(
                    "尚未创建周配额或一次性里程碑。创建后，局部重排引擎会自动结合空闲窗口帮你落位并预警周缺口。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
        } else {
            sortedCommitments.forEach { commitment ->
                val progressText = TodayUiPolicy.commitmentProgressText(
                    commitment = commitment,
                    progress = weekProgress[commitment.id],
                )
                CommitmentItemCard(
                    commitment = commitment,
                    linkedGoalTitle = commitment.goalId?.let { goalTitleById[it] },
                    progressText = progressText.primary,
                    retroactiveText = progressText.retroactive,
                    ratio = progressText.ratio,
                    onEdit = { loadForEdit(commitment) },
                    onTogglePause = {
                        val next = if (commitment.status == "paused") "active" else "paused"
                        onStatusChange(commitment.id, next)
                    },
                    onArchive = { onStatusChange(commitment.id, "archived") },
                    onDelete = { onDelete(commitment.id) },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun CommitmentItemCard(
    commitment: CommitmentEntity,
    linkedGoalTitle: String?,
    progressText: String,
    retroactiveText: String?,
    ratio: Float,
    onEdit: () -> Unit,
    onTogglePause: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    val deadlineLabel = commitment.deadlineAt?.let { millis ->
        val date = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        "截止 ${DateTimeFormatter.ISO_LOCAL_DATE.format(date)}"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(commitment.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    buildString {
                        append(TodayUiPolicy.commitmentKindLabel(commitment.kind))
                        append(" · ${TodayUiPolicy.domainLabel(commitment.domain)}")
                        append(" · P${commitment.priority}")
                        append(" · ${commitment.periodKey}")
                        append(" · ${TodayUiPolicy.commitmentStatusLabel(commitment.status)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, contentDescription = "编辑承诺 ${commitment.title}")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "删除承诺 ${commitment.title}")
            }
        }
        if (linkedGoalTitle != null || deadlineLabel != null) {
            Text(
                listOfNotNull(linkedGoalTitle?.let { "关联目标：$it" }, deadlineLabel).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = { ratio },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(progressText, style = MaterialTheme.typography.bodySmall)
        retroactiveText?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (commitment.status != "archived") {
                OutlinedButton(onClick = onTogglePause) {
                    Text(if (commitment.status == "paused") "恢复活跃" else "暂停")
                }
                TextButton(onClick = onArchive) { Text("归档") }
            } else {
                OutlinedButton(onClick = onTogglePause) { Text("重新启用") }
            }
        }
    }
}

@Composable
private fun LongTermGoalsSectionContent(
    goals: List<LifeGoalEntity>,
    onSave: (LifeGoalEntity) -> Unit,
    onStatusChange: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var editing by remember { mutableStateOf<LifeGoalEntity?>(null) }
    var domain by rememberSaveable { mutableStateOf("health") }
    var title by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf("") }
    var priority by rememberSaveable { mutableIntStateOf(3) }

    fun resetForm() {
        editing = null
        domain = "health"
        title = ""
        target = ""
        priority = 3
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (editing == null) "新增长期目标（6 领域）" else "编辑长期目标",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (editing != null) {
                        TextButton(onClick = ::resetForm) { Text("取消编辑") }
                    }
                }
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
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("目标名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = target,
                    onValueChange = { target = it },
                    label = { Text("可衡量的结果（可选）") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("优先级", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { value ->
                        FilterChip(
                            selected = priority == value,
                            onClick = { priority = value },
                            label = { Text("P$value") },
                        )
                    }
                }
                Button(
                    onClick = {
                        val existing = editing
                        val goal = if (existing != null) {
                            existing.copy(
                                domain = domain,
                                title = title.trim(),
                                target = target.trim(),
                                priority = priority.coerceIn(1, 5),
                            )
                        } else {
                            LifeGoalEntity(
                                id = UUID.randomUUID().toString(),
                                domain = domain,
                                title = title.trim(),
                                target = target.trim(),
                                priority = priority.coerceIn(1, 5),
                                status = "active",
                            )
                        }
                        onSave(goal)
                        resetForm()
                    },
                    enabled = title.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(if (editing == null) "添加目标" else "保存目标修改", Modifier.padding(start = 8.dp))
                }
            }
        }

        if (goals.isEmpty()) {
            Text("尚未添加长期目标。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            goals.forEach { goal ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(goal.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${TodayUiPolicy.domainLabel(goal.domain)} · P${goal.priority} · ${TodayUiPolicy.goalStatusLabel(goal.status)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = {
                                editing = goal
                                domain = goal.domain
                                title = goal.title
                                target = goal.target
                                priority = goal.priority
                            },
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "编辑目标 ${goal.title}")
                        }
                        IconButton(onClick = { onDelete(goal.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除目标 ${goal.title}")
                        }
                    }
                    if (goal.target.isNotBlank()) {
                        Text(goal.target, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (goal.status != "archived") {
                            OutlinedButton(
                                onClick = {
                                    onStatusChange(goal.id, if (goal.status == "paused") "active" else "paused")
                                },
                            ) {
                                Text(if (goal.status == "paused") "恢复活跃" else "暂停")
                            }
                            TextButton(onClick = { onStatusChange(goal.id, "archived") }) { Text("归档") }
                        } else {
                            OutlinedButton(onClick = { onStatusChange(goal.id, "active") }) { Text("重新启用") }
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun RoutineBusySectionContent(
    templates: List<RoutineBusyTemplateEntity>,
    onSave: (RoutineBusyTemplateEntity) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
) {
    var editing by remember { mutableStateOf<RoutineBusyTemplateEntity?>(null) }
    var mask by rememberSaveable { mutableIntStateOf(TodayUiPolicy.WEEKDAYS_MASK) }
    var startText by rememberSaveable { mutableStateOf("09:00") }
    var endText by rememberSaveable { mutableStateOf("18:00") }
    var label by rememberSaveable { mutableStateOf("上班") }
    var formError by remember { mutableStateOf<String?>(null) }

    fun resetForm() {
        editing = null
        mask = TodayUiPolicy.WEEKDAYS_MASK
        startText = "09:00"
        endText = "18:00"
        label = "上班"
        formError = null
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (editing == null) "新增固定作息忙时模板" else "编辑固定作息忙时",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (editing != null) {
                        TextButton(onClick = ::resetForm) { Text("取消编辑") }
                    }
                }
                Text(
                    "即使不维护系统日历，配置固定上班/上课/午休忙时后，排程引擎也能准确避开这些时段。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = mask == TodayUiPolicy.WEEKDAYS_MASK,
                        onClick = { mask = TodayUiPolicy.WEEKDAYS_MASK; formError = null },
                        label = { Text("工作日") },
                    )
                    FilterChip(
                        selected = mask == TodayUiPolicy.ALL_DAYS_MASK,
                        onClick = { mask = TodayUiPolicy.ALL_DAYS_MASK; formError = null },
                        label = { Text("每天") },
                    )
                    FilterChip(
                        selected = mask == TodayUiPolicy.WEEKEND_MASK,
                        onClick = { mask = TodayUiPolicy.WEEKEND_MASK; formError = null },
                        label = { Text("周末") },
                    )
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TodayUiPolicy.weekdayLabels().forEachIndexed { idx, dayLabel ->
                        FilterChip(
                            selected = TodayUiPolicy.isDaySelected(mask, idx),
                            onClick = { mask = TodayUiPolicy.toggleDay(mask, idx); formError = null },
                            label = { Text(dayLabel) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startText,
                        onValueChange = { startText = it; formError = null },
                        label = { Text("开始 HH:mm") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = endText,
                        onValueChange = { endText = it; formError = null },
                        label = { Text("结束 HH:mm") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(TodayUiPolicy.MAX_BUSY_LABEL_LENGTH); formError = null },
                    label = { Text("标签（如 上班 / 午休 / 通勤）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                formError?.let {
                    Text(it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        val parsedStart = TodayUiPolicy.parseHhMm(startText)
                        val parsedEnd = TodayUiPolicy.parseHhMm(endText)
                        if (parsedStart == null || parsedEnd == null) {
                            formError = "起止时间格式应为 HH:mm"
                            return@Button
                        }
                        when (val validation = TodayUiPolicy.validateRoutineTemplate(mask, parsedStart, parsedEnd, label)) {
                            is BusyRangeValidation.Invalid -> formError = validation.message
                            is BusyRangeValidation.Valid -> {
                                val now = System.currentTimeMillis()
                                val existing = editing
                                val template = if (existing != null) {
                                    existing.copy(
                                        dayOfWeekMask = mask and TodayUiPolicy.ALL_DAYS_MASK,
                                        startMin = validation.startMin,
                                        endMin = validation.endMin,
                                        label = validation.label,
                                        updatedAt = now,
                                    )
                                } else {
                                    RoutineBusyTemplateEntity(
                                        id = "rbt-${UUID.randomUUID()}",
                                        dayOfWeekMask = mask and TodayUiPolicy.ALL_DAYS_MASK,
                                        startMin = validation.startMin,
                                        endMin = validation.endMin,
                                        label = validation.label,
                                        enabled = true,
                                        createdAt = now,
                                        updatedAt = now,
                                    )
                                }
                                onSave(template)
                                resetForm()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(if (editing == null) "保存作息忙时" else "保存模板修改", Modifier.padding(start = 6.dp))
                }
            }
        }

        if (templates.isEmpty()) {
            Text("尚未配置固定作息忙时模板。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            templates.forEach { template ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(template.label, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${TodayUiPolicy.formatDayMask(template.dayOfWeekMask)} · ${TodayUiPolicy.formatMinuteRange(template.startMin, template.endMin)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = template.enabled,
                        onCheckedChange = { onToggle(template.id, it) },
                    )
                    IconButton(
                        onClick = {
                            editing = template
                            mask = template.dayOfWeekMask
                            startText = TodayUiPolicy.formatMinuteOfDay(template.startMin)
                            endText = TodayUiPolicy.formatMinuteOfDay(template.endMin)
                            label = template.label
                            formError = null
                        },
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = "编辑模板 ${template.label}")
                    }
                    IconButton(onClick = { onDelete(template.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "删除模板 ${template.label}")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
