package com.project011.lifehealthplanner.domain.health

import com.project011.lifehealthplanner.domain.PlanningRiskAssessment
import com.project011.lifehealthplanner.domain.RiskLevel
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

object HealthMetricKind {
    const val STEPS = "steps"
    const val SLEEP = "sleep"
    const val WEIGHT = "weight"
    const val HEART_RATE = "heart_rate"
    const val RESTING_HEART_RATE = "resting_heart_rate"
    const val BLOOD_GLUCOSE = "blood_glucose"
    const val BP_SYSTOLIC = "bp_systolic"
    const val BP_DIASTOLIC = "bp_diastolic"
    const val SPO2 = "spo2"
    const val DISTANCE = "distance"
    const val ACTIVE_CALORIES = "active_calories"

    fun normalizeKind(raw: String): String = when (raw.trim().lowercase()) {
        "steps", "step" -> STEPS
        "sleep", "sleep_hours" -> SLEEP
        "weight", "body_weight" -> WEIGHT
        "heart_rate", "hr" -> HEART_RATE
        "resting_heart_rate", "rhr" -> RESTING_HEART_RATE
        "blood_glucose", "glucose", "blood_sugar" -> BLOOD_GLUCOSE
        "bp_systolic", "blood_pressure_systolic", "systolic_bp" -> BP_SYSTOLIC
        "bp_diastolic", "blood_pressure_diastolic", "diastolic_bp" -> BP_DIASTOLIC
        "spo2", "oxygen_saturation", "blood_oxygen" -> SPO2
        "distance" -> DISTANCE
        "active_calories", "calories" -> ACTIVE_CALORIES
        else -> raw.trim().lowercase()
    }

    fun displayLabel(kind: String): String = when (normalizeKind(kind)) {
        STEPS -> "步数"
        SLEEP -> "睡眠"
        WEIGHT -> "体重"
        HEART_RATE -> "心率"
        RESTING_HEART_RATE -> "静息心率"
        BLOOD_GLUCOSE -> "血糖"
        BP_SYSTOLIC -> "收缩压"
        BP_DIASTOLIC -> "舒张压"
        SPO2 -> "血氧"
        DISTANCE -> "距离"
        ACTIVE_CALORIES -> "活动热量"
        else -> kind
    }

    fun canonicalUnit(kind: String): String = when (normalizeKind(kind)) {
        STEPS -> "步"
        SLEEP -> "h"
        WEIGHT -> "kg"
        HEART_RATE, RESTING_HEART_RATE -> "bpm"
        BLOOD_GLUCOSE -> "mmol/L"
        BP_SYSTOLIC, BP_DIASTOLIC -> "mmHg"
        SPO2 -> "%"
        DISTANCE -> "km"
        ACTIVE_CALORIES -> "kcal"
        else -> ""
    }
}

object HealthMeasurementContext {
    const val RESTING = "resting"
    const val EXERCISE = "exercise"
    const val FASTING = "fasting"
    const val POSTPRANDIAL = "postprandial"
    const val UNSPECIFIED = "unspecified"

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        RESTING -> RESTING
        EXERCISE -> EXERCISE
        FASTING -> FASTING
        POSTPRANDIAL -> POSTPRANDIAL
        else -> UNSPECIFIED
    }

    fun displayLabel(context: String): String = when (normalize(context)) {
        RESTING -> "静息"
        EXERCISE -> "运动"
        FASTING -> "空腹"
        POSTPRANDIAL -> "餐后"
        else -> "未标注"
    }
}

object HealthGranularity {
    const val INSTANT = "INSTANT"
    const val INTERVAL = "INTERVAL"
    const val DAILY_TOTAL = "DAILY_TOTAL"
    const val SINCE_BOOT_DELTA = "SINCE_BOOT_DELTA"
}

object HealthVerificationState {
    const val CONFIRMED = "CONFIRMED"
    const val PENDING_UNIT = "PENDING_UNIT"
    const val SUSPECT_OUTLIER = "SUSPECT_OUTLIER"
    const val SUPERSEDED = "SUPERSEDED"
}

