package com.project011.lifehealthplanner.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.project011.lifehealthplanner.data.local.HealthRecordV2Entity
import com.project011.lifehealthplanner.data.toDomain
import com.project011.lifehealthplanner.domain.MedicationSafety
import com.project011.lifehealthplanner.domain.health.DailyTrendPoint
import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthNormalizationPolicy
import com.project011.lifehealthplanner.domain.health.HealthVerificationState
import com.project011.lifehealthplanner.domain.health.StepIntervalTracker
import com.project011.lifehealthplanner.ui.AppUiState
import com.project011.lifehealthplanner.ui.AppViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun HealthScreen(state: AppUiState, viewModel: AppViewModel, padding: PaddingValues) {
    val zone = ZoneId.systemDefault()
    val today = remember { LocalDate.now(zone) }
    val context = LocalContext.current

    // Top 5-second quick-entry state (Sleep + Steps ONLY by V2.1-Locked Decision #3)
    var quickDateOffset by rememberSaveable { mutableIntStateOf(0) } // 0 = today, -1 = yesterday backfill
    var quickSleep by rememberSaveable { mutableStateOf("") }
    var quickSteps by rememberSaveable { mutableStateOf("") }

    // Trend toggle (7d / 30d; sleep / steps)
    var trendDays by rememberSaveable { mutableIntStateOf(7) }
    var trendKind by rememberSaveable { mutableStateOf(HealthMetricKind.SLEEP) }

    // Collapsible "more health metrics & medications" (F10 + Decision #3)
    var showMoreSection by rememberSaveable { mutableStateOf(false) }
    var showDetailHistory by rememberSaveable { mutableStateOf(false) }
    var editingRecord by remember { mutableStateOf<HealthRecordV2Entity?>(null) }

    // Advanced single-metric entry inside collapsible section
    var extraKind by rememberSaveable { mutableStateOf(HealthMetricKind.WEIGHT) }
    var extraValue by rememberSaveable { mutableStateOf("") }
    var extraSecondValue by rememberSaveable { mutableStateOf("") } // diastolic BP
    var extraUnit by rememberSaveable { mutableStateOf("kg") }
    var extraContext by rememberSaveable { mutableStateOf(HealthMeasurementContext.UNSPECIFIED) }
    var extraDateOffset by rememberSaveable { mutableIntStateOf(0) }

    // Medication inputs inside collapsible section
    var medicationName by rememberSaveable { mutableStateOf("") }
    var ingredient by rememberSaveable { mutableStateOf("") }
    var dose by rememberSaveable { mutableStateOf("") }
    var schedule by rememberSaveable { mutableStateOf("") }

    val healthPermissionContract = remember { viewModel.healthPermissionContract() }
    val permissionsLauncher = rememberLauncherForActivityResult(healthPermissionContract) {
        viewModel.syncHealthConnect()
    }
    val deviceStepPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onDeviceStepPermissionResult(granted)
    }

    val v2Domain = remember(state.healthRecordsV2) { state.healthRecordsV2.map { it.toDomain() } }
    val latestSummaries = remember(v2Domain, today) {
        HealthNormalizationPolicy.resolveLatestSummaries(v2Domain, today.toString())
    }
    val pendingReviewRecords = remember(state.healthRecordsV2) {
        state.healthRecordsV2.filter {
            it.verificationState == HealthVerificationState.PENDING_UNIT ||
                it.verificationState == HealthVerificationState.SUSPECT_OUTLIER
        }
    }
    val recentAdvisories = remember(v2Domain) {
        HealthNormalizationPolicy.collectRecentAdvisories(v2Domain)
    }
    val trendPoints = remember(v2Domain, trendKind, trendDays, today) {
        HealthNormalizationPolicy.buildDailyTrend(
            records = v2Domain,
            kind = trendKind,
            endDate = today,
            days = trendDays,
        )
    }
    val todayAnchorOutcome = remember(state.stepAnchors, today) {
        state.stepAnchors
            .firstOrNull { it.logicalDate == today.toString() }
            ?.toDomain()
            ?.let { StepIntervalTracker.summarizeAnchor(it, today, zone) }
    }
    val allergies = remember(state.profile?.allergiesJson) {
        runCatching {
            @Suppress("UNCHECKED_CAST")
            Gson().fromJson(state.profile?.allergiesJson ?: "[]", List::class.java) as List<String>
        }.getOrDefault(emptyList())
    }
    val medicationWarnings = remember(state.medications, allergies) {
        MedicationSafety.warnings(state.medications, allergies)
    }
    val healthConnectStatus = viewModel.healthConnectUiStatus()
    val hasAnyHealthData = latestSummaries.isNotEmpty() || todayAnchorOutcome != null || state.healthRecordsV2.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("健康档案", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "核心只盯「睡眠 + 步数」，有则赋能、无则不扰",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (healthConnectStatus.isAvailable) {
                OutlinedButton(onClick = { permissionsLauncher.launch(viewModel.healthPermissions()) }) {
                    Icon(Icons.Default.Sync, contentDescription = null)
                    Text("同步", Modifier.padding(start = 4.dp))
                }
            }
        }

        // 1. Primary 5-second Quick Entry Card (Sleep + Steps ONLY)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("5 秒核心快录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = quickDateOffset == 0,
                            onClick = { quickDateOffset = 0 },
                            label = { Text("今日") },
                        )
                        FilterChip(
                            selected = quickDateOffset == -1,
                            onClick = { quickDateOffset = -1 },
                            label = { Text("昨日补录") },
                        )
                    }
                }
                val targetQuickDate = today.plusDays(quickDateOffset.toLong())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = quickSleep,
                        onValueChange = { quickSleep = sanitizeDecimal(it) },
                        label = { Text("昨晚睡眠 (小时)") },
                        placeholder = { Text("如 7.5") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = quickSteps,
                        onValueChange = { quickSteps = it.filter(Char::isDigit) },
                        label = { Text(if (quickDateOffset == 0) "今日步数" else "昨日步数") },
                        placeholder = { Text("如 8200") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            viewModel.saveQuickSleepAndSteps(targetQuickDate, quickSleep, quickSteps)
                            quickSleep = ""
                            quickSteps = ""
                        },
                        enabled = quickSleep.toDoubleOrNull() != null || quickSteps.toDoubleOrNull() != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null)
                        Text("保存（$targetQuickDate）", Modifier.padding(start = 6.dp))
                    }
                    if (healthConnectStatus.onDeviceStepCountingAvailable) {
                        OutlinedButton(
                            onClick = {
                                if (healthConnectStatus.onDeviceStepPermissionGranted) {
                                    viewModel.readOnDeviceSteps()
                                } else {
                                    deviceStepPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                                }
                            },
                        ) {
                            Icon(Icons.AutoMirrored.Filled.DirectionsWalk, contentDescription = null)
                            Text("本机计步", Modifier.padding(start = 4.dp))
                        }
                    }
                }
                Text(
                    "昨日补录仅归属昨日且只覆盖所填项，绝不污染今日或清空昨日其他字段。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Pending unit / suspect outlier review cards (never guess units, never block recording)
        if (pendingReviewRecords.isNotEmpty()) {
            PendingVerificationCard(
                records = pendingReviewRecords,
                onConfirmUnit = viewModel::confirmHealthRecordV2Unit,
                onConfirmOutlier = viewModel::confirmHealthRecordV2Outlier,
                onDelete = viewModel::deleteHealthRecordV2,
            )
        }

        // Context-aware non-blocking advisories (e.g. exercise HR 180 bpm note)
        recentAdvisories.forEach { advisory ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    text = advisory,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                )
            }
        }

        // Honest StepIntervalTracker status (T9)
        val stepSummary = state.latestStepSummary ?: todayAnchorOutcome?.honestSummary
        if (stepSummary != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stepSummary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        todayAnchorOutcome?.disclosureNote
                            ?: "本机计步基于 BOOT_COUNT 区间追踪，覆盖不足绝不当作 0 步，也不触发运动不足加量。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // F10 Zero-Anxiety Folding when empty vs Core Overview + Canvas Trend Chart
        if (!hasAnyHealthData) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    text = "当前暂无健康记录。没空录入也没关系——系统会自动优雅回退为仅参考你的晚间精力与恢复模式，不会挂满屏警告。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                )
            }
        } else {
            // Core 2-metric summary pills (Sleep + Steps)
            val sleepSummary = latestSummaries.firstOrNull { it.kind == HealthMetricKind.SLEEP }
            val stepsSummary = latestSummaries.firstOrNull { it.kind == HealthMetricKind.STEPS }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricSummaryTile(
                    title = "最近睡眠",
                    valueText = sleepSummary?.let { "${"%.1f".format(it.canonicalValue)} h" } ?: "未记录",
                    subText = sleepSummary?.let { "${it.logicalDate} · ${it.coverageBadge}" } ?: "按醒来日归属",
                    modifier = Modifier.weight(1f),
                )
                MetricSummaryTile(
                    title = "今日步数",
                    valueText = stepsSummary?.let { "${it.canonicalValue.toInt()} 步" } ?: "未记录",
                    subText = stepsSummary?.let { it.coverageBadge } ?: "手环日报或聚合优先",
                    modifier = Modifier.weight(1f),
                )
            }

            // Native Compose Canvas 7 / 30-day Trend Chart (zero third-party chart dependency)
            HealthTrendCard(
                kind = trendKind,
                days = trendDays,
                points = trendPoints,
                targetSleepHours = state.profile?.sleepHours ?: 8.0,
                onSelectKind = { trendKind = it },
                onSelectDays = { trendDays = it },
            )
        }

        // 2. Collapsible "更多健康指标与用药记录" (Weight / HR / RHR / Glucose / BP / SpO2 / Meds / History)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("更多健康指标、明细与用药", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "体重、静息/运动心率、血糖（mmol/L 与 mg/dL）、血压、血氧、用药核对",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { showMoreSection = !showMoreSection }) {
                        Icon(
                            imageVector = if (showMoreSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showMoreSection) "折叠" else "展开",
                        )
                    }
                }

                if (showMoreSection) {
                    HorizontalDivider()
                    // Health Connect status & management (quietly tucked inside expandable area)
                    Text(
                        healthConnectStatus.statusMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (healthConnectStatus.isAvailable) {
                            OutlinedButton(onClick = viewModel::openHealthConnectManagement) {
                                Text("管理 Health Connect")
                            }
                        } else if (healthConnectStatus.needsUpdate) {
                            OutlinedButton(onClick = { openHealthConnectStore(context) }) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null)
                                Text("更新 Health Connect", Modifier.padding(start = 4.dp))
                            }
                        }
                    }

                    HorizontalDivider()
                    Text("按单位与上下文录入", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EXTRA_HEALTH_KINDS.forEach { (k, label) ->
                            FilterChip(
                                selected = extraKind == k,
                                onClick = {
                                    extraKind = k
                                    extraUnit = defaultUnitOptionsFor(k).first()
                                    extraContext = if (k == HealthMetricKind.RESTING_HEART_RATE) {
                                        HealthMeasurementContext.RESTING
                                    } else {
                                        HealthMeasurementContext.UNSPECIFIED
                                    }
                                },
                                label = { Text(label) },
                            )
                        }
                    }

                    // Date attribution toggle (Today / Yesterday backfill T10)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = extraDateOffset == 0,
                            onClick = { extraDateOffset = 0 },
                            label = { Text("归属今日") },
                        )
                        FilterChip(
                            selected = extraDateOffset == -1,
                            onClick = { extraDateOffset = -1 },
                            label = { Text("补录昨日") },
                        )
                    }

                    // Explicit unit selector (never guess mmol/L vs mg/dL or kg vs 斤)
                    val unitOptions = defaultUnitOptionsFor(extraKind)
                    if (unitOptions.size > 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("单位：", style = MaterialTheme.typography.labelMedium)
                            unitOptions.forEach { u ->
                                FilterChip(
                                    selected = extraUnit == u,
                                    onClick = { extraUnit = u },
                                    label = { Text(u) },
                                )
                            }
                        }
                    }

                    // Context selector (crucial for X2 exercise vs resting HR and fasting vs postprandial glucose)
                    val contextOptions = contextOptionsFor(extraKind)
                    if (contextOptions.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("场景：", style = MaterialTheme.typography.labelMedium)
                            contextOptions.forEach { ctx ->
                                FilterChip(
                                    selected = extraContext == ctx,
                                    onClick = { extraContext = ctx },
                                    label = { Text(HealthMeasurementContext.displayLabel(ctx)) },
                                )
                            }
                        }
                    }

                    val targetExtraDate = today.plusDays(extraDateOffset.toLong())
                    if (extraKind == BP_PAIR_KEY) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = extraValue,
                                onValueChange = { extraValue = sanitizeDecimal(it) },
                                label = { Text("收缩压 (mmHg)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = extraSecondValue,
                                onValueChange = { extraSecondValue = sanitizeDecimal(it) },
                                label = { Text("舒张压 (mmHg)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Button(
                            onClick = {
                                viewModel.saveBloodPressurePair(
                                    systolicText = extraValue,
                                    diastolicText = extraSecondValue,
                                    logicalDate = targetExtraDate,
                                    measurementContext = extraContext,
                                )
                                extraValue = ""
                                extraSecondValue = ""
                            },
                            enabled = extraValue.toDoubleOrNull() != null && extraSecondValue.toDoubleOrNull() != null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Text("成组保存血压（$targetExtraDate）", Modifier.padding(start = 6.dp))
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = extraValue,
                                onValueChange = { extraValue = sanitizeDecimal(it) },
                                label = { Text("${HealthMetricKind.displayLabel(extraKind)} ($extraUnit)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    viewModel.saveHealthRecordV2(
                                        kind = extraKind,
                                        rawValueText = extraValue,
                                        rawUnit = extraUnit,
                                        measurementContext = extraContext,
                                        granularity = HealthGranularity.INSTANT,
                                        logicalDate = targetExtraDate,
                                    )
                                    extraValue = ""
                                },
                                enabled = extraValue.toDoubleOrNull() != null,
                                modifier = Modifier.padding(top = 6.dp),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "保存指标")
                            }
                        }
                    }

                    // Latest summary of other metrics
                    val otherSummaries = latestSummaries.filter {
                        it.kind != HealthMetricKind.SLEEP && it.kind != HealthMetricKind.STEPS
                    }
                    if (otherSummaries.isNotEmpty()) {
                        HorizontalDivider()
                        Text("其他指标最新汇总", style = MaterialTheme.typography.titleSmall)
                        otherSummaries.forEach { s ->
                            Text(
                                "${HealthMetricKind.displayLabel(s.kind)} · ${"%.1f".format(s.canonicalValue)} ${s.canonicalUnit} · ${s.logicalDate}（${s.coverageBadge}）",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    // Full editable/deletable detail list
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("健康明细记录（${state.healthRecordsV2.size} 条）", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { showDetailHistory = !showDetailHistory }) {
                            Text(if (showDetailHistory) "收起明细" else "查看 / 编辑")
                        }
                    }
                    if (showDetailHistory) {
                        state.healthRecordsV2.take(30).forEach { record ->
                            HealthRecordV2Row(
                                record = record,
                                onEdit = { editingRecord = record },
                                onDelete = { viewModel.deleteHealthRecordV2(record.id) },
                            )
                        }
                    }

                    // Medications section (explicit manual form only; zero AI medication proposals)
                    HorizontalDivider()
                    Text("用药记录与核对提醒", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = medicationName,
                        onValueChange = { medicationName = it },
                        label = { Text("药物名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = ingredient,
                            onValueChange = { ingredient = it },
                            label = { Text("有效成分") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = dose,
                            onValueChange = { dose = it },
                            label = { Text("记录剂量") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedTextField(
                        value = schedule,
                        onValueChange = { schedule = it },
                        label = { Text("服用安排") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            viewModel.addMedication(medicationName, ingredient, dose, schedule)
                            medicationName = ""
                            ingredient = ""
                            dose = ""
                            schedule = ""
                        },
                        enabled = medicationName.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("保存用药记录", Modifier.padding(start = 6.dp))
                    }
                    state.medications.forEach { med ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${med.name} · ${med.activeIngredient.ifBlank { "未标成分" }} · ${med.dose} ${med.schedule}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { viewModel.deleteMedication(med.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除用药")
                            }
                        }
                    }
                    medicationWarnings.forEach { warning ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                warning,
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }

    editingRecord?.let { rec ->
        EditHealthRecordV2Dialog(
            record = rec,
            onDismiss = { editingRecord = null },
            onSave = { rawVal, rawUnit, ctx, date ->
                viewModel.updateHealthRecordV2(rec.id, rawVal, rawUnit, ctx, date)
                editingRecord = null
            },
        )
    }
}

@Composable
private fun MetricSummaryTile(
    title: String,
    valueText: String,
    subText: String,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(valueText, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(subText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HealthTrendCard(
    kind: String,
    days: Int,
    points: List<DailyTrendPoint>,
    targetSleepHours: Double,
    onSelectKind: (String) -> Unit,
    onSelectDays: (Int) -> Unit,
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val barColor = MaterialTheme.colorScheme.secondary
    val guideColor = MaterialTheme.colorScheme.outlineVariant

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = kind == HealthMetricKind.SLEEP,
                        onClick = { onSelectKind(HealthMetricKind.SLEEP) },
                        label = { Text("睡眠趋势") },
                    )
                    FilterChip(
                        selected = kind == HealthMetricKind.STEPS,
                        onClick = { onSelectKind(HealthMetricKind.STEPS) },
                        label = { Text("步数趋势") },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = days == 7,
                        onClick = { onSelectDays(7) },
                        label = { Text("7天") },
                    )
                    FilterChip(
                        selected = days == 30,
                        onClick = { onSelectDays(30) },
                        label = { Text("30天") },
                    )
                }
            }

            if (points.isEmpty()) {
                Text(
                    "近 $days 天暂无已确认的${HealthMetricKind.displayLabel(kind)}记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val avg = points.map { it.value }.average()
                val unit = HealthMetricKind.canonicalUnit(kind)
                Text(
                    text = "近 $days 天已记录 ${points.size} 天 · 均值 ${if (kind == HealthMetricKind.STEPS) "${avg.toInt()}" else "%.1f".format(avg)} $unit",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .padding(vertical = 4.dp),
                ) {
                    val w = size.width
                    val h = size.height
                    val padX = 12f
                    val padY = 14f
                    val plotW = (w - 2 * padX).coerceAtLeast(1f)
                    val plotH = (h - 2 * padY).coerceAtLeast(1f)
                    val maxVal = if (kind == HealthMetricKind.SLEEP) {
                        maxOf(10.0, targetSleepHours + 1.0, points.maxOf { it.value })
                    } else {
                        maxOf(8000.0, points.maxOf { it.value } * 1.1)
                    }

                    // Horizontal baseline & mid guide
                    drawLine(guideColor, Offset(padX, h - padY), Offset(w - padX, h - padY), strokeWidth = 2f)
                    if (kind == HealthMetricKind.SLEEP) {
                        val targetY = padY + plotH * (1f - (targetSleepHours / maxVal).toFloat().coerceIn(0f, 1f))
                        drawLine(guideColor, Offset(padX, targetY), Offset(w - padX, targetY), strokeWidth = 2f)
                        val path = Path()
                        points.forEachIndexed { idx, p ->
                            val x = if (points.size == 1) padX + plotW / 2f else padX + plotW * (idx.toFloat() / (points.size - 1))
                            val y = padY + plotH * (1f - (p.value / maxVal).toFloat().coerceIn(0f, 1f))
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        if (points.size >= 2) {
                            drawPath(path, color = lineColor, style = Stroke(width = 5f, cap = StrokeCap.Round))
                        }
                        points.forEachIndexed { idx, p ->
                            val x = if (points.size == 1) padX + plotW / 2f else padX + plotW * (idx.toFloat() / (points.size - 1))
                            val y = padY + plotH * (1f - (p.value / maxVal).toFloat().coerceIn(0f, 1f))
                            drawCircle(color = lineColor, radius = 6f, center = Offset(x, y))
                        }
                    } else {
                        val slotW = plotW / points.size.coerceAtLeast(1)
                        val barW = (slotW * 0.62f).coerceIn(6f, 36f)
                        points.forEachIndexed { idx, p ->
                            val ratio = (p.value / maxVal).toFloat().coerceIn(0f, 1f)
                            val barH = (plotH * ratio).coerceAtLeast(4f)
                            val left = padX + idx * slotW + (slotW - barW) / 2f
                            val top = padY + (plotH - barH)
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(left, top),
                                size = Size(barW, barH),
                                cornerRadius = CornerRadius(6f, 6f),
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(points.first().logicalDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (points.size > 1) {
                        Text(points.last().logicalDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingVerificationCard(
    records: List<HealthRecordV2Entity>,
    onConfirmUnit: (String, String) -> Unit,
    onConfirmOutlier: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "待确认健康记录（${records.size} 条，确认前不触发风险阻断）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                fontWeight = FontWeight.SemiBold,
            )
            records.take(5).forEach { rec ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val stateLabel = if (rec.verificationState == HealthVerificationState.PENDING_UNIT) "缺少单位" else "疑似误录"
                    Text(
                        "${HealthMetricKind.displayLabel(rec.kind)} · ${rec.rawValue} ${rec.rawUnit.ifBlank { "(未填单位)" }} · ${rec.logicalDate} [$stateLabel]",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (rec.verificationState == HealthVerificationState.PENDING_UNIT) {
                            defaultUnitOptionsFor(rec.kind).forEach { u ->
                                AssistChip(onClick = { onConfirmUnit(rec.id, u) }, label = { Text("确认为 $u") })
                            }
                        } else {
                            AssistChip(onClick = { onConfirmOutlier(rec.id) }, label = { Text("确认真实") })
                        }
                        AssistChip(onClick = { onDelete(rec.id) }, label = { Text("删除") })
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthRecordV2Row(
    record: HealthRecordV2Entity,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val obsTime = remember(record.observedEndAt) {
        Instant.ofEpochMilli(record.observedEndAt)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm"))
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val canonicalText = record.canonicalValue?.let { " → ${"%.1f".format(it)} ${record.canonicalUnit}" } ?: "（待确认单位）"
            Text(
                "${HealthMetricKind.displayLabel(record.kind)} ${record.rawValue} ${record.rawUnit}$canonicalText",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "${record.logicalDate} $obsTime · ${HealthMeasurementContext.displayLabel(record.measurementContext)} · ${record.source}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = "编辑") }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "删除") }
    }
}

@Composable
private fun EditHealthRecordV2Dialog(
    record: HealthRecordV2Entity,
    onDismiss: () -> Unit,
    onSave: (String, String, String, LocalDate) -> Unit,
) {
    var valText by remember(record.id) { mutableStateOf(record.rawValue.toString()) }
    var unit by remember(record.id) { mutableStateOf(record.rawUnit.ifBlank { defaultUnitOptionsFor(record.kind).first() }) }
    var ctx by remember(record.id) { mutableStateOf(record.measurementContext) }
    var dateText by remember(record.id) { mutableStateOf(record.logicalDate) }
    val parsedDate = remember(dateText) { runCatching { LocalDate.parse(dateText.trim()) }.getOrNull() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑${HealthMetricKind.displayLabel(record.kind)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = valText,
                    onValueChange = { valText = sanitizeDecimal(it) },
                    label = { Text("数值") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    defaultUnitOptionsFor(record.kind).forEach { u ->
                        FilterChip(selected = unit == u, onClick = { unit = u }, label = { Text(u) })
                    }
                }
                val ctxList = contextOptionsFor(record.kind)
                if (ctxList.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ctxList.forEach { c ->
                            FilterChip(
                                selected = ctx == c,
                                onClick = { ctx = c },
                                label = { Text(HealthMeasurementContext.displayLabel(c)) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = dateText,
                    onValueChange = { dateText = it },
                    label = { Text("归属日期 (YYYY-MM-DD)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { parsedDate?.let { onSave(valText, unit, ctx, it) } },
                enabled = valText.toDoubleOrNull() != null && parsedDate != null,
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private const val BP_PAIR_KEY = "blood_pressure_pair"

private val EXTRA_HEALTH_KINDS = listOf(
    HealthMetricKind.WEIGHT to "体重",
    HealthMetricKind.RESTING_HEART_RATE to "静息心率",
    HealthMetricKind.HEART_RATE to "瞬时/运动心率",
    HealthMetricKind.BLOOD_GLUCOSE to "血糖",
    BP_PAIR_KEY to "血压",
    HealthMetricKind.SPO2 to "血氧",
)

private fun defaultUnitOptionsFor(kind: String): List<String> = when (kind) {
    HealthMetricKind.BLOOD_GLUCOSE -> listOf("mmol/L", "mg/dL")
    HealthMetricKind.WEIGHT -> listOf("kg", "斤")
    HealthMetricKind.SLEEP -> listOf("h", "min")
    HealthMetricKind.STEPS -> listOf("步")
    HealthMetricKind.HEART_RATE, HealthMetricKind.RESTING_HEART_RATE -> listOf("bpm")
    BP_PAIR_KEY, HealthMetricKind.BP_SYSTOLIC, HealthMetricKind.BP_DIASTOLIC -> listOf("mmHg")
    HealthMetricKind.SPO2 -> listOf("%")
    else -> listOf("")
}

private fun contextOptionsFor(kind: String): List<String> = when (kind) {
    HealthMetricKind.HEART_RATE -> listOf(
        HealthMeasurementContext.EXERCISE,
        HealthMeasurementContext.RESTING,
        HealthMeasurementContext.UNSPECIFIED,
    )
    HealthMetricKind.BLOOD_GLUCOSE -> listOf(
        HealthMeasurementContext.FASTING,
        HealthMeasurementContext.POSTPRANDIAL,
        HealthMeasurementContext.UNSPECIFIED,
    )
    BP_PAIR_KEY, HealthMetricKind.BP_SYSTOLIC, HealthMetricKind.BP_DIASTOLIC -> listOf(
        HealthMeasurementContext.RESTING,
        HealthMeasurementContext.UNSPECIFIED,
    )
    else -> emptyList()
}

private fun sanitizeDecimal(value: String): String {
    val filtered = value.filter { it.isDigit() || it == '.' }
    val dotIndex = filtered.indexOf('.')
    if (dotIndex < 0) return filtered
    return filtered.take(dotIndex + 1) + filtered.drop(dotIndex + 1).replace(".", "")
}

private fun openHealthConnectStore(context: Context) {
    val packageName = "com.google.android.apps.healthdata"
    val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val webIntent = Intent(
        Intent.ACTION_VIEW,
        Uri.parse("https://play.google.com/store/apps/details?id=$packageName"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(marketIntent) }
        .recoverCatching { context.startActivity(webIntent) }
}
