package com.project011.lifehealthplanner.domain.calibration

import com.project011.lifehealthplanner.domain.health.HealthMeasurement
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthNormalizationPolicy
import com.project011.lifehealthplanner.domain.planner.EnergyProfile
import com.project011.lifehealthplanner.domain.planner.SlotPreference
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

object DailyRegimeTag {
    const val NORMAL = "NORMAL"
    const val TRAVEL = "TRAVEL"
    const val ILLNESS = "ILLNESS"
    const val EXAM_CRUNCH = "EXAM_CRUNCH"
    const val REST_DAY = "REST_DAY"

    val ALL: List<String> = listOf(NORMAL, REST_DAY, TRAVEL, ILLNESS, EXAM_CRUNCH)

    fun isAbnormal(tag: String?): Boolean = when (tag?.trim()?.uppercase()) {
        TRAVEL, ILLNESS, EXAM_CRUNCH, REST_DAY -> true
        else -> false
    }

    fun label(tag: String?): String = when (tag?.trim()?.uppercase()) {
        REST_DAY -> "休息恢复日"
        TRAVEL -> "出差/外出"
        ILLNESS -> "身体不适"
        EXAM_CRUNCH -> "考试/高压冲刺"
        else -> "正常状态"
    }
}

object DailyEnergyLevel {
    const val LOW = "LOW"
    const val MEDIUM = "MEDIUM"
    const val HIGH = "HIGH"

    fun normalizeNullable(raw: String?): String? = when (raw?.trim()?.uppercase()) {
        LOW -> LOW
        MEDIUM -> MEDIUM
        HIGH -> HIGH
        else -> null
    }

    fun label(raw: String?): String = when (normalizeNullable(raw)) {
        LOW -> "偏低"
        MEDIUM -> "适中"
        HIGH -> "充沛"
        else -> "未记录"
    }
}

object CalibrationStatType {
    const val DURATION_RATIO = "DURATION_RATIO"
    const val SLOT_LIFT = "SLOT_LIFT"
    const val DENSITY_CURVE = "DENSITY_CURVE"
}

enum class DurationBucket {
    SHORT,   // <= 30 min
    MEDIUM,  // 31..60 min
    LONG,    // > 60 min
    ;

    companion object {
        fun of(estimatedMinutes: Int): DurationBucket = when {
            estimatedMinutes <= 30 -> SHORT
            estimatedMinutes <= 60 -> MEDIUM
            else -> LONG
        }
    }
}

/** Pure domain observation joined from `completion_ledger` + `plan_items`. */
data class CalibrationObservation(
    val operationId: String,
    val planItemId: String,
    val commitmentId: String? = null,
    val goalId: String? = null,
    val domain: String,
    val actionType: String, // COMPLETE / PARTIAL / SKIP / POSTPONE
    val estimatedMinutes: Int,
    val actualMinutes: Int? = null,
    val slot: SlotPreference,
    val energyDemand: String = "medium", // low / medium / high
    val effectiveDate: LocalDate,
    val deferralReason: String? = null,
    val difficulty: Int? = null, // strictly nullable (T7)
    val energy: Int? = null,     // strictly nullable (T7)
    val createdAtMs: Long = 0L,
    val isRevoked: Boolean = false,
)

data class DailyReviewRecord(
    val logicalDate: LocalDate,
    val overallEnergy: String? = null,
    val regimeTag: String = DailyRegimeTag.NORMAL,
    val note: String = "",
)

data class DailyLoadObservation(
    val logicalDate: LocalDate,
    val plannedMinutes: Int,
    val wakingFreeMinutes: Int,
    val completedMinutes: Int,
    val forcedPostponeCount: Int,
    val totalActionCount: Int,
)

data class GoalDeclaration(
    val goalId: String,
    val domain: String,
    val title: String,
    val declaredPriority: Int,
    val status: String = "active",
)

data class CategoryResetCutoff(
    val statKey: String,
    val resetAtMs: Long,
)

enum class CalibrationMaturity {
    COLD_START,
    ACTIVE,
}

data class DurationCalibrationEstimate(
    val statKey: String,
    val categoryKey: String,
    val posteriorRatio: Double,
    val effectiveSampleSize: Double,
    val rawObservationCount: Int,
    val censoredCount: Int,
    val onEstimateCompletionRate: Double,
    val rightCensoredP75Ratio: Double,
    val maturity: CalibrationMaturity,
    val evidenceSummary: String,
) {
    /** Recommended calibrated duration only when $N_{\text{eff}} \ge 5$, else unchanged estimate. */
    fun recommendedMinutes(estimatedMinutes: Int): Int {
        if (maturity != CalibrationMaturity.ACTIVE) return estimatedMinutes
        return (estimatedMinutes * posteriorRatio).roundToInt().coerceAtLeast(15)
    }
}