/** Pure domain mirror of `health_records_v2` (zero Android / Room dependencies). */
data class HealthMeasurement(
    val id: String,
    val kind: String,
    val measurementGroupId: String? = null,
    val rawValue: Double,
    val rawUnit: String,
    val canonicalValue: Double?,
    val canonicalUnit: String,
    val measurementContext: String = HealthMeasurementContext.UNSPECIFIED,
    val granularity: String = HealthGranularity.INSTANT,
    val logicalDate: String,
    val observedStartAt: Long,
    val observedEndAt: Long,
    val recordedAt: Long,
    val timezone: String,
    val source: String,
    val verificationState: String = HealthVerificationState.CONFIRMED,
    val rawSourceExcerpt: String = "",
)

data class NormalizedMeasurementResult(
    val kind: String,
    val rawValue: Double,
    val rawUnit: String,
    val canonicalValue: Double?,
    val canonicalUnit: String,
    val measurementContext: String,
    val verificationState: String,
    val warningMessage: String? = null,
)

data class HealthMetricRiskDetail(
    val level: RiskLevel,
    val message: String = "",
    val advisoryMessage: String? = null,
    val blocksPlanning: Boolean = level == RiskLevel.URGENT,
)

enum class DailyCoverageKind {
    DAILY_REPORT,
    HEALTH_CONNECT_AGGREGATE,
    MANUAL_LATEST,
    HONEST_STEP_INTERVAL,
}

data class DailyHealthMetricSummary(
    val kind: String,
    val logicalDate: String,
    val canonicalValue: Double,
    val canonicalUnit: String,
    val source: String,
    val granularity: String,
    val coverageKind: DailyCoverageKind,
    val observedStartAt: Long,
    val observedEndAt: Long,
    val verificationState: String,
    val measurementContext: String,
    val coverageBadge: String,
)

data class DailyTrendPoint(
    val logicalDate: String,
    val value: Double,
    val source: String,
    val isPartialCoverage: Boolean = false,
)

/**
 * Pure Kotlin trustworthy health normalization, unit conversion, context-aware risk evaluation
 * (fixing blood glucose mmol/L vs mg/dL and X2 exercise heart rate), and X6 daily coverage
 * merge resolution.
 */
object HealthNormalizationPolicy {
    const val MG_DL_PER_MMOL_L: Double = 18.0182
    private const val JIN_PER_KG: Double = 2.0
    private const val KG_PER_LB: Double = 0.45359237
    private val RECENT_METRIC_WINDOW: Duration = Duration.ofHours(48)

    /**
     * Normalizes a raw health input into canonical value/unit and verification state.
     *
     * Rules:
     * - NEVER guesses a missing or unrecognized unit by numeric magnitude; sets
     *   `canonicalValue = null` and `verificationState = PENDING_UNIT`.
     * - Clearly impossible / extreme jump values are flagged `SUSPECT_OUTLIER` for user review,
     *   never silently rejected so real measurements can still be recorded and confirmed.
     */
    fun normalize(
        rawKind: String,
        rawValue: Double,
        rawUnit: String?,
        measurementContext: String? = null,
        recentConfirmedSameKind: List<HealthMeasurement> = emptyList(),
        observedAtMs: Long = 0L,
        forceConfirmedOutlier: Boolean = false,
    ): NormalizedMeasurementResult {
        val kind = HealthMetricKind.normalizeKind(rawKind)
        val trimmedUnit = rawUnit?.trim().orEmpty()
        val canonicalUnit = HealthMetricKind.canonicalUnit(kind)
        val normalizedContext = when {
            kind == HealthMetricKind.RESTING_HEART_RATE -> HealthMeasurementContext.RESTING
            else -> HealthMeasurementContext.normalize(measurementContext)
        }

        if (!rawValue.isFinite()) {
            return NormalizedMeasurementResult(
                kind = kind,
                rawValue = rawValue,
                rawUnit = trimmedUnit,
                canonicalValue = null,
                canonicalUnit = canonicalUnit,
                measurementContext = normalizedContext,
                verificationState = HealthVerificationState.SUSPECT_OUTLIER,
                warningMessage = "数值无效，请检查后重试",
            )
        }

        val converted = convertToCanonical(kind, rawValue, trimmedUnit)
            ?: return NormalizedMeasurementResult(
                kind = kind,
                rawValue = rawValue,
                rawUnit = trimmedUnit,
                canonicalValue = null,
                canonicalUnit = canonicalUnit,
                measurementContext = normalizedContext,
                verificationState = HealthVerificationState.PENDING_UNIT,
                warningMessage = "${HealthMetricKind.displayLabel(kind)}缺少或无法识别单位，已标记为「待确认单位」，不会猜测单位或触发风险拦截",
            )

        val outlierReason = if (forceConfirmedOutlier) {
            null
        } else {
            detectSuspectOutlier(kind, converted, recentConfirmedSameKind, observedAtMs)
        }

        return NormalizedMeasurementResult(
            kind = kind,
            rawValue = rawValue,
            rawUnit = trimmedUnit,
            canonicalValue = converted,
            canonicalUnit = canonicalUnit,
            measurementContext = normalizedContext,
            verificationState = if (outlierReason != null) {
                HealthVerificationState.SUSPECT_OUTLIER
            } else {
                HealthVerificationState.CONFIRMED
            },
            warningMessage = outlierReason,
        )
    }

