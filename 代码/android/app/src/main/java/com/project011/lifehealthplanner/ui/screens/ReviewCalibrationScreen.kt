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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.project011.lifehealthplanner.domain.calibration.AnomalyPeriodPrompt
import com.project011.lifehealthplanner.domain.calibration.CalibrationMaturity
import com.project011.lifehealthplanner.domain.calibration.CalibrationStatType
import com.project011.lifehealthplanner.domain.calibration.DailyEnergyLevel
import com.project011.lifehealthplanner.domain.calibration.DailyRegimeTag
import com.project011.lifehealthplanner.ui.AppUiState
import com.project011.lifehealthplanner.ui.AppViewModel
import com.project011.lifehealthplanner.ui.TodayUiPolicy
import java.time.LocalDate
import kotlin.math.roundToInt

private enum class CalibrationSubTab(val label: String) {
    INSIGHTS("本地校准与复盘"),
    LEGACY_PLAN("周计划草稿"),
    LEGACY_AI("旧版电脑中转"),
}

@Composable
fun ReviewCalibrationScreen(
    state: AppUiState,
    viewModel: AppViewModel,
    padding: PaddingValues,
) {
    var subTab by rememberSaveable { mutableStateOf(CalibrationSubTab.INSIGHTS) }

    LaunchedEffect(Unit) {
        viewModel.refreshCalibration()
    }

    Column(modifier = Modifier.fillMaxSize().padding(padding)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CalibrationSubTab.entries.forEach { tab ->
                FilterChip(
                    selected = subTab == tab,
                    onClick = { subTab = tab },
                    label = { Text(tab.label) },
                )
            }
        }

        when (subTab) {
            CalibrationSubTab.INSIGHTS -> CalibrationInsightsContent(state = state, viewModel = viewModel)
            CalibrationSubTab.LEGACY_PLAN -> PlanScreen(state = state, viewModel = viewModel, padding = PaddingValues(0.dp))
            CalibrationSubTab.LEGACY_AI -> AiScreen(
                state = state,
                onSend = viewModel::sendChat,
                onRefresh = viewModel::refreshCompanionStatus,
                padding = PaddingValues(0.dp),
            )
        }
    }
}

