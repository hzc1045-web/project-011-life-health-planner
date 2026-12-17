package com.project011.lifehealthplanner.domain.planner

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

const val MINUTES_PER_DAY: Int = 24 * 60

enum class PlannerRiskLevel {
    NORMAL,
    CAUTION,
    URGENT,
    ;

    companion object {
        fun fromName(raw: String): PlannerRiskLevel = when (raw.trim().uppercase()) {
            "URGENT" -> URGENT
            "CAUTION" -> CAUTION
            else -> NORMAL
        }
    }
}

data class PlannerSafetyGate(
    val level: PlannerRiskLevel = PlannerRiskLevel.NORMAL,
    val message: String = "",
    val contraindicatedTags: Set<String> = emptySet(),
    val healthConstraintsText: List<String> = emptyList(),
)

enum class PlannerCalendarReadStatus {
    VERIFIED,
    UNVERIFIED_NO_PERMISSION,
}

enum class AllDayBlockPolicy {
    BANNER_NON_BLOCKING,
    BLOCK_FULL_DAY,
}

data class RoutineBusyWindow(
    val id: String,
    val dayOfWeekMask: Int,
    val startMin: Int,
    val endMin: Int,
    val label: String,
    val enabled: Boolean = true,
) {
    fun appliesTo(dayOfWeek: DayOfWeek): Boolean {
        if (!enabled) return false
        val bit = 1 shl (dayOfWeek.value - 1)
        return (dayOfWeekMask and bit) != 0
    }

    companion object {
        const val WEEKDAYS_MASK: Int = 0b0011111
        const val WEEKEND_MASK: Int = 0b1100000
        const val ALL_DAYS_MASK: Int = 0b1111111

        fun maskFor(vararg days: DayOfWeek): Int =
            days.fold(0) { acc, day -> acc or (1 shl (day.value - 1)) }
    }
}

data class AdHocBusyWindow(
    val id: String,
    val logicalDate: LocalDate,
    val startMin: Int,
    val endMin: Int,
    val label: String,
)

data class ExternalCalendarBusy(
    val logicalDate: LocalDate,
    val startMin: Int,
    val endMin: Int,
    val isAllDay: Boolean = false,
    val label: String = "",
)

data class SleepWindow(
    val sleepStartMin: Int = 23 * 60,
    val wakeEndMin: Int = 7 * 60,
) {
    init {
        require(sleepStartMin in 0..MINUTES_PER_DAY) {
            "sleepStartMin must be in 0..1440, got $sleepStartMin"
        }
        require(wakeEndMin in 0..MINUTES_PER_DAY) {
            "wakeEndMin must be in 0..1440, got $wakeEndMin"
        }
    }
}

enum class TaskIntensity {
    REST,
    LIGHT,
    MODERATE,
    VIGOROUS,
    ;

    companion object {
        fun fromName(raw: String): TaskIntensity = when (raw.trim().uppercase()) {
            "REST" -> REST
            "MODERATE" -> MODERATE
            "VIGOROUS", "HIGH" -> VIGOROUS
            else -> LIGHT
        }
    }
}

enum class TaskEnergyDemand {
    LOW,
    MEDIUM,
    HIGH,
    ;

    fun numericLevel(): Double = when (this) {
        LOW -> 0.35
        MEDIUM -> 0.65
        HIGH -> 1.00
    }

    companion object {
        fun fromName(raw: String): TaskEnergyDemand = when (raw.trim().uppercase()) {
            "LOW" -> LOW
            "HIGH" -> HIGH
            else -> MEDIUM
        }
    }
}

enum class SlotPreference {
    ANY,
    MORNING,
    AFTERNOON,
    EVENING,
    ;

    fun displayLabel(): String = when (this) {
        ANY -> "任意时段"
        MORNING -> "上午"
        AFTERNOON -> "下午"
        EVENING -> "晚间"
    }

    companion object {
        fun fromMinuteOfDay(minuteOfDay: Int): SlotPreference = when {
            minuteOfDay < 12 * 60 -> MORNING
            minuteOfDay < 18 * 60 -> AFTERNOON
            else -> EVENING
        }
    }
}

data class EnergyProfile(
    val morningLevel: Double = 1.00,
    val afternoonLevel: Double = 0.65,
    val eveningLevel: Double = 0.35,
) {
    fun levelAt(minuteOfDay: Int): Double = when (SlotPreference.fromMinuteOfDay(minuteOfDay)) {
        SlotPreference.MORNING -> morningLevel
        SlotPreference.AFTERNOON -> afternoonLevel
        SlotPreference.EVENING -> eveningLevel
        SlotPreference.ANY -> afternoonLevel
    }

    companion object {
        val DEFAULT: EnergyProfile = EnergyProfile()
    }
}