    /**
     * Converts raw value + explicit unit into canonical unit.
     * Returns null when unit is blank or unrecognized (never guesses by magnitude!).
     */
    fun convertToCanonical(kind: String, rawValue: Double, rawUnit: String): Double? {
        val u = rawUnit.trim().lowercase()
        if (u.isEmpty()) return null
        return when (HealthMetricKind.normalizeKind(kind)) {
            HealthMetricKind.BLOOD_GLUCOSE -> when (u) {
                "mmol/l", "mmol" -> rawValue
                "mg/dl", "mg%" -> rawValue / MG_DL_PER_MMOL_L
                else -> null
            }
            HealthMetricKind.WEIGHT -> when (u) {
                "kg", "公斤", "千克" -> rawValue
                "斤", "jin", "市斤" -> rawValue / JIN_PER_KG
                "lb", "lbs", "磅" -> rawValue * KG_PER_LB
                else -> null
            }
            HealthMetricKind.SLEEP -> when (u) {
                "h", "hr", "hrs", "hour", "hours", "小时" -> rawValue
                "min", "mins", "minute", "minutes", "分钟" -> rawValue / 60.0
                else -> null
            }
            HealthMetricKind.STEPS -> when (u) {
                "步", "step", "steps", "count" -> rawValue
                else -> null
            }
            HealthMetricKind.HEART_RATE, HealthMetricKind.RESTING_HEART_RATE -> when (u) {
                "bpm", "次/分", "次/分钟" -> rawValue
                else -> null
            }
            HealthMetricKind.BP_SYSTOLIC, HealthMetricKind.BP_DIASTOLIC -> when (u) {
                "mmhg" -> rawValue
                else -> null
            }
            HealthMetricKind.SPO2 -> when (u) {
                "%", "％", "percent" -> rawValue
                else -> null
            }
            HealthMetricKind.DISTANCE -> when (u) {
                "km", "公里", "千米" -> rawValue
                "m", "米" -> rawValue / 1000.0
                else -> null
            }
            HealthMetricKind.ACTIVE_CALORIES -> when (u) {
                "kcal", "千卡", "大卡", "cal" -> rawValue
                else -> null
            }
            else -> rawValue
        }
    }