@Composable
private fun CalibrationInsightsContent(
    state: AppUiState,
    viewModel: AppViewModel,
) {
    val today = remember { LocalDate.now() }
    val todayReview = remember(state.dailyReviews, today) {
        state.dailyReviews.firstOrNull { it.logicalDate == today.toString() }
    }
    val report = state.calibrationReport

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("本地统计校准", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "纯本机经验贝叶斯 · 45天半衰期 · 分层去混淆 · 零云端外发",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = viewModel::refreshCalibration) {
                    Icon(Icons.Default.Refresh, contentDescription = "重算校准")
                }
            }
        }

        // F5 automatic anomaly period detection card
        val anomaly = report?.anomalyPeriodPrompt
        if (anomaly != null && !state.anomalyPromptDismissed) {
            item(key = "anomaly-prompt") {
                AnomalyPeriodCard(
                    prompt = anomaly,
                    onIsolate = { tag -> viewModel.markAnomalyPeriod(anomaly.startDate, anomaly.endDate, tag) },
                    onDismiss = viewModel::dismissAnomalyPrompt,
                )
            }
        }

        // Evening 30-second micro-review card (energy nullable + regime tag + rest-day mode)
        item(key = "evening-micro-review") {
            EveningMicroReviewCard(
                logicalDate = today,
                initialEnergy = todayReview?.overallEnergy,
                initialRegimeTag = todayReview?.regimeTag ?: DailyRegimeTag.NORMAL,
                initialNote = todayReview?.note.orEmpty(),
                onSave = { energy, regime, note ->
                    viewModel.saveDailyMicroReview(today, energy, regime, note)
                },
            )
        }

        // 1. Duration Empirical-Bayes Shrinkage (with per-category 1-tap reset)
        item(key = "duration-calibration") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. 耗时校准（经验贝叶斯收缩 + 右删失防御）", style = MaterialTheme.typography.titleMedium)
                    val globalRatio = report?.globalDurationRatio ?: 1.10
                    Text(
                        "全局耗时先验 ${"%.2f".format(globalRatio)}x（有效样本 N_eff ≥ 5 才启用自动建议，绝不凭小样本乱下结论）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val estimates = report?.durationEstimates.orEmpty()
                    if (estimates.isEmpty()) {
                        Text(
                            "暂无带实际时长的完成记录，随着日常勾选积累会自动浮现各类耗时规律。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        estimates.forEach { est ->
                            HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    val badge = if (est.maturity == CalibrationMaturity.ACTIVE) "已生效" else "冷启动"
                                    Text(
                                        "${TodayUiPolicy.domainLabel(est.categoryKey)} · ${"%.2f".format(est.posteriorRatio)}x [$badge]",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(est.evidenceSummary, style = MaterialTheme.typography.bodySmall)
                                    if (est.censoredCount > 0) {
                                        Text(
                                            "含删失调整 P75 建议系数 ${"%.2f".format(est.rightCensoredP75Ratio)}x · 按预计完成率 ${(est.onEstimateCompletionRate * 100).roundToInt()}%",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        viewModel.resetCalibrationCategory(
                                            est.statKey,
                                            CalibrationStatType.DURATION_RATIO,
                                        )
                                    },
                                ) { Text("重置") }
                            }
                        }
                    }
                }
            }
        }

        // 2. Stratified Residual Slot Lift (T8 anti-selection-bias)
        item(key = "slot-lifts") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("2. 时段表现（分层残差去混淆）", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "仅在同领域、同时长、同能耗层级内比较各时段残差，避免因“上午排简单、晚间排困难”虚构上午优势；长期未用时段自动回归 0，永不硬禁用任何时段。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    report?.slotLifts.orEmpty().forEach { slot ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(slot.summary, style = MaterialTheme.typography.bodySmall)
                            }
                            if (slot.observationCount > 0) {
                                TextButton(
                                    onClick = {
                                        viewModel.resetCalibrationCategory(slot.statKey, CalibrationStatType.SLOT_LIFT)
                                    },
                                ) { Text("重置") }
                            }
                        }
                    }
                }
            }
        }

        // 3. Density-Completion Sweet Spot + T7 Null Protection
        item(key = "density-curve") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("3. 计划密度与可持续负荷曲线", style = MaterialTheme.typography.titleMedium)
                    val cap = report?.sustainableDailyMinutes
                    Text(
                        if (cap != null) {
                            "推荐个人可持续日负荷参考线：约 $cap 分钟/天（已剔除异常周期标签）"
                        } else {
                            "积累 ≥ 5 个常规活跃日后自动识别你的个人有效产出拐点。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    report?.densityCurve.orEmpty().filter { it.dayCount > 0 }.forEach { bucket ->
                        val mark = if (bucket.isSweetSpot) " ★ 拐点" else ""
                        Text(
                            "${bucket.label}（${bucket.dayCount}天）：日均有效完成 ${bucket.avgCompletedMinutes.roundToInt()} 分钟 · 延期率 ${(bucket.avgForcedPostponeRate * 100).roundToInt()}%$mark",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if ((report?.nullEnergyProtectedCount ?: 0) > 0) {
                        Text(
                            "无负担保护：已有 ${report?.nullEnergyProtectedCount} 次一键完成保持精力/难度为 NULL，绝不误触发负荷降级。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 4. Deferral Attributions
        val deferrals = report?.deferralAttributions.orEmpty()
        if (deferrals.isNotEmpty()) {
            item(key = "deferral-attributions") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("4. 延期与跳过归因分布", style = MaterialTheme.typography.titleMedium)
                        deferrals.forEach { d ->
                            Text(
                                "${d.label}：${d.count} 次（${(d.share * 100).roundToInt()}%）",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(d.guidance, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        // 5. Sleep-Energy Non-Causal Correlation
        report?.sleepEnergyCorrelation?.let { corr ->
            item(key = "sleep-energy") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("5. 睡眠与晚间精力关联摘要", style = MaterialTheme.typography.titleMedium)
                        Text(corr.summary, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            corr.nonCausalDisclaimer,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 6. Declared vs Revealed Preference Mirror
        val mirrors = report?.goalPreferenceMirrors.orEmpty()
        if (mirrors.isNotEmpty()) {
            item(key = "goal-mirrors") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("6. 声明优先级 vs 显示投入镜像（近 30 天）", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "仅温和呈现客观投入与设定优先级的差异，是否调整目标由你全权决定。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        mirrors.forEach { m ->
                            HorizontalDivider()
                            Text("${m.title}（${TodayUiPolicy.domainLabel(m.domain)} · P${m.declaredPriority}）", style = MaterialTheme.typography.titleSmall)
                            Text(m.alignmentNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EveningMicroReviewCard(
    logicalDate: LocalDate,
    initialEnergy: String?,
    initialRegimeTag: String,
    initialNote: String,
    onSave: (String?, String, String) -> Unit,
) {
    var energy by remember(logicalDate, initialEnergy) { mutableStateOf(initialEnergy) }
    var regimeTag by remember(logicalDate, initialRegimeTag) { mutableStateOf(initialRegimeTag) }
    var note by remember(logicalDate, initialNote) { mutableStateOf(initialNote) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("晚间 30 秒微复盘（$logicalDate）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "整体精力可选（不选即保持未记录）；开启「休息恢复日」将自动降低今日排程上限且不拉低能力校准。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("精力：", style = MaterialTheme.typography.labelMedium)
                listOf(
                    DailyEnergyLevel.LOW to "偏低",
                    DailyEnergyLevel.MEDIUM to "适中",
                    DailyEnergyLevel.HIGH to "充沛",
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = energy == key,
                        onClick = { energy = if (energy == key) null else key },
                        label = { Text(label) },
                    )
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("周期：", style = MaterialTheme.typography.labelMedium)
                DailyRegimeTag.ALL.forEach { tag ->
                    FilterChip(
                        selected = regimeTag == tag,
                        onClick = { regimeTag = tag },
                        label = { Text(DailyRegimeTag.label(tag)) },
                    )
                }
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(120) },
                label = { Text("一句话备注（可选）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onSave(energy, regimeTag, note) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("保存微复盘")
            }
        }
    }
}

@Composable
fun AnomalyPeriodCard(
    prompt: AnomalyPeriodPrompt,
    onIsolate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("检测到近期特殊高压/低谷期", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(prompt.message, style = MaterialTheme.typography.bodySmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AssistChip(onClick = { onIsolate(DailyRegimeTag.EXAM_CRUNCH) }, label = { Text("标为高压/考试期") })
                AssistChip(onClick = { onIsolate(DailyRegimeTag.TRAVEL) }, label = { Text("标为出差期") })
                AssistChip(onClick = { onIsolate(DailyRegimeTag.ILLNESS) }, label = { Text("标为不适期") })
                OutlinedButton(onClick = onDismiss) { Text("不必隔离") }
            }
        }
    }
}