data class LockedOccupancy(
    val taskId: String,
    val title: String,
    val logicalDate: LocalDate,
    val startMin: Int,
    val endMin: Int,
    val estimatedMinutes: Int = (endMin - startMin).coerceAtLeast(0),
    val domain: String = "general",
    val recoveryMinutes: Int = 0,
    val intensityLevel: TaskIntensity = TaskIntensity.LIGHT,
)

data class TimeWindow(
    val windowId: String,
    val logicalDate: LocalDate,
    val dayOffset: Int,
    val startMin: Int,
    val endMin: Int,
) {
    val durationMinutes: Int
        get() = (endMin - startMin).coerceAtLeast(0)

    val primarySlot: SlotPreference
        get() = SlotPreference.fromMinuteOfDay(startMin)
}

data class HorizonWindows(
    val today: List<TimeWindow>,
    val futureDays: Map<LocalDate, List<TimeWindow>>,
    val allDays: List<TimeWindow>,
    val todayWakingFreeMinutes: Int,
    val allDayBanners: List<String> = emptyList(),
)

data class PlannerTask(
    val id: String,
    val commitmentId: String? = null,
    val title: String,
    val domain: String,
    val priority: Int,
    val estimatedMinutes: Int,
    val energyDemand: TaskEnergyDemand = TaskEnergyDemand.MEDIUM,
    val intensityLevel: TaskIntensity = TaskIntensity.LIGHT,
    val splittable: Boolean = false,
    val minChunkMinutes: Int = 25,
    val maxChunks: Int = 2,
    val setupCommuteMinutes: Int = 0,
    val recoveryMinutes: Int = 0,
    val isLocked: Boolean = false,
    val postponeCount: Int = 0,
    val dependsOn: List<String> = emptyList(),
    val estimatedCost: Double = 0.0,
    val preferredSlot: SlotPreference = SlotPreference.ANY,
    val deadlineDayOffset: Int? = null,
    val previousWindowId: String? = null,
    val previousStartMin: Int? = null,
    val wasInPreviousPlan: Boolean = false,
    val healthContraindicationTags: Set<String> = emptySet(),
) {
    init {
        require(priority in 1..5) { "priority must be in 1..5, got $priority" }
        require(estimatedMinutes > 0) { "estimatedMinutes must be > 0, got $estimatedMinutes" }
        require(minChunkMinutes > 0) { "minChunkMinutes must be > 0, got $minChunkMinutes" }
        require(maxChunks >= 1) { "maxChunks must be >= 1, got $maxChunks" }
        require(setupCommuteMinutes >= 0) { "setupCommuteMinutes must be >= 0" }
        require(recoveryMinutes >= 0) { "recoveryMinutes must be >= 0" }
        require(postponeCount >= 0) { "postponeCount must be >= 0" }
        require(estimatedCost >= 0.0) { "estimatedCost must be >= 0.0" }
    }
}

data class WeekCommitmentDemand(
    val commitmentId: String,
    val title: String,
    val domain: String,
    val priority: Int,
    val remainingMinutes: Int,
    val minChunkMinutes: Int = 25,
    val splittable: Boolean = false,
    val deadlineDayOffset: Int? = null,
)

data class RejectedAssignment(
    val taskId: String,
    val windowId: String? = null,
)

enum class SolveStatus {
    OPTIMAL_FULL,
    OPTIMAL_PARTIAL,
    FEASIBLE_TIMEOUT,
    PROVEN_INFEASIBLE,
}

data class LexicographicScore(
    val j1: Double,
    val j2: Double,
    val j3: Double,
) : Comparable<LexicographicScore> {
    override fun compareTo(other: LexicographicScore): Int {
        if (abs(j1 - other.j1) > EPSILON) return j1.compareTo(other.j1)
        if (abs(j2 - other.j2) > EPSILON) return j2.compareTo(other.j2)
        if (abs(j3 - other.j3) > EPSILON) return j3.compareTo(other.j3)
        return 0
    }

    companion object {
        const val EPSILON: Double = 1e-6
        val ZERO: LexicographicScore = LexicographicScore(0.0, 0.0, 0.0)
        val NEG_INFINITY: LexicographicScore = LexicographicScore(
            Double.NEGATIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
        )
    }
}

data class ScheduledBlock(
    val taskId: String,
    val commitmentId: String?,
    val title: String,
    val domain: String,
    val windowId: String,
    val logicalDate: LocalDate,
    val startMin: Int,
    val endMin: Int,
    val chunkIndex: Int = 1,
    val totalChunks: Int = 1,
) {
    val durationMinutes: Int
        get() = (endMin - startMin).coerceAtLeast(0)
}