    private fun detectSuspectOutlier(
        kind: String,
        canonicalValue: Double,
        recentConfirmedSameKind: List<HealthMeasurement>,
        observedAtMs: Long,
    ): String? {
        val outOfPhysiologicalRange = when (kind) {
            HealthMetricKind.WEIGHT -> canonicalValue < 20.0 || canonicalValue > 300.0
            HealthMetricKind.SLEEP -> canonicalValue < 0.0 || canonicalValue > 22.0
            HealthMetricKind.STEPS -> canonicalValue < 0.0 || canonicalValue > 150_000.0
            HealthMetricKind.HEART_RATE, HealthMetricKind.RESTING_HEART_RATE ->
                canonicalValue < 20.0 || canonicalValue > 250.0
            HealthMetricKind.BLOOD_GLUCOSE -> canonicalValue < 0.5 || canonicalValue > 45.0
            HealthMetricKind.BP_SYSTOLIC -> canonicalValue < 50.0 || canonicalValue > 280.0
            HealthMetricKind.BP_DIASTOLIC -> canonicalValue < 25.0 || canonicalValue > 180.0
            HealthMetricKind.SPO2 -> canonicalValue < 50.0 || canonicalValue > 100.0
            HealthMetricKind.DISTANCE -> canonicalValue < 0.0 || canonicalValue > 250.0
            HealthMetricKind.ACTIVE_CALORIES -> canonicalValue < 0.0 || canonicalValue > 15_000.0
            else -> false
        }
        if (outOfPhysiologicalRange) {
            return "该${HealthMetricKind.displayLabel(kind)}数值超出常规生理范围，已标为「疑似误录」待核对（不影响保存）"
        }

        // Sudden weight jump check (>10 kg within 48 hours -> likely typo, not clinical emergency)
        if (kind == HealthMetricKind.WEIGHT && observedAtMs > 0L) {
            val twoDaysMs = Duration.ofHours(48).toMillis()
            val recentAnchor = recentConfirmedSameKind
                .filter {
                    it.verificationState == HealthVerificationState.CONFIRMED &&
                        it.canonicalValue != null &&
                        abs(observedAtMs - it.observedEndAt) <= twoDaysMs
                }
                .maxByOrNull { it.observedEndAt }
            if (recentAnchor?.canonicalValue != null && abs(canonicalValue - recentAnchor.canonicalValue) > 10.0) {
                return "体重 48 小时内变化超过 10 kg，已标为「疑似误录」请确认是否输错单位或小数点"
            }
        }
        return null
    }