data class SlotLiftEstimate(
    val slot: SlotPreference,
    val statKey: String,
    val stratifiedLift: Double,
    val naiveCompletionRate: Double,
    val weightedSampleWeight: Double,
    val observationCount: Int,
    val summary: String,
)

data class DensityBucketStat(
    val bucketKey: String,
    val label: String,
    val dayCount: Int,
    val avgCompletedMinutes: Double,
    val avgForcedPostponeRate: Double,
    val isSweetSpot: Boolean,
)

data class DeferralAttributionItem(
    val reasonKey: String,
    val label: String,
    val count: Int,
    val share: Double,
    val guidance: String,
)

data class SleepEnergyCorrelationSummary(
    val pairedDays: Int,
    val windowDays: Int,
    val lowSleepThresholdHours: Double,
    val lowSleepDays: Int,
    val lowSleepHighEnergyShare: Double?,
    val adequateSleepDays: Int,
    val adequateSleepHighEnergyShare: Double?,
    val summary: String,
    val nonCausalDisclaimer: String,
)

data class GoalPreferenceMirror(
    val goalId: String,
    val title: String,
    val domain: String,
    val declaredPriority: Int,
    val revealedMinutes: Int,
    val completedCount: Int,
    val lowPriorityDeferralCount: Int,
    val alignmentNote: String,
)

data class AnomalyPeriodPrompt(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val consecutiveDays: Int,
    val recentCompletionRate: Double,
    val baselineCompletionRate: Double,
    val dropPercent: Double,
    val message: String,
)

data class CalibrationStatSnapshot(
    val statKey: String,
    val statType: String,
    val posteriorValue: Double,
    val effectiveSampleSize: Double,
    val censoredCount: Int,
    val lastComputedAt: Long,
    val isUserReset: Boolean,
)

data class CalibrationReport(
    val computedAtDate: LocalDate,
    val globalDurationRatio: Double,
    val durationEstimates: List<DurationCalibrationEstimate>,
    val slotLifts: List<SlotLiftEstimate>,
    val densityCurve: List<DensityBucketStat>,
    val sustainableDailyMinutes: Int?,
    val deferralAttributions: List<DeferralAttributionItem>,
    val sleepEnergyCorrelation: SleepEnergyCorrelationSummary?,
    val goalPreferenceMirrors: List<GoalPreferenceMirror>,
    val anomalyPeriodPrompt: AnomalyPeriodPrompt?,
    val nullEnergyProtectedCount: Int,
    val persistedStats: List<CalibrationStatSnapshot>,
) {
    /**
     * Gentle reversible energy profile nudge derived ONLY from stratified residual slot lift
     * (never hard-disables any slot, bounded within [0.25, 1.00]).
     */
    fun toCalibratedEnergyProfile(base: EnergyProfile = EnergyProfile.DEFAULT): EnergyProfile {
        val bySlot = slotLifts.associateBy { it.slot }
        fun nudge(defaultVal: Double, slot: SlotPreference): Double {
            val lift = bySlot[slot] ?: return defaultVal
            if (lift.weightedSampleWeight < 5.0) return defaultVal
            return (defaultVal + lift.stratifiedLift.coerceIn(-0.20, 0.20)).coerceIn(0.25, 1.00)
        }
        return EnergyProfile(
            morningLevel = nudge(base.morningLevel, SlotPreference.MORNING),
            afternoonLevel = nudge(base.afternoonLevel, SlotPreference.AFTERNOON),
            eveningLevel = nudge(base.eveningLevel, SlotPreference.EVENING),
        )
    }

    fun durationEstimateForDomain(domain: String): DurationCalibrationEstimate? =
        durationEstimates.firstOrNull { it.categoryKey.equals(domain, ignoreCase = true) }
}

/**
 * Pure Kotlin local statistical calibration engine (zero ML/RL, zero cloud, zero Android SDK).
 *
 * Implements V2.1-Locked Section 4.1–4.2 + F5:
 * 1. Hierarchical Empirical-Bayes duration shrinkage ($n_0=5$, half-life $H=45$d, Huber $[0.4, 2.5]$,
 *    clamp $[0.75, 1.50]$, cold-start gate $N_{\text{eff}} \ge 5$) + right-censoring survival defense.
 * 2. Stratified Residual `SlotLift(s)` ($n_0^{\text{slot}} = 10$) eliminating selection bias (T8)
 *    with natural exponential decay back to 0 when a slot is unused (anti-feedback-loop).
 * 3. Density-Completion curve & personal sustainable daily load sweet spot.
 * 4. Deferral attribution distribution (excluding NULL).
 * 5. Sleep-Energy non-causal observational correlation (strictly with sample counts & disclaimer).
 * 6. Declared vs Revealed preference mirror card.
 * 7. F5 automatic 5-day anomaly-period gentle detection + per-category 1-tap reset.
 * 8. T7 invariant: NULL energy/difficulty are NEVER coerced to 1 and NEVER reduce load cap.
 */
