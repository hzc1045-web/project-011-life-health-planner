package com.project011.lifehealthplanner.ui

import com.project011.lifehealthplanner.backup.OriginOsHealthDiagnostics
import com.project011.lifehealthplanner.backup.SafBackupTreeState
import com.project011.lifehealthplanner.data.TodayReplanPreview
import com.project011.lifehealthplanner.data.command.DeferralReason
import com.project011.lifehealthplanner.data.command.OutboxSyncStatus
import com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity
import com.project011.lifehealthplanner.data.local.CalibrationStatEntity
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.data.local.ConstraintEntity
import com.project011.lifehealthplanner.data.local.DailyReviewEntity
import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.data.local.HealthRecordV2Entity
import com.project011.lifehealthplanner.data.local.LifeGoalEntity
import com.project011.lifehealthplanner.data.local.MedicationEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.RoutineBusyTemplateEntity
import com.project011.lifehealthplanner.data.local.StepAnchorEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.data.local.UserProfileEntity
import com.project011.lifehealthplanner.data.remote.ChatReplyDto
import com.project011.lifehealthplanner.data.remote.PlanDraftDto
import com.project011.lifehealthplanner.data.sync.OutboxReconcileSummary
import com.project011.lifehealthplanner.domain.PlanValidationResult
import com.project011.lifehealthplanner.domain.calibration.CalibrationReport
import com.project011.lifehealthplanner.domain.ledger.CommitmentKind
import com.project011.lifehealthplanner.domain.ledger.CommitmentProgress
import com.project011.lifehealthplanner.domain.ledger.CommitmentUnit
import com.project011.lifehealthplanner.domain.ledger.FreshStartAssessment
import com.project011.lifehealthplanner.domain.planner.MINUTES_PER_DAY
import com.project011.lifehealthplanner.domain.planner.RejectedAssignment
import com.project011.lifehealthplanner.domain.planner.ScheduleDiffKind
import com.project011.lifehealthplanner.domain.planner.SolveStatus
import com.project011.lifehealthplanner.domain.planner.WeekCapacityShortfall
import com.project011.lifehealthplanner.notifications.ReminderDeliveryMode

data class AppUiState(
    val startupState: AppStartupState = AppStartupState.Loading,
    val isAppLocked: Boolean = false,
    val profile: UserProfileEntity? = null,
    val goals: List<LifeGoalEntity> = emptyList(),
    val healthRecords: List<HealthRecordEntity> = emptyList(),
    val medications: List<MedicationEntity> = emptyList(),
    val plans: List<PlanEntity> = emptyList(),
    val planItems: List<PlanItemEntity> = emptyList(),
    val draft: PlanDraftDto? = null,
    val draftValidation: PlanValidationResult? = null,
    val draftPeriodStart: Long? = null,
    val draftPeriodEnd: Long? = null,
    val chat: List<ChatTurn> = emptyList(),
    val exportJson: String? = null,
    val paired: Boolean = false,
    val companionServer: String = "",
    val companionProviderId: String = "",
    val companionProvider: String = "",
    val companionProviderThirdParty: Boolean = false,
    val companionConnectionError: String? = null,
    val aiConfigured: Boolean = false,
    val healthGrantedPermissionCount: Int? = null,
    val onDeviceStepPermissionGranted: Boolean = false,
    val loading: Boolean = false,
    val message: String? = null,
    // region Stage 1: commitments, busy windows and sync data (repository-derived)
    val allGoals: List<LifeGoalEntity> = emptyList(),
    val commitments: List<CommitmentEntity> = emptyList(),
    val completionLedger: List<CompletionLedgerEntity> = emptyList(),
    val routineBusyTemplates: List<RoutineBusyTemplateEntity> = emptyList(),
    val adHocBusyBlocks: List<AdHocBusyBlockEntity> = emptyList(),
    val syncOutbox: List<SyncOutboxEntity> = emptyList(),
    val weekProgress: Map<String, CommitmentProgress> = emptyMap(),
    val weekShortfalls: List<WeekCapacityShortfall> = emptyList(),
    // endregion
    // region Stage 1: local replan session
    val replanPreview: TodayReplanPreview? = null,
    val selectedReplanOptionId: String? = null,
    val rejectedReplanPairs: Set<RejectedAssignment> = emptySet(),
    val lastReplanUndoOperationId: String? = null,
    val replanComputing: Boolean = false,
    val replanUserRestMode: Boolean = false,
    // endregion
    // region Stage 1: lifecycle housekeeping & reminder dual insurance
    val freshStartAssessment: FreshStartAssessment? = null,
    val freshStartDismissed: Boolean = false,
    val rolledOverCommitmentCount: Int = 0,
    val reminderDeliveryMode: ReminderDeliveryMode = ReminderDeliveryMode.EXACT_ALARM,
    val calendarFallbackPreferred: Boolean = false,
    val outboxSummary: OutboxReconcileSummary? = null,
    // endregion
    // region Stage 1: non-blocking feedback bars
    val undoBanner: UndoBannerState? = null,
    val deferralBanner: DeferralBannerState? = null,
    // endregion
    // region Stage 2: trustworthy health v2, micro-review, Bayesian calibration, SAF & settings
    val constraints: List<ConstraintEntity> = emptyList(),
    val healthRecordsV2: List<HealthRecordV2Entity> = emptyList(),
    val dailyReviews: List<DailyReviewEntity> = emptyList(),
    val calibrationStats: List<CalibrationStatEntity> = emptyList(),
    val stepAnchors: List<StepAnchorEntity> = emptyList(),
    val calibrationReport: CalibrationReport? = null,
    val safBackupState: SafBackupTreeState? = null,
    val calendarMaskSensitive: Boolean = true,
    val originOsDiagnostics: OriginOsHealthDiagnostics? = null,
    val anomalyPromptDismissed: Boolean = false,
    val backupReminderDismissed: Boolean = false,
    val latestStepSummary: String? = null,
    // endregion
)