    /**
     * Context-aware single-record risk evaluation (T6 + X2).
     *
     * - `PENDING_UNIT`, `SUSPECT_OUTLIER`, `SUPERSEDED`, or null `canonicalValue` NEVER trigger
     *   clinical risk lockouts.
     * - `blood_glucose` is ALWAYS evaluated in canonical `mmol/L` (`5.5 mmol/L` and `99 mg/dL`
     *   both normalize to ~5.5 mmol/L -> `NORMAL`).
     * - `heart_rate` with `exercise` or `unspecified` context NEVER triggers a 48h urgent lockout
     *   for high exercise peaks (e.g. 180 bpm); only verified `resting_heart_rate` / `resting`
     *   context uses resting thresholds, and endurance resting HR 44 bpm is `NORMAL`.
     */
    fun evaluateMeasurementRisk(measurement: HealthMeasurement): HealthMetricRiskDetail {
        if (measurement.verificationState != HealthVerificationState.CONFIRMED) {
            return HealthMetricRiskDetail(
                level = RiskLevel.NORMAL,
                advisoryMessage = when (measurement.verificationState) {
                    HealthVerificationState.PENDING_UNIT ->
                        "${HealthMetricKind.displayLabel(measurement.kind)}缺少确认单位，暂不纳入风险判定"
                    HealthVerificationState.SUSPECT_OUTLIER ->
                        "${HealthMetricKind.displayLabel(measurement.kind)}疑似误录，待人工确认"
                    else -> null
                },
            )
        }
        val value = measurement.canonicalValue?.takeIf { it.isFinite() }
            ?: return HealthMetricRiskDetail(RiskLevel.NORMAL)

        val kind = HealthMetricKind.normalizeKind(measurement.kind)
        val context = HealthMeasurementContext.normalize(measurement.measurementContext)

        return when (kind) {
            HealthMetricKind.SPO2 -> when {
                value < 90.0 -> HealthMetricRiskDetail(
                    level = RiskLevel.URGENT,
                    message = "近期血氧指标异常（${"%.1f".format(value)}%），已暂停普通计划并建议尽快就医",
                )
                value < 94.0 -> HealthMetricRiskDetail(
                    level = RiskLevel.CAUTION,
                    message = "近期血氧偏低（${"%.1f".format(value)}%），建议放缓负荷并留意身体状态",
                )
                else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
            }

            HealthMetricKind.RESTING_HEART_RATE -> evaluateRestingHeartRate(value)

            HealthMetricKind.HEART_RATE -> when (context) {
                HealthMeasurementContext.RESTING -> evaluateRestingHeartRate(value)
                HealthMeasurementContext.EXERCISE -> when {
                    value > 210.0 -> HealthMetricRiskDetail(
                        level = RiskLevel.NORMAL,
                        advisoryMessage = "运动心率峰值 ${value.toInt()} bpm 偏高，请确认是否为表带松动或测量误差，并注意运动后恢复",
                        blocksPlanning = false,
                    )
                    else -> HealthMetricRiskDetail(RiskLevel.NORMAL, blocksPlanning = false)
                }
                else -> when {
                    value <= 35.0 -> HealthMetricRiskDetail(
                        level = RiskLevel.CAUTION,
                        message = "检测到较低心率（${value.toInt()} bpm），如为静息清醒状态并伴不适请及时就医",
                        advisoryMessage = "请确认该低心率是否为睡眠或传感器漏测",
                        blocksPlanning = false,
                    )
                    value >= 180.0 -> HealthMetricRiskDetail(
                        level = RiskLevel.NORMAL,
                        advisoryMessage = "检测到较高心率 ${value.toInt()} bpm（未标注静息/运动），请确认是否为运动峰值或测量误差；未锁定规划",
                        blocksPlanning = false,
                    )
                    else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
                }
            }

            HealthMetricKind.BP_SYSTOLIC -> when {
                value >= 180.0 || value <= 80.0 -> HealthMetricRiskDetail(
                    level = RiskLevel.URGENT,
                    message = "近期收缩压异常（${value.toInt()} mmHg），已暂停普通计划并建议尽快就医",
                )
                value >= 140.0 || value <= 90.0 -> HealthMetricRiskDetail(
                    level = RiskLevel.CAUTION,
                    message = "近期收缩压需留意（${value.toInt()} mmHg）",
                )
                else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
            }

            HealthMetricKind.BP_DIASTOLIC -> when {
                value >= 120.0 || value <= 40.0 -> HealthMetricRiskDetail(
                    level = RiskLevel.URGENT,
                    message = "近期舒张压异常（${value.toInt()} mmHg），已暂停普通计划并建议尽快就医",
                )
                value >= 90.0 || value <= 60.0 -> HealthMetricRiskDetail(
                    level = RiskLevel.CAUTION,
                    message = "近期舒张压需留意（${value.toInt()} mmHg）",
                )
                else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
            }

            HealthMetricKind.BLOOD_GLUCOSE -> when {
                // Canonical mmol/L thresholds (~50 mg/dL = 2.775 mmol/L, ~300 mg/dL = 16.65 mmol/L)
                value <= 2.8 || value >= 16.7 -> HealthMetricRiskDetail(
                    level = RiskLevel.URGENT,
                    message = "近期血糖指标异常（${"%.1f".format(value)} mmol/L），已暂停普通计划并建议尽快就医",
                )
                // (~70 mg/dL = 3.885 mmol/L, ~200 mg/dL = 11.10 mmol/L)
                value < 3.9 || value > 11.1 -> HealthMetricRiskDetail(
                    level = RiskLevel.CAUTION,
                    message = "近期血糖偏离常规范围（${"%.1f".format(value)} mmol/L），建议留意",
                )
                else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
            }

            else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
        }
    }

    private fun evaluateRestingHeartRate(value: Double): HealthMetricRiskDetail = when {
        value >= 150.0 || value <= 35.0 -> HealthMetricRiskDetail(
            level = RiskLevel.URGENT,
            message = "近期静息心率异常（${value.toInt()} bpm），已暂停普通计划并建议尽快就医",
        )
        value >= 110.0 || value <= 42.0 -> HealthMetricRiskDetail(
            level = RiskLevel.CAUTION,
            message = "近期静息心率需留意（${value.toInt()} bpm）",
        )
        else -> HealthMetricRiskDetail(RiskLevel.NORMAL)
    }