object BayesianCalibrationEngine {
    const val COLD_START_PRIOR_RATIO: Double = 1.10
    const val PRIOR_STRENGTH_N0: Double = 5.0
    const val SLOT_PRIOR_STRENGTH_N0: Double = 10.0
    const val HALF_LIFE_DAYS: Double = 45.0
    const val MIN_EFFECTIVE_SAMPLES: Double = 5.0
    const val RATIO_CLAMP_MIN: Double = 0.75
    const val RATIO_CLAMP_MAX: Double = 1.50
    const val HUBER_MIN: Double = 0.40
    const val HUBER_MAX: Double = 2.50
    const val ANOMALY_CONSECUTIVE_DAYS: Int = 5
    const val ANOMALY_DROP_THRESHOLD: Double = 0.40
    const val LOW_SLEEP_THRESHOLD_HOURS: Double = 6.5

    fun timeDecayWeight(daysAgo: Long, halfLifeDays: Double = HALF_LIFE_DAYS): Double {
        val delta = daysAgo.coerceAtLeast(0L).toDouble()
        return 2.0.pow(-delta / halfLifeDays)
    }

    fun huberRatio(rawRatio: Double): Double = rawRatio.coerceIn(HUBER_MIN, HUBER_MAX)

    fun evaluate(
        observations: List<CalibrationObservation>,
        dailyReviews: List<DailyReviewRecord> = emptyList(),
        dailyLoads: List<DailyLoadObservation> = emptyList(),
        healthMeasurements: List<HealthMeasurement> = emptyList(),
        goals: List<GoalDeclaration> = emptyList(),
        resetCutoffs: Map<String, Long> = emptyMap(),
        today: LocalDate = LocalDate.now(),
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CalibrationReport {
        val reviewByDate = dailyReviews.associateBy { it.logicalDate }
        val abnormalDates = dailyReviews
            .filter { DailyRegimeTag.isAbnormal(it.regimeTag) }
            .mapTo(HashSet()) { it.logicalDate }

        val activeObs = observations.filterNot { it.isRevoked }
        val normalObs = activeObs.filter { it.effectiveDate !in abnormalDates }
        val nullEnergyCount = activeObs.count { it.energy == null && it.difficulty == null }

        // 1. Hierarchical Empirical-Bayes duration calibration (global prior -> per-domain posterior)
        val globalPrior = computeGlobalDurationPrior(normalObs, today, resetCutoffs["dur:global"])
        val durationEstimates = computeDomainDurationEstimates(
            normalObs = normalObs,
            globalPrior = globalPrior,
            today = today,
            resetCutoffs = resetCutoffs,
        )

        // 2. Stratified Residual Slot Lift (T8 anti-selection-bias + anti-feedback-loop decay)
        val slotLifts = computeStratifiedSlotLifts(
            normalObs = normalObs,
            today = today,
            resetCutoffs = resetCutoffs,
        )

        // 3. Plan density completion curve & sustainable daily cap
        val (densityCurve, sustainableCap) = computeDensityCurve(
            dailyLoads = dailyLoads.filter { it.logicalDate !in abnormalDates },
            resetCutoffMs = resetCutoffs["density:all"],
        )

        // 4. Deferral attribution distribution
        val deferralAttributions = computeDeferralAttributions(activeObs)

        // 5. Sleep-Energy non-causal observational correlation (30-day window)
        val sleepEnergy = computeSleepEnergyCorrelation(
            dailyReviews = dailyReviews,
            healthMeasurements = healthMeasurements,
            today = today,
            windowDays = 30,
        )

        // 6. Declared vs Revealed preference mirror (last 30 days)
        val goalMirrors = computeGoalPreferenceMirrors(
            goals = goals,
            observations = activeObs,
            today = today,
            windowDays = 30,
        )

        // 7. F5 automatic 5-day anomaly detection on untagged recent days
        val anomalyPrompt = detectAnomalyPeriod(
            observations = activeObs,
            dailyLoads = dailyLoads,
            reviewByDate = reviewByDate,
            today = today,
        )

        val persistedStats = buildList {
            durationEstimates.forEach { est ->
                add(
                    CalibrationStatSnapshot(
                        statKey = est.statKey,
                        statType = CalibrationStatType.DURATION_RATIO,
                        posteriorValue = est.posteriorRatio,
                        effectiveSampleSize = est.effectiveSampleSize,
                        censoredCount = est.censoredCount,
                        lastComputedAt = nowEpochMs,
                        isUserReset = resetCutoffs.containsKey(est.statKey),
                    ),
                )
            }
            slotLifts.forEach { slot ->
                add(
                    CalibrationStatSnapshot(
                        statKey = slot.statKey,
                        statType = CalibrationStatType.SLOT_LIFT,
                        posteriorValue = slot.stratifiedLift,
                        effectiveSampleSize = slot.weightedSampleWeight,
                        censoredCount = 0,
                        lastComputedAt = nowEpochMs,
                        isUserReset = resetCutoffs.containsKey(slot.statKey),
                    ),
                )
            }
            densityCurve.forEach { bucket ->
                add(
                    CalibrationStatSnapshot(
                        statKey = "density:${bucket.bucketKey}",
                        statType = CalibrationStatType.DENSITY_CURVE,
                        posteriorValue = bucket.avgCompletedMinutes,
                        effectiveSampleSize = bucket.dayCount.toDouble(),
                        censoredCount = 0,
                        lastComputedAt = nowEpochMs,
                        isUserReset = resetCutoffs.containsKey("density:${bucket.bucketKey}"),
                    ),
                )
            }
        }

        return CalibrationReport(
            computedAtDate = today,
            globalDurationRatio = globalPrior,
            durationEstimates = durationEstimates,
            slotLifts = slotLifts,
            densityCurve = densityCurve,
            sustainableDailyMinutes = sustainableCap,
            deferralAttributions = deferralAttributions,
            sleepEnergyCorrelation = sleepEnergy,
            goalPreferenceMirrors = goalMirrors,
            anomalyPeriodPrompt = anomalyPrompt,
            nullEnergyProtectedCount = nullEnergyCount,
            persistedStats = persistedStats,
        )
    }

    private fun computeGlobalDurationPrior(
        normalObs: List<CalibrationObservation>,
        today: LocalDate,
        resetAfterMs: Long?,
    ): Double {
        var weightedSum = 0.0
        var weightTotal = 0.0
        for (obs in normalObs) {
            if (resetAfterMs != null && obs.createdAtMs <= resetAfterMs) continue
            if (!obs.actionType.equals("COMPLETE", ignoreCase = true)) continue
            val actual = obs.actualMinutes ?: continue
            if (actual <= 0 || obs.estimatedMinutes <= 0) continue
            val daysAgo = ChronoUnit.DAYS.between(obs.effectiveDate, today).coerceAtLeast(0L)
            val w = timeDecayWeight(daysAgo)
            val r = huberRatio(actual.toDouble() / obs.estimatedMinutes.toDouble())
            weightedSum += w * r
            weightTotal += w
        }
        val shrunk = (PRIOR_STRENGTH_N0 * COLD_START_PRIOR_RATIO + weightedSum) /
            (PRIOR_STRENGTH_N0 + weightTotal)
        return shrunk.coerceIn(RATIO_CLAMP_MIN, RATIO_CLAMP_MAX)
    }

    private fun computeDomainDurationEstimates(
        normalObs: List<CalibrationObservation>,
        globalPrior: Double,
        today: LocalDate,
        resetCutoffs: Map<String, Long>,
    ): List<DurationCalibrationEstimate> {
        val grouped = normalObs.groupBy { it.domain.trim().lowercase().ifBlank { "general" } }
        return grouped.entries.mapNotNull { (domain, entries) ->
            val statKey = "dur:$domain"
            val resetAfterMs = resetCutoffs[statKey]
            val eligible = if (resetAfterMs != null) {
                entries.filter { it.createdAtMs > resetAfterMs }
            } else {
                entries
            }

            var sumW = 0.0
            var sumW2 = 0.0
            var sumWR = 0.0
            var rawCompleteCount = 0
            var censoredCount = 0
            var onEstimateWeight = 0.0
            var totalOutcomeWeight = 0.0
            val survivalRatios = mutableListOf<Pair<Double, Double>>() // (ratioLowerOrExact, weight)

            for (obs in eligible) {
                if (obs.estimatedMinutes <= 0) continue
                val daysAgo = ChronoUnit.DAYS.between(obs.effectiveDate, today).coerceAtLeast(0L)
                val w = timeDecayWeight(daysAgo)
                val action = obs.actionType.trim().uppercase()

                when {
                    action == "COMPLETE" && obs.actualMinutes != null && obs.actualMinutes > 0 -> {
                        val rawRatio = obs.actualMinutes.toDouble() / obs.estimatedMinutes.toDouble()
                        val clipped = huberRatio(rawRatio)
                        sumW += w
                        sumW2 += w * w
                        sumWR += w * clipped
                        rawCompleteCount++
                        totalOutcomeWeight += w
                        if (rawRatio <= 1.15) onEstimateWeight += w
                        survivalRatios += clipped to w
                    }
                    action == "PARTIAL" || (
                        (action == "POSTPONE" || action == "SKIP") &&
                            obs.deferralReason.equals("too_hard", ignoreCase = true)
                        ) -> {
                        // Right-censored observation (T > t_spent): prevents survivor bias underestimation!
                        censoredCount++
                        totalOutcomeWeight += w
                        val spentRatio = if (obs.actualMinutes != null && obs.actualMinutes > 0) {
                            (obs.actualMinutes.toDouble() / obs.estimatedMinutes.toDouble()).coerceAtLeast(1.0)
                        } else {
                            1.25
                        }
                        val adjustedLowerBound = huberRatio(maxOf(1.25, spentRatio * 1.25))
                        // Contribute gently (half-weight) to posterior & full lower-bound to P75 survival
                        val censorW = w * 0.5
                        sumW += censorW
                        sumW2 += censorW * censorW
                        sumWR += censorW * adjustedLowerBound
                        survivalRatios += adjustedLowerBound to w
                    }
                }
            }

            if (rawCompleteCount == 0 && censoredCount == 0) return@mapNotNull null

            val nEff = if (sumW2 > 0.0) (sumW * sumW) / sumW2 else 0.0
            val posterior = (
                (PRIOR_STRENGTH_N0 * globalPrior + sumWR) / (PRIOR_STRENGTH_N0 + sumW)
                ).coerceIn(RATIO_CLAMP_MIN, RATIO_CLAMP_MAX)
            val maturity = if (nEff >= MIN_EFFECTIVE_SAMPLES) {
                CalibrationMaturity.ACTIVE
            } else {
                CalibrationMaturity.COLD_START
            }
            val onEstRate = if (totalOutcomeWeight > 0.0) onEstimateWeight / totalOutcomeWeight else 1.0
            val p75 = weightedQuantile(survivalRatios, 0.75)?.coerceIn(RATIO_CLAMP_MIN, RATIO_CLAMP_MAX)
                ?: posterior

            val deltaPct = ((posterior - 1.0) * 100.0).roundToInt()
            val directionText = when {
                deltaPct > 3 -> "比预估长 $deltaPct%"
                deltaPct < -3 -> "比预估短 ${abs(deltaPct)}%"
                else -> "与预估基本吻合"
            }
            val censorNote = if (censoredCount > 0) "，含 $censoredCount 次超时/部分右删失" else ""
            val summary = if (maturity == CalibrationMaturity.ACTIVE) {
                "近 ${rawCompleteCount + censoredCount} 次记录有效样本 ${"%.1f".format(nEff)}，耗时$directionText（系数 ${"%.2f".format(posterior)}x$censorNote）"
            } else {
                "冷启动观察中（有效样本 ${"%.1f".format(nEff)} / ${MIN_EFFECTIVE_SAMPLES.toInt()}，暂不自动修改建议时长）"
            }

            DurationCalibrationEstimate(
                statKey = statKey,
                categoryKey = domain,
                posteriorRatio = posterior,
                effectiveSampleSize = nEff,
                rawObservationCount = rawCompleteCount,
                censoredCount = censoredCount,
                onEstimateCompletionRate = onEstRate,
                rightCensoredP75Ratio = p75,
                maturity = maturity,
                evidenceSummary = summary,
            )
        }.sortedByDescending { it.effectiveSampleSize }
    }

    private fun computeStratifiedSlotLifts(
        normalObs: List<CalibrationObservation>,
        today: LocalDate,
        resetCutoffs: Map<String, Long>,
    ): List<SlotLiftEstimate> {
        data class StratumKey(
            val domain: String,
            val durationBucket: DurationBucket,
            val energyDemand: String,
        )

        val validSlots = listOf(SlotPreference.MORNING, SlotPreference.AFTERNOON, SlotPreference.EVENING)
        val slotObs = normalObs.filter { it.slot in validSlots }

        fun outcomeScore(actionType: String): Double? = when (actionType.trim().uppercase()) {
            "COMPLETE" -> 1.0
            "PARTIAL" -> 0.5
            "SKIP", "POSTPONE" -> 0.0
            else -> null
        }

        // Compute stratum baselines p_hat_stratum using time-decayed weights
        val stratumNum = HashMap<StratumKey, Double>()
        val stratumDen = HashMap<StratumKey, Double>()
        val prepared = mutableListOf<Triple<CalibrationObservation, Double, Double>>() // (obs, w, y)

        for (obs in slotObs) {
            val slotKey = "slot:${obs.slot.name}"
            val resetAfterMs = resetCutoffs[slotKey]
            if (resetAfterMs != null && obs.createdAtMs <= resetAfterMs) continue
            val y = outcomeScore(obs.actionType) ?: continue
            val daysAgo = ChronoUnit.DAYS.between(obs.effectiveDate, today).coerceAtLeast(0L)
            val w = timeDecayWeight(daysAgo)
            val key = StratumKey(
                domain = obs.domain.trim().lowercase(),
                durationBucket = DurationBucket.of(obs.estimatedMinutes),
                energyDemand = obs.energyDemand.trim().lowercase(),
            )
            stratumNum[key] = (stratumNum[key] ?: 0.0) + w * y
            stratumDen[key] = (stratumDen[key] ?: 0.0) + w
            prepared += Triple(obs, w, y)
        }

        val stratumBaseline = HashMap<StratumKey, Double>(stratumDen.size * 2)
        for ((k, den) in stratumDen) {
            stratumBaseline[k] = if (den > 0.0) (stratumNum[k] ?: 0.0) / den else 0.5
        }

        return validSlots.map { slot ->
            var residualSum = 0.0
            var weightSum = 0.0
            var naiveY = 0.0
            var count = 0

            for ((obs, w, y) in prepared) {
                if (obs.slot != slot) continue
                val key = StratumKey(
                    domain = obs.domain.trim().lowercase(),
                    durationBucket = DurationBucket.of(obs.estimatedMinutes),
                    energyDemand = obs.energyDemand.trim().lowercase(),
                )
                val pStratum = stratumBaseline[key] ?: 0.5
                residualSum += w * (y - pStratum)
                weightSum += w
                naiveY += y
                count++
            }

            // Anti-feedback-loop: as weightSum decays -> 0, SlotLift naturally regresses toward 0.0
            val lift = residualSum / (weightSum + SLOT_PRIOR_STRENGTH_N0)
            val naiveRate = if (count > 0) naiveY / count.toDouble() else 0.0
            val liftPct = (lift * 100.0).roundToInt()
            val summary = when {
                count == 0 -> "${slot.displayLabel()}暂无足够样本（权重自然归零）"
                abs(liftPct) <= 3 -> "${slot.displayLabel()}同难度分层残差 ${"%+d".format(liftPct)}%（与均值基本一致）"
                liftPct > 0 -> "${slot.displayLabel()}同难度分层残差 +$liftPct%（轻度正向偏好）"
                else -> "${slot.displayLabel()}同难度分层残差 $liftPct%（仅作软排序参考，永不禁用）"
            }

            SlotLiftEstimate(
                slot = slot,
                statKey = "slot:${slot.name}",
                stratifiedLift = lift,
                naiveCompletionRate = naiveRate,
                weightedSampleWeight = weightSum,
                observationCount = count,
                summary = summary,
            )
        }
    }

    private fun computeDensityCurve(
        dailyLoads: List<DailyLoadObservation>,
        resetCutoffMs: Long?,
    ): Pair<List<DensityBucketStat>, Int?> {
        val valid = dailyLoads.filter { it.wakingFreeMinutes > 0 && it.plannedMinutes > 0 }
        if (valid.isEmpty()) return emptyList<DensityBucketStat>() to null

        data class BucketDef(val key: String, val label: String, val predicate: (Double) -> Boolean)
        val defs = listOf(
            BucketDef("lt40", "<40% 轻量", { it < 0.40 }),
            BucketDef("40-65", "40–65% 适中", { it >= 0.40 && it < 0.65 }),
            BucketDef("65-80", "65–80% 饱满", { it >= 0.65 && it <= 0.80 }),
            BucketDef("gt80", ">80% 过载", { it > 0.80 }),
        )

        val rawStats = defs.map { def ->
            val days = valid.filter { def.predicate(it.plannedMinutes.toDouble() / it.wakingFreeMinutes.toDouble()) }
            val avgCompleted = if (days.isNotEmpty()) days.map { it.completedMinutes }.average() else 0.0
            val avgPostpone = if (days.isNotEmpty()) {
                days.map {
                    if (it.totalActionCount > 0) it.forcedPostponeCount.toDouble() / it.totalActionCount else 0.0
                }.average()
            } else {
                0.0
            }
            DensityBucketStat(
                bucketKey = def.key,
                label = def.label,
                dayCount = days.size,
                avgCompletedMinutes = avgCompleted,
                avgForcedPostponeRate = avgPostpone,
                isSweetSpot = false,
            )
        }

        // Identify sweet spot only when we have at least 5 qualifying normal days overall
        val sweetKey = if (valid.size >= 5) {
            rawStats
                .filter { it.dayCount >= 2 }
                .maxByOrNull { it.avgCompletedMinutes * (1.0 - 0.5 * it.avgForcedPostponeRate) }
                ?.bucketKey
        } else {
            null
        }

        val finalStats = rawStats.map { it.copy(isSweetSpot = it.bucketKey == sweetKey) }
        val sweetCap = if (sweetKey != null && resetCutoffMs == null) {
            val sweetDays = valid.filter {
                val ratio = it.plannedMinutes.toDouble() / it.wakingFreeMinutes.toDouble()
                defs.first { d -> d.key == sweetKey }.predicate(ratio)
            }
            sweetDays.map { it.completedMinutes }.average().roundToInt().coerceIn(60, 480)
        } else {
            null
        }
        return finalStats to sweetCap
    }

    private fun computeDeferralAttributions(
        activeObs: List<CalibrationObservation>,
    ): List<DeferralAttributionItem> {
        val attributed = activeObs.mapNotNull { it.deferralReason?.trim()?.lowercase()?.takeIf(String::isNotBlank) }
        if (attributed.isEmpty()) return emptyList()
        val total = attributed.size.toDouble()
        return attributed
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { (key, count) ->
                val (label, guidance) = when (key) {
                    "interrupted" -> "临时打断" to "外因打断为主，建议增大日内缓冲与留白，不必苛责自控力"
                    "too_hard" -> "估太短太难" to "估时偏乐观或任务粒度过大，建议调高时长系数或开启拆分"
                    "low_energy" -> "没精力" to "精力瓶颈为主，建议结合睡眠情况降低当日负荷或换低能耗槽"
                    "low_priority" -> "不重要了" to "价值优先级发生变化，建议在「承诺」中重新审视该目标是否应降级或归档"
                    else -> key to "已记录归因供复盘参考"
                }
                DeferralAttributionItem(
                    reasonKey = key,
                    label = label,
                    count = count,
                    share = count / total,
                    guidance = guidance,
                )
            }
    }

    private fun computeSleepEnergyCorrelation(
        dailyReviews: List<DailyReviewRecord>,
        healthMeasurements: List<HealthMeasurement>,
        today: LocalDate,
        windowDays: Int,
    ): SleepEnergyCorrelationSummary? {
        val startDate = today.minusDays((windowDays - 1).toLong())
        val energyByDate = dailyReviews
            .filter {
                !it.logicalDate.isBefore(startDate) &&
                    !it.logicalDate.isAfter(today) &&
                    DailyEnergyLevel.normalizeNullable(it.overallEnergy) != null
            }
            .associate { it.logicalDate.toString() to DailyEnergyLevel.normalizeNullable(it.overallEnergy)!! }

        if (energyByDate.isEmpty()) return null

        val sleepTrend = HealthNormalizationPolicy.buildDailyTrend(
            records = healthMeasurements,
            kind = HealthMetricKind.SLEEP,
            endDate = today,
            days = windowDays,
        )
        val paired = sleepTrend.mapNotNull { point ->
            val energy = energyByDate[point.logicalDate] ?: return@mapNotNull null
            point.value to energy
        }
        if (paired.size < 3) return null

        val lowGroup = paired.filter { it.first < LOW_SLEEP_THRESHOLD_HOURS }
        val okGroup = paired.filter { it.first >= LOW_SLEEP_THRESHOLD_HOURS }
        val lowHighShare = if (lowGroup.isNotEmpty()) {
            lowGroup.count { it.second == DailyEnergyLevel.HIGH }.toDouble() / lowGroup.size
        } else null
        val okHighShare = if (okGroup.isNotEmpty()) {
            okGroup.count { it.second == DailyEnergyLevel.HIGH }.toDouble() / okGroup.size
        } else null

        val lowPart = if (lowHighShare != null) {
            "在 ${lowGroup.size} 个睡眠 < ${LOW_SLEEP_THRESHOLD_HOURS}h 的记录日中，高精力占比 ${(lowHighShare * 100).roundToInt()}%"
        } else {
            "暂无睡眠 < ${LOW_SLEEP_THRESHOLD_HOURS}h 的记录日"
        }
        val okPart = if (okHighShare != null) {
            "其余 ${okGroup.size} 个睡眠 ≥ ${LOW_SLEEP_THRESHOLD_HOURS}h 记录日高精力占比 ${(okHighShare * 100).roundToInt()}%"
        } else {
            "其余睡眠充足样本不足"
        }

        return SleepEnergyCorrelationSummary(
            pairedDays = paired.size,
            windowDays = windowDays,
            lowSleepThresholdHours = LOW_SLEEP_THRESHOLD_HOURS,
            lowSleepDays = lowGroup.size,
            lowSleepHighEnergyShare = lowHighShare,
            adequateSleepDays = okGroup.size,
            adequateSleepHighEnergyShare = okHighShare,
            summary = "近 $windowDays 天共配对 ${paired.size} 天：$lowPart；$okPart。",
            nonCausalDisclaimer = "仅展示历史同步关联统计，可能受工作压力、日程密度等第三方因素混淆，不构成因果结论。",
        )
    }

    private fun computeGoalPreferenceMirrors(
        goals: List<GoalDeclaration>,
        observations: List<CalibrationObservation>,
        today: LocalDate,
        windowDays: Int,
    ): List<GoalPreferenceMirror> {
        val startDate = today.minusDays((windowDays - 1).toLong())
        val recent = observations.filter { !it.effectiveDate.isBefore(startDate) && !it.effectiveDate.isAfter(today) }

        return goals.filter { it.status.equals("active", ignoreCase = true) }.map { goal ->
            val matched = recent.filter { obs ->
                obs.goalId == goal.goalId ||
                    (obs.goalId == null && obs.domain.equals(goal.domain, ignoreCase = true))
            }
            val completedMins = matched
                .filter { it.actionType.equals("COMPLETE", true) || it.actionType.equals("PARTIAL", true) }
                .sumOf { it.actualMinutes ?: it.estimatedMinutes }
            val completedCount = matched.count { it.actionType.equals("COMPLETE", true) }
            val lowPrioDeferrals = matched.count {
                (it.actionType.equals("POSTPONE", true) || it.actionType.equals("SKIP", true)) &&
                    it.deferralReason.equals("low_priority", true)
            }
            val note = when {
                goal.declaredPriority >= 4 && completedMins == 0 && lowPrioDeferrals >= 2 ->
                    "声明为高优先（P${goal.declaredPriority}），但近 $windowDays 天多次因「不重要了」延期，可按需自行决定是否调低优先级或拆小"
                goal.declaredPriority >= 4 && completedMins == 0 ->
                    "声明为高优先（P${goal.declaredPriority}），近 $windowDays 天尚无实际投入记录，仅作温和镜像参考"
                goal.declaredPriority <= 2 && completedMins >= 120 ->
                    "声明优先级为 P${goal.declaredPriority}，但实际投入了 $completedMins 分钟，说明你现实中很重视这项"
                else ->
                    "声明 P${goal.declaredPriority} · 近 $windowDays 天实际投入 $completedMins 分钟（完成 $completedCount 次）"
            }
            GoalPreferenceMirror(
                goalId = goal.goalId,
                title = goal.title,
                domain = goal.domain,
                declaredPriority = goal.declaredPriority,
                revealedMinutes = completedMins,
                completedCount = completedCount,
                lowPriorityDeferralCount = lowPrioDeferrals,
                alignmentNote = note,
            )
        }.sortedByDescending { it.declaredPriority }
    }

    /**
     * F5 automatic anomaly-period gentle probe:
     * Detects when 5 consecutive active untagged days exhibit a >40% completion drop vs prior
     * normal baseline so the user can isolate an illness/travel/crunch spell before it drags down
     * normal-state calibration.
     */
    private fun detectAnomalyPeriod(
        observations: List<CalibrationObservation>,
        dailyLoads: List<DailyLoadObservation>,
        reviewByDate: Map<LocalDate, DailyReviewRecord>,
        today: LocalDate,
    ): AnomalyPeriodPrompt? {
        val byDate = observations
            .filter {
                val act = it.actionType.uppercase()
                act == "COMPLETE" || act == "PARTIAL" || act == "SKIP" || act == "POSTPONE"
            }
            .groupBy { it.effectiveDate }

        val dailyRates = byDate.entries
            .map { (date, list) ->
                val score = list.sumOf {
                    when (it.actionType.uppercase()) {
                        "COMPLETE" -> 1.0
                        "PARTIAL" -> 0.5
                        else -> 0.0
                    }
                } / list.size.toDouble()
                date to score
            }
            .filter { !it.first.isAfter(today) }
            .sortedBy { it.first }

        if (dailyRates.size < ANOMALY_CONSECUTIVE_DAYS + 3) return null

        val recentFive = dailyRates.takeLast(ANOMALY_CONSECUTIVE_DAYS)
        // If user already tagged any of these recent days as abnormal, no need to nag
        if (recentFive.any { DailyRegimeTag.isAbnormal(reviewByDate[it.first]?.regimeTag) }) {
            return null
        }
        // Require the 5 days to span at most 7 calendar days (recent consecutive active streak)
        val spanDays = ChronoUnit.DAYS.between(recentFive.first().first, recentFive.last().first)
        if (spanDays > 7L) return null

        val priorNormal = dailyRates
            .dropLast(ANOMALY_CONSECUTIVE_DAYS)
            .filterNot { DailyRegimeTag.isAbnormal(reviewByDate[it.first]?.regimeTag) }
        if (priorNormal.size < 3) return null

        val baselineRate = priorNormal.map { it.second }.average()
        val recentRate = recentFive.map { it.second }.average()
        if (baselineRate < 0.30) return null

        val relativeDrop = (baselineRate - recentRate) / baselineRate
        if (relativeDrop <= ANOMALY_DROP_THRESHOLD) return null

        // Also check whether every day in the recent 5 was below baseline
        val depressedDays = recentFive.count { it.second < baselineRate * 0.75 }
        if (depressedDays < 4) return null

        val dropPct = (relativeDrop * 100.0).roundToInt()
        return AnomalyPeriodPrompt(
            startDate = recentFive.first().first,
            endDate = recentFive.last().first,
            consecutiveDays = ANOMALY_CONSECUTIVE_DAYS,
            recentCompletionRate = recentRate,
            baselineCompletionRate = baselineRate,
            dropPercent = relativeDrop * 100.0,
            message = "近 $ANOMALY_CONSECUTIVE_DAYS 个活跃日完成率较常态下降约 $dropPct%，近期是否处于出差/生病/考试高压期？标记为异常周期后将不拉低常态能力校准。",
        )
    }

    private fun weightedQuantile(samples: List<Pair<Double, Double>>, q: Double): Double? {
        if (samples.isEmpty()) return null
        val sorted = samples.sortedBy { it.first }
        val totalW = sorted.sumOf { it.second }
        if (totalW <= 0.0) return null
        val target = totalW * q.coerceIn(0.0, 1.0)
        var acc = 0.0
        for ((value, w) in sorted) {
            acc += w
            if (acc >= target) return value
        }
        return sorted.last().first
    }
}