enum class ScheduleDiffKind {
    UNCHANGED,
    MOVED,
    SPLIT,
    ADDED,
    DROPPED,
}

data class ScheduleDiffItem(
    val taskId: String,
    val title: String,
    val kind: ScheduleDiffKind,
    val previousStartMin: Int?,
    val newStartMin: Int?,
    val previousWindowId: String?,
    val newWindowId: String?,
    val summary: String,
)

data class PlanExplanation(
    val summary: String,
    val placementReasons: List<String>,
    val sacrificedPreferences: List<String>,
    val reservedSlackMinutes: Int,
    val reservedSlackRatio: Double,
    val postponeReflections: List<String>,
    val shortfallSummaries: List<String>,
)

data class WeekCapacityShortfall(
    val commitmentIds: List<String>,
    val bucketThresholdMinutes: Int,
    val requiredMinutes: Int,
    val availableMinutes: Int,
    val requiredLongWindows: Int,
    val availableLongWindows: Int,
    val message: String,
    val suggestedDecisions: List<String>,
)

data class PlanOption(
    val id: String,
    val label: String,
    val strategyTag: String,
    val status: SolveStatus,
    val blocks: List<ScheduledBlock>,
    val unscheduledTaskIds: List<String>,
    val objectiveScore: LexicographicScore,
    val diffs: List<ScheduleDiffItem>,
    val explanation: PlanExplanation,
    val exploredNodes: Int,
    val elapsedMs: Long,
)

data class SnapshotItem(
    val taskId: String,
    val startAtEpochMs: Long,
    val endAtEpochMs: Long,
    val status: String,
    val version: Int,
)

data class PreReplanSnapshot(
    val snapshotId: String,
    val createdAtEpochMs: Long,
    val logicalDate: LocalDate,
    val previousItems: List<SnapshotItem>,
)

data class PlanningInput(
    val logicalDate: LocalDate,
    val nowMin: Int,
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val horizonDays: Int = (8 - logicalDate.dayOfWeek.value).coerceAtLeast(1),
    val tasks: List<PlannerTask>,
    val weekCommitments: List<WeekCommitmentDemand> = emptyList(),
    val routineBusyWindows: List<RoutineBusyWindow> = emptyList(),
    val adHocBusyWindows: List<AdHocBusyWindow> = emptyList(),
    val externalCalendarBusy: List<ExternalCalendarBusy> = emptyList(),
    val calendarReadStatus: PlannerCalendarReadStatus = PlannerCalendarReadStatus.VERIFIED,
    val allDayPolicy: AllDayBlockPolicy = AllDayBlockPolicy.BANNER_NON_BLOCKING,
    val sleepWindow: SleepWindow = SleepWindow(),
    val lockedOccupancies: List<LockedOccupancy> = emptyList(),
    val safetyGate: PlannerSafetyGate = PlannerSafetyGate(),
    val localEmergencyNumber: String = "120",
    val userRestMode: Boolean = false,
    val sustainableDailyMinutes: Int? = null,
    val freshSleepDeficitHours: Double? = null,
    val cautionMaxMinutes: Int? = null,
    val weeklyBudgetRemaining: Double? = null,
    val rejectedPairs: Set<RejectedAssignment> = emptySet(),
    val previousSnapshotItems: List<SnapshotItem> = emptyList(),
    val energyProfile: EnergyProfile = EnergyProfile.DEFAULT,
    val minSlackRatio: Double = LoadCapPolicy.DEFAULT_MIN_SLACK_RATIO,
    val nodeBudget: Int = BoundedBnBSolver.DEFAULT_NODE_BUDGET,
    val timeBudgetMs: Long = BoundedBnBSolver.DEFAULT_TIME_BUDGET_MS,
    val localSearchBudgetMs: Long = LocalSearchRefiner.DEFAULT_TIME_BUDGET_MS,
    val maxCandidatesForExact: Int = 10,
    val createdAtEpochMs: Long = Instant.now().toEpochMilli(),
)

sealed class PlanningOutcome {
    data class UrgentBlocked(
        val emergencyNumber: String,
        val message: String,
    ) : PlanningOutcome()

    data class Ready(
        val primaryOption: PlanOption,
        val alternatives: List<PlanOption>,
        val weekShortfalls: List<WeekCapacityShortfall>,
        val calendarVerified: Boolean,
        val todayWindows: List<TimeWindow>,
        val preReplanSnapshot: PreReplanSnapshot,
    ) : PlanningOutcome()
}

internal fun formatMinuteOfDay(minute: Int): String {
    val clamped = minute.coerceIn(0, MINUTES_PER_DAY)
    val hour = clamped / 60
    val min = clamped % 60
    return "%02d:%02d".format(hour, min)
}