    fun assessRecentV2Metrics(
        records: Iterable<HealthMeasurement>,
        now: Instant = Instant.now(),
    ): PlanningRiskAssessment {
        val cutoffMs = now.minus(RECENT_METRIC_WINDOW).toEpochMilli()
        val nowMs = now.toEpochMilli()
        val recent = records.filter { r ->
            r.verificationState == HealthVerificationState.CONFIRMED &&
                r.observedEndAt in cutoffMs..nowMs
        }
        var cautionMessage: String? = null
        for (record in recent) {
            val detail = evaluateMeasurementRisk(record)
            if (detail.level == RiskLevel.URGENT) {
                return PlanningRiskAssessment(RiskLevel.URGENT, detail.message)
            }
            if (detail.level == RiskLevel.CAUTION && cautionMessage == null) {
                cautionMessage = detail.message.ifBlank { "近期健康指标需要留意" }
            }
        }
        return if (cautionMessage != null) {
            PlanningRiskAssessment(RiskLevel.CAUTION, cautionMessage)
        } else {
            PlanningRiskAssessment(RiskLevel.NORMAL)
        }
    }

    fun collectRecentAdvisories(
        records: Iterable<HealthMeasurement>,
        now: Instant = Instant.now(),
    ): List<String> {
        val cutoffMs = now.minus(RECENT_METRIC_WINDOW).toEpochMilli()
        val nowMs = now.toEpochMilli()
        return records
            .filter { it.verificationState != HealthVerificationState.SUPERSEDED && it.observedEndAt in cutoffMs..nowMs }
            .mapNotNull { evaluateMeasurementRisk(it).advisoryMessage }
            .distinct()
    }

    /**
     * Resolves the authoritative daily summaries (fixing X6 + T10):
     * - Attributes strictly by `logicalDate` (backfilling yesterday NEVER touches today).
     * - Coverage beats source priority: an evening full-day `DAILY_TOTAL` report is NEVER shadowed
     *   by a partial morning `INTERVAL` Health Connect sync ending earlier in the day.
     * - Same-day `DAILY_TOTAL` corrections supersede prior values rather than summing.
     * - `INSTANT` records keep all rows; summary shows the latest verified reading.
     * - `SINCE_BOOT_DELTA` is excluded from daily total summation and handled honestly via
     *   [StepIntervalTracker].
     */
    fun resolveDailySummariesForDate(
        records: List<HealthMeasurement>,
        logicalDate: String,
    ): List<DailyHealthMetricSummary> {
        val active = records.filter {
            it.logicalDate == logicalDate &&
                it.verificationState == HealthVerificationState.CONFIRMED &&
                it.canonicalValue != null &&
                it.canonicalValue.isFinite()
        }
        return active
            .groupBy { HealthMetricKind.normalizeKind(it.kind) }
            .mapNotNull { (kind, group) -> resolveBestRecordForKind(kind, logicalDate, group) }
            .sortedByDescending { it.observedEndAt }
    }

    /**
     * Resolves the latest authoritative summary per kind across recent dates (for Health overview).
     */
    fun resolveLatestSummaries(
        records: List<HealthMeasurement>,
        todayLogicalDate: String,
    ): List<DailyHealthMetricSummary> {
        val active = records.filter {
            it.verificationState == HealthVerificationState.CONFIRMED &&
                it.canonicalValue != null &&
                it.canonicalValue.isFinite() &&
                it.granularity != HealthGranularity.SINCE_BOOT_DELTA
        }
        val cumulativeKinds = setOf(
            HealthMetricKind.STEPS,
            HealthMetricKind.DISTANCE,
            HealthMetricKind.ACTIVE_CALORIES,
        )
        val result = mutableListOf<DailyHealthMetricSummary>()
        for ((kind, group) in active.groupBy { HealthMetricKind.normalizeKind(it.kind) }) {
            val targetDate = if (kind in cumulativeKinds) {
                if (group.any { it.logicalDate == todayLogicalDate }) todayLogicalDate else continue
            } else {
                group.maxOf { it.logicalDate }
            }
            val dateGroup = group.filter { it.logicalDate == targetDate }
            resolveBestRecordForKind(kind, targetDate, dateGroup)?.let(result::add)
        }
        return result.sortedByDescending { it.observedEndAt }
    }

