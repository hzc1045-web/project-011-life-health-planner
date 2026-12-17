package com.project011.lifehealthplanner.domain.planner

import kotlin.math.floor

data class LoadCapResult(
    val effectiveDailyCapMinutes: Int,
    val remainingSchedulableCapMinutes: Int,
    val slackFloorCapMinutes: Int,
    val wakingFreeMinutes: Int,
    val lockedLoadMinutes: Int,
    val reasons: List<String>,
)

object LoadCapPolicy {
    const val DEFAULT_MIN_SLACK_RATIO: Double = 0.20
    const val CAUTION_MULTIPLIER: Double = 0.65
    private const val SLEEP_DEFICIT_FACTOR_PER_HOUR: Double = 0.10
    private const val MAX_SLEEP_DEFICIT_REDUCTION: Double = 0.40

    fun compute(
        wakingFreeMinutes: Int,
        historicalSustainableCap: Int? = null,
        cautionMode: Boolean = false,
        sleepDeficitHours: Double? = null,
        cautionMaxMinutes: Int? = null,
        futureLockedMinutes: Int = 0,
        pastCompletedLoadMinutes: Int = 0,
        minSlackRatio: Double = DEFAULT_MIN_SLACK_RATIO,
    ): LoadCapResult {
        val safeWakingFree = wakingFreeMinutes.coerceAtLeast(0)
        val safeFutureLocked = futureLockedMinutes.coerceAtLeast(0)
        val safePastCompleted = pastCompletedLoadMinutes.coerceAtLeast(0)
        val clampedSlackRatio = minSlackRatio.coerceIn(0.0, 0.85)
        val reasons = mutableListOf<String>()

        // 1. Hard slack floor: preserve at least minSlackRatio (default 20%) of waking free time unscheduled
        val slackFloorCap = floor(safeWakingFree * (1.0 - clampedSlackRatio) + 1e-9).toInt()
        if (clampedSlackRatio > 0.0) {
            val pct = (clampedSlackRatio * 100).toInt()
            reasons += "强制留白底线：保留 ≥$pct% 清醒留白，剩余时段排程上限 ${slackFloorCap}m"
        }

        // Remaining-horizon cap constrained by slack floor (covers futureLocked + newlyScheduled)
        var remainingCap = (slackFloorCap - safeFutureLocked).coerceAtLeast(0)

        // Daily cumulative cap (covers pastCompleted + futureLocked + newlyScheduled)
        var dailyTotalCap = slackFloorCap + safePastCompleted

        // 2. Optional historical sustainable daily cap (passed in from Stage 2 calibration if available)
        if (historicalSustainableCap != null && historicalSustainableCap > 0 && historicalSustainableCap < dailyTotalCap) {
            dailyTotalCap = historicalSustainableCap
            reasons += "结合历史可持续负荷基线，今日总上限收紧至 ${historicalSustainableCap}m"
        }

        // 3. Optional fresh sleep deficit adjustment (strictly NO penalty when null or <= 0)
        if (sleepDeficitHours != null && sleepDeficitHours > 0.0) {
            val reductionRatio = (sleepDeficitHours * SLEEP_DEFICIT_FACTOR_PER_HOUR)
                .coerceAtMost(MAX_SLEEP_DEFICIT_REDUCTION)
            val sleepAdjusted = floor(dailyTotalCap * (1.0 - reductionRatio) + 1e-9).toInt()
            if (sleepAdjusted < dailyTotalCap) {
                dailyTotalCap = sleepAdjusted
                reasons += "近期睡眠不足 %.1f 小时，适度下调今日负荷上限至 %dm".format(sleepDeficitHours, dailyTotalCap)
            }
        }

        // 4. Caution or user recovery mode tightening
        if (cautionMode) {
            val cautionTarget = if (cautionMaxMinutes != null && cautionMaxMinutes >= 0) {
                cautionMaxMinutes
            } else {
                floor(dailyTotalCap * CAUTION_MULTIPLIER + 1e-9).toInt()
            }
            if (cautionTarget < dailyTotalCap) {
                dailyTotalCap = cautionTarget
            }
            reasons += "谨慎/恢复模式生效：负荷上限收紧至 ${dailyTotalCap}m，并禁排高强度任务"
        }

        val effectiveDailyCap = dailyTotalCap.coerceAtLeast(0)
        val remainingFromDailyCap = (effectiveDailyCap - safePastCompleted - safeFutureLocked).coerceAtLeast(0)
        remainingCap = minOf(remainingCap, remainingFromDailyCap).coerceAtLeast(0)

        return LoadCapResult(
            effectiveDailyCapMinutes = effectiveDailyCap,
            remainingSchedulableCapMinutes = remainingCap,
            slackFloorCapMinutes = slackFloorCap,
            wakingFreeMinutes = safeWakingFree,
            lockedLoadMinutes = safeFutureLocked + safePastCompleted,
            reasons = reasons,
        )
    }
}