data class ChatTurn(
    val fromUser: Boolean,
    val text: String,
    val reply: ChatReplyDto? = null,
)

/** 5 秒撤销 Snackbar 的状态：只在命令成功落库后出现，点「撤销」即回滚 [operationId]。 */
data class UndoBannerState(
    val operationId: String,
    val message: String,
    val isReplan: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/** 3 秒非阻塞可选归因芯片条：顺延已立即生效，不点任何芯片则归因保持 NULL。 */
data class DeferralBannerState(
    val ledgerOperationId: String,
    val itemTitle: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class DeferralReasonOption(val key: String, val label: String)

data class DomainOption(val key: String, val label: String)

sealed class BusyRangeValidation {
    data class Valid(val startMin: Int, val endMin: Int, val label: String) : BusyRangeValidation()
    data class Invalid(val message: String) : BusyRangeValidation()
}

data class CommitmentProgressText(
    val primary: String,
    val retroactive: String?,
    val ratio: Float,
)

/**
 * Pure (JVM-testable) presentation policy for the Today cockpit and the Commitments tab.
 * Contains zero Compose / Android dependencies so the unit tests can pin every rule.
 */
object TodayUiPolicy {
    const val UNDO_BANNER_TIMEOUT_MS: Long = 5_000L
    const val DEFERRAL_BANNER_TIMEOUT_MS: Long = 3_000L
    const val MIN_BUSY_BLOCK_MINUTES: Int = 15
    const val MAX_BUSY_LABEL_LENGTH: Int = 20
    const val DEFAULT_BUSY_LABEL: String = "临时忙碌"

    const val WEEKDAYS_MASK: Int = 0b0011111
    const val WEEKEND_MASK: Int = 0b1100000
    const val ALL_DAYS_MASK: Int = 0b1111111

    val PARTIAL_MINUTE_PRESETS: List<Int> = listOf(15, 25, 30, 45)

    /** Quick presets offered by the 2-second "快划今日忙时段" sheet (start to end minute-of-day). */
    val BUSY_RANGE_PRESETS: List<Pair<Int, Int>> = listOf(
        9 * 60 to 12 * 60,
        14 * 60 to 16 * 60,
        19 * 60 to 21 * 60,
    )

    val DEFERRAL_REASONS: List<DeferralReasonOption> = listOf(
        DeferralReasonOption(DeferralReason.INTERRUPTED, "临时打断"),
        DeferralReasonOption(DeferralReason.LOW_ENERGY, "没精力"),
        DeferralReasonOption(DeferralReason.TOO_HARD, "估太短太难"),
        DeferralReasonOption(DeferralReason.LOW_PRIORITY, "不重要了"),
    )

    val DOMAINS: List<DomainOption> = listOf(
        DomainOption("health", "健康"),
        DomainOption("career", "事业"),
        DomainOption("learning", "学习"),
        DomainOption("finance", "财务"),
        DomainOption("relationships", "关系"),
        DomainOption("leisure", "休闲"),
    )

    private val WEEKDAY_SHORT_LABELS: List<String> =
        listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun weekdayLabels(): List<String> = WEEKDAY_SHORT_LABELS

    // region Time formatting & parsing
    fun formatMinuteOfDay(minute: Int): String {
        val clamped = minute.coerceIn(0, MINUTES_PER_DAY)
        return "%02d:%02d".format(clamped / 60, clamped % 60)
    }

    fun formatMinuteRange(startMin: Int, endMin: Int): String =
        "${formatMinuteOfDay(startMin)}–${formatMinuteOfDay(endMin)}"

    /** Parses `HH:mm` (also accepts full-width colon). `24:00` is allowed as end-of-day. */
    fun parseHhMm(raw: String): Int? {
        val match = HH_MM_REGEX.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (minute !in 0..59) return null
        if (hour == 24 && minute == 0) return MINUTES_PER_DAY
        if (hour !in 0..23) return null
        return hour * 60 + minute
    }

    fun formatDurationMinutes(minutes: Int): String {
        val safe = minutes.coerceAtLeast(0)
        val hours = safe / 60
        val rest = safe % 60
        return when {
            hours == 0 -> "${rest} 分钟"
            rest == 0 -> "${hours} 小时"
            else -> "${hours} 小时 ${rest} 分钟"
        }
    }

    private val HH_MM_REGEX: Regex = Regex("^(\\d{1,2})[:：](\\d{2})$")
    // endregion

    // region Day-of-week mask
    fun isDaySelected(mask: Int, dayIndex: Int): Boolean =
        dayIndex in 0..6 && (mask and (1 shl dayIndex)) != 0

    fun toggleDay(mask: Int, dayIndex: Int): Int {
        if (dayIndex !in 0..6) return mask and ALL_DAYS_MASK
        return (mask xor (1 shl dayIndex)) and ALL_DAYS_MASK
    }

    fun formatDayMask(mask: Int): String {
        val normalized = mask and ALL_DAYS_MASK
        return when (normalized) {
            0 -> "未选择"
            ALL_DAYS_MASK -> "每天"
            WEEKDAYS_MASK -> "工作日"
            WEEKEND_MASK -> "周末"
            else -> (0..6)
                .filter { isDaySelected(normalized, it) }
                .joinToString("、") { WEEKDAY_SHORT_LABELS[it] }
        }
    }
    // endregion

    // region Busy range validation (ad-hoc blocks & routine templates)
    fun validateBusyRange(startMin: Int, endMin: Int, label: String): BusyRangeValidation {
        if (startMin !in 0 until MINUTES_PER_DAY) {
            return BusyRangeValidation.Invalid("开始时间需在 00:00–23:59 之间")
        }
        if (endMin !in 1..MINUTES_PER_DAY) {
            return BusyRangeValidation.Invalid("结束时间需在 00:01–24:00 之间")
        }
        if (endMin <= startMin) {
            return BusyRangeValidation.Invalid("结束时间必须晚于开始时间")
        }
        if (endMin - startMin < MIN_BUSY_BLOCK_MINUTES) {
            return BusyRangeValidation.Invalid("忙时段至少 $MIN_BUSY_BLOCK_MINUTES 分钟")
        }
        val normalizedLabel = label.trim().ifBlank { DEFAULT_BUSY_LABEL }
        if (normalizedLabel.length > MAX_BUSY_LABEL_LENGTH) {
            return BusyRangeValidation.Invalid("标签最多 $MAX_BUSY_LABEL_LENGTH 个字")
        }
        return BusyRangeValidation.Valid(startMin, endMin, normalizedLabel)
    }

    fun validateBusyRangeText(startText: String, endText: String, label: String): BusyRangeValidation {
        val start = parseHhMm(startText) ?: return BusyRangeValidation.Invalid("开始时间格式应为 HH:mm")
        val end = parseHhMm(endText) ?: return BusyRangeValidation.Invalid("结束时间格式应为 HH:mm")
        return validateBusyRange(start, end, label)
    }

    fun validateRoutineTemplate(
        dayOfWeekMask: Int,
        startMin: Int,
        endMin: Int,
        label: String,
    ): BusyRangeValidation {
        if ((dayOfWeekMask and ALL_DAYS_MASK) == 0) {
            return BusyRangeValidation.Invalid("请至少选择一天")
        }
        val range = validateBusyRange(startMin, endMin, label.ifBlank { "固定忙时" })
        return range
    }
    // endregion

    // region 5-second undo snackbar
    fun remainingMs(createdAtMs: Long, timeoutMs: Long, nowMs: Long): Long =
        (timeoutMs - (nowMs - createdAtMs)).coerceIn(0L, timeoutMs)

    fun isUndoAvailable(banner: UndoBannerState?, nowMs: Long): Boolean =
        banner != null && remainingMs(banner.createdAtMs, UNDO_BANNER_TIMEOUT_MS, nowMs) > 0L

    /** Returns the operation that should be reverted, or null if the window already closed. */
    fun undoTargetOnTap(banner: UndoBannerState?, nowMs: Long): String? =
        banner?.takeIf { isUndoAvailable(it, nowMs) }?.operationId

    /** A newer one-tap action always replaces the previous undo banner (latest wins). */
    fun replaceUndoBanner(current: UndoBannerState?, next: UndoBannerState): UndoBannerState =
        if (current == null || next.createdAtMs >= current.createdAtMs) next else current
    // endregion

    // region 3-second non-blocking deferral attribution chips
    fun isDeferralBannerVisible(banner: DeferralBannerState?, nowMs: Long): Boolean =
        banner != null && remainingMs(banner.createdAtMs, DEFERRAL_BANNER_TIMEOUT_MS, nowMs) > 0L

    /**
     * Resolves the attribution persisted for a postpone. Postpone itself is already applied;
     * a tapped chip only counts while the bar is visible, otherwise the reason stays NULL.
     */
    fun resolveDeferralReason(
        banner: DeferralBannerState?,
        tappedReasonKey: String?,
        tappedAtMs: Long,
    ): String? {
        if (banner == null || tappedReasonKey == null) return null
        if (!isDeferralBannerVisible(banner, tappedAtMs)) return null
        return DEFERRAL_REASONS.firstOrNull { it.key == tappedReasonKey }?.key
    }

    fun deferralReasonLabel(key: String?): String? =
        DEFERRAL_REASONS.firstOrNull { it.key == key }?.label
    // endregion

    // region Labels
    fun domainLabel(value: String): String = DOMAINS.firstOrNull { it.key == value }?.label ?: when (value) {
        "life", "general" -> "生活"
        else -> value
    }

    fun planItemStatusLabel(value: String): String = when (value) {
        "completed" -> "已完成"
        "partial" -> "部分完成"
        "skipped" -> "已跳过"
        "rescheduled" -> "已顺延·待重排"
        "shelved" -> "已搁置"
        "deleted" -> "已删除"
        else -> "待执行"
    }

    fun solveStatusLabel(status: SolveStatus): String = when (status) {
        SolveStatus.OPTIMAL_FULL -> "最优满排"
        SolveStatus.OPTIMAL_PARTIAL -> "最优部分"
        SolveStatus.FEASIBLE_TIMEOUT -> "超时兜底"
        SolveStatus.PROVEN_INFEASIBLE -> "约束无解"
    }

    fun diffKindLabel(kind: ScheduleDiffKind): String = when (kind) {
        ScheduleDiffKind.UNCHANGED -> "未挪动"
        ScheduleDiffKind.MOVED -> "已调整"
        ScheduleDiffKind.SPLIT -> "已拆分"
        ScheduleDiffKind.ADDED -> "新增"
        ScheduleDiffKind.DROPPED -> "暂移出"
    }

    fun commitmentStatusLabel(status: String): String = when (status.lowercase()) {
        "active" -> "活跃"
        "paused" -> "已暂停"
        "completed" -> "已完成"
        "archived" -> "已归档"
        else -> status
    }

    fun goalStatusLabel(status: String): String = commitmentStatusLabel(status)

    fun commitmentKindLabel(kind: String): String =
        if (kind.equals(CommitmentKind.ONE_OFF_MILESTONE, ignoreCase = true)) "一次性里程碑" else "周配额"

    fun unitLabel(unit: String): String =
        if (unit.equals(CommitmentUnit.SESSIONS, ignoreCase = true)) "次" else "分钟"

    val COMMITMENT_STATUS_ORDER: List<String> = listOf("active", "paused", "completed", "archived")
    // endregion

    // region Commitment dual-metric progress text
    fun commitmentProgressText(
        commitment: CommitmentEntity,
        progress: CommitmentProgress?,
    ): CommitmentProgressText {
        val unit = unitLabel(commitment.unit)
        val target = (progress?.targetAmount ?: commitment.targetAmount).coerceAtLeast(0)
        val onTime = progress?.onTimeAmount ?: 0
        val retro = progress?.retroactiveAmount ?: 0
        val isMilestone = commitment.kind.equals(CommitmentKind.ONE_OFF_MILESTONE, ignoreCase = true)
        val primary = if (isMilestone) {
            "里程碑累计 $onTime / $target $unit"
        } else {
            "本周准时 $onTime / $target $unit"
        }
        val retroactive = if (!isMilestone && retro > onTime) "含跨周补完 $retro $unit" else null
        val ratio = (progress?.onTimeRatio ?: if (target == 0) 1.0 else 0.0).toFloat().coerceIn(0f, 1f)
        return CommitmentProgressText(primary = primary, retroactive = retroactive, ratio = ratio)
    }
    // endregion

    // region Outbox
    fun unsyncedOutbox(entries: List<SyncOutboxEntity>): List<SyncOutboxEntity> =
        entries.filter { it.syncStatus != OutboxSyncStatus.SYNCED }

    fun failedOutboxCount(entries: List<SyncOutboxEntity>): Int = entries.count {
        it.syncStatus == OutboxSyncStatus.FAILED ||
            it.syncStatus == OutboxSyncStatus.NEEDS_PERMISSION ||
            it.syncStatus == OutboxSyncStatus.NEEDS_RECONCILE
    }
    // endregion
}