    /**
     * Builds a clean 7-day or 30-day trend series for Sleep or Steps (or any metric kind),
     * ordered chronologically by `logicalDate`.
     */
    fun buildDailyTrend(
        records: List<HealthMeasurement>,
        kind: String,
        endDate: LocalDate,
        days: Int,
    ): List<DailyTrendPoint> {
        val normalizedKind = HealthMetricKind.normalizeKind(kind)
        val startDate = endDate.minusDays((days - 1).coerceAtLeast(0).toLong())
        val startStr = startDate.toString()
        val endStr = endDate.toString()

        val filtered = records.filter {
            HealthMetricKind.normalizeKind(it.kind) == normalizedKind &&
                it.verificationState == HealthVerificationState.CONFIRMED &&
                it.canonicalValue != null &&
                it.canonicalValue.isFinite() &&
                it.granularity != HealthGranularity.SINCE_BOOT_DELTA &&
                it.logicalDate >= startStr &&
                it.logicalDate <= endStr
        }

        return filtered
            .groupBy { it.logicalDate }
            .mapNotNull { (date, group) ->
                val resolved = resolveBestRecordForKind(normalizedKind, date, group) ?: return@mapNotNull null
                DailyTrendPoint(
                    logicalDate = date,
                    value = resolved.canonicalValue,
                    source = resolved.source,
                    isPartialCoverage = resolved.coverageKind == DailyCoverageKind.HONEST_STEP_INTERVAL,
                )
            }
            .sortedBy { it.logicalDate }
    }

    /**
     * Computes fresh sleep deficit (targetSleepHours - confirmedTodaySleepHours) for `RH-CLPS`.
     * Returns `null` when today has no confirmed sleep record (F10: missing data is never penalized).
     */
    fun computeFreshSleepDeficitHours(
        records: List<HealthMeasurement>,
        todayLogicalDate: String,
        targetSleepHours: Double,
    ): Double? {
        val todaySleep = resolveDailySummariesForDate(records, todayLogicalDate)
            .firstOrNull { it.kind == HealthMetricKind.SLEEP }
            ?: return null
        val deficit = targetSleepHours - todaySleep.canonicalValue
        return if (deficit > 0.0) deficit else 0.0
    }

    /**
     * Determines which prior records should be marked `SUPERSEDED` when inserting a new record
     * (fixes X6 & T10):
     * - `DAILY_TOTAL` supersedes only previous records matching the SAME `(logicalDate, kind, source)`
     *   (or same logicalDate + kind + manual daily source), NEVER touching other dates or other kinds!
     * - `INTERVAL` from Health Connect supersedes prior Health Connect `INTERVAL` for the same
     *   `(logicalDate, kind, source)` so re-syncing stays idempotent without summing.
     * - `INSTANT` never supersedes prior readings (each measurement is preserved as immutable history).
     */
    fun findRecordsToSupersede(
        existing: List<HealthMeasurement>,
        incoming: HealthMeasurement,
    ): List<String> {
        if (incoming.granularity == HealthGranularity.INSTANT) return emptyList()
        val incomingKind = HealthMetricKind.normalizeKind(incoming.kind)
        return existing
            .filter { prev ->
                prev.id != incoming.id &&
                    prev.verificationState != HealthVerificationState.SUPERSEDED &&
                    prev.logicalDate == incoming.logicalDate &&
                    HealthMetricKind.normalizeKind(prev.kind) == incomingKind &&
                    prev.granularity == incoming.granularity &&
                    prev.source == incoming.source
            }
            .map { it.id }
    }

    /**
     * Coverage-first resolution for a single `(kind, logicalDate)`.
     *
     * Priority rule:
     * 1. Exclude `SINCE_BOOT_DELTA` if any full-day or interval observation exists.
     * 2. Between `DAILY_TOTAL` and `INTERVAL` (Health Connect):
     *    - A `DAILY_TOTAL` observed later (or covering more of the day, e.g. evening watch report
     *      or higher observedEndAt / higher cumulative total when observedEndAt is later) wins over
     *      a partial morning Health Connect `INTERVAL` sync!
     *    - Conversely, if Health Connect `INTERVAL` covers a later end-of-day window than an early
     *      manual entry, the fresher wider coverage wins.
     * 3. For `INSTANT` metrics (weight, HR, glucose, BP, SpO2), return the latest confirmed reading.
     */
    private fun resolveBestRecordForKind(
        kind: String,
        logicalDate: String,
        group: List<HealthMeasurement>,
    ): DailyHealthMetricSummary? {
        if (group.isEmpty()) return null
        val nonSensor = group.filterNot { it.granularity == HealthGranularity.SINCE_BOOT_DELTA }
        if (nonSensor.isEmpty()) return null

        val dailyTotals = nonSensor.filter { it.granularity == HealthGranularity.DAILY_TOTAL }
        val intervals = nonSensor.filter { it.granularity == HealthGranularity.INTERVAL }
        val instants = nonSensor.filter { it.granularity == HealthGranularity.INSTANT }

        val chosen: HealthMeasurement
        val coverageKind: DailyCoverageKind
        val badge: String

        when {
            dailyTotals.isNotEmpty() && intervals.isNotEmpty() -> {
                val bestDaily = dailyTotals.maxBy { it.observedEndAt }
                val bestInterval = intervals.maxBy { it.observedEndAt }
                // Coverage beats source priority:
                // Full-day report (`DAILY_TOTAL`) wins unless Health Connect interval has strictly
                // later end-of-day coverage AND covers >= 90% of the day or >= daily value.
                val intervalCoversLaterAndMore =
                    bestInterval.observedEndAt > bestDaily.observedEndAt &&
                        (bestInterval.canonicalValue ?: 0.0) >= (bestDaily.canonicalValue ?: 0.0)
                if (intervalCoversLaterAndMore) {
                    chosen = bestInterval
                    coverageKind = DailyCoverageKind.HEALTH_CONNECT_AGGREGATE
                    badge = "Health Connect 聚合"
                } else {
                    chosen = bestDaily
                    coverageKind = DailyCoverageKind.DAILY_REPORT
                    badge = "全天日报"
                }
            }
            dailyTotals.isNotEmpty() -> {
                chosen = dailyTotals.maxBy { it.recordedAt }
                coverageKind = DailyCoverageKind.DAILY_REPORT
                badge = "全天日报"
            }
            intervals.isNotEmpty() -> {
                chosen = intervals.maxBy { it.observedEndAt }
                coverageKind = DailyCoverageKind.HEALTH_CONNECT_AGGREGATE
                badge = "Health Connect 聚合"
            }
            else -> {
                chosen = instants.maxBy { it.observedEndAt }
                coverageKind = DailyCoverageKind.MANUAL_LATEST
                badge = if (chosen.measurementContext != HealthMeasurementContext.UNSPECIFIED) {
                    "最新 · ${HealthMeasurementContext.displayLabel(chosen.measurementContext)}"
                } else {
                    "最新记录"
                }
            }
        }

        val value = chosen.canonicalValue ?: return null
        return DailyHealthMetricSummary(
            kind = kind,
            logicalDate = logicalDate,
            canonicalValue = value,
            canonicalUnit = chosen.canonicalUnit.ifBlank { HealthMetricKind.canonicalUnit(kind) },
            source = chosen.source,
            granularity = chosen.granularity,
            coverageKind = coverageKind,
            observedStartAt = chosen.observedStartAt,
            observedEndAt = chosen.observedEndAt,
            verificationState = chosen.verificationState,
            measurementContext = chosen.measurementContext,
            coverageBadge = badge,
        )
    }

    fun logicalDateOf(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate().toString()
}
