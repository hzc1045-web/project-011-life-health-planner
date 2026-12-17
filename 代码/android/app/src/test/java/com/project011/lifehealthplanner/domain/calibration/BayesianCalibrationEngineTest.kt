package com.project011.lifehealthplanner.domain.calibration

import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurement
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.planner.SlotPreference
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BayesianCalibrationEngineTest {
    private val today = LocalDate.of(2026, 12, 17)

    // =========================================================================
    // T7: 10 consecutive one-tap completions with difficulty=NULL, energy=NULL
    //     stay NULL and NEVER trigger erroneous load downgrade.
    // =========================================================================
    @Test
    fun t7_tenConsecutiveOneTapCompletionsKeepEnergyNullAndNeverDowngrade() {
        val observations = (1..10).map { idx ->
            CalibrationObservation(
                operationId = "op-t7-$idx",
                planItemId = "item-$idx",
                domain = "learning",
                actionType = "COMPLETE",
                estimatedMinutes = 30,
                actualMinutes = 30,
                slot = SlotPreference.MORNING,
                energyDemand = "medium",
                effectiveDate = today.minusDays(idx.toLong()),
                difficulty = null,
                energy = null,
                createdAtMs = idx * 1_000L,
            )
        }

        val report = BayesianCalibrationEngine.evaluate(
            observations = observations,
            today = today,
        )
        assertEquals(10, report.nullEnergyProtectedCount)
        assertNull("Without density collapse, null energy must never fabricate low cap", report.sustainableDailyMinutes)
        val est = report.durationEstimateForDomain("learning")
        assertNotNull(est)
        assertEquals(CalibrationMaturity.ACTIVE, est!!.maturity)
        // With actual/est = 1.0 and prior 1.10 (n0=5), posterior is ~1.03, never distorted by null energy
        assertTrue("Posterior ratio should sit gently near 1.03, got ${est.posteriorRatio}", est.posteriorRatio in 0.98..1.08)
    }

    // =========================================================================
    // T8: 200 synthetic logs where true slot effect = 0, morning has mostly easy
    //     tasks and evening has mostly hard tasks. Naive comparison fabricates a
    //     large morning advantage, whereas Stratified Residual SlotLift stays ~0!
    // =========================================================================
    @Test
    fun t8_twoHundredConfoundedLogsEliminateSelectionBiasViaStratifiedResiduals() {
        val rng = Random(20261217L)
        val observations = mutableListOf<CalibrationObservation>()

        // True completion probabilities depend ONLY on difficulty stratum, NOT on time slot!
        // Easy stratum: p = 0.90; Hard stratum: p = 0.35.
        // Selection bias: 85% of morning tasks are easy; 85% of evening tasks are hard.
        for (i in 0 until 200) {
            val isMorning = i < 100
            val slot = if (isMorning) SlotPreference.MORNING else SlotPreference.EVENING
            val isEasy = if (isMorning) rng.nextDouble() < 0.85 else rng.nextDouble() < 0.15
            val trueProb = if (isEasy) 0.90 else 0.35
            val completed = rng.nextDouble() < trueProb

            observations += CalibrationObservation(
                operationId = "t8-$i",
                planItemId = "item-$i",
                domain = if (isEasy) "life" else "career",
                actionType = if (completed) "COMPLETE" else "POSTPONE",
                estimatedMinutes = if (isEasy) 25 else 75,
                actualMinutes = if (completed) (if (isEasy) 25 else 75) else null,
                slot = slot,
                energyDemand = if (isEasy) "low" else "high",
                effectiveDate = today.minusDays((i % 20).toLong()),
                createdAtMs = i * 1_000L,
            )
        }

        val report = BayesianCalibrationEngine.evaluate(observations = observations, today = today)
        val morning = report.slotLifts.first { it.slot == SlotPreference.MORNING }
        val evening = report.slotLifts.first { it.slot == SlotPreference.EVENING }

        val naiveGap = morning.naiveCompletionRate - evening.naiveCompletionRate
        assertTrue("Control check: naive gap should exceed +0.30 due to confounding, got $naiveGap", naiveGap > 0.30)
        assertTrue(
            "Stratified morning lift must stay close to 0 (no fabricated advantage), got ${morning.stratifiedLift}",
            abs(morning.stratifiedLift) < 0.05,
        )
        assertTrue(
            "Stratified evening lift must stay close to 0, got ${evening.stratifiedLift}",
            abs(evening.stratifiedLift) < 0.05,
        )
    }

    // =========================================================================
    // 180-Day Regime Shift Drift + Cold-Start Gate (N_eff < 5) + Right Censoring
    // + Huber Outlier Defense + Anti-Feedback-Loop Decay
    // =========================================================================
    @Test
    fun hundredEightyDayDriftTracksHabitImprovementAndColdStartBlocksSmallSamples() {
        val startDate = LocalDate.of(2026, 6, 1)

        // 1. Cold-start gate: 3 samples at Day 12 -> N_eff < 5 -> COLD_START, no intervention
        val coldStartObs = listOf(1, 5, 11).map { day ->
            CalibrationObservation(
                operationId = "cold-$day",
                planItemId = "p-$day",
                domain = "learning",
                actionType = "COMPLETE",
                estimatedMinutes = 60,
                actualMinutes = 90, // 1.5x
                slot = SlotPreference.MORNING,
                effectiveDate = startDate.plusDays(day.toLong()),
                createdAtMs = day * 1000L,
            )
        }
        val coldReport = BayesianCalibrationEngine.evaluate(
            observations = coldStartObs,
            today = startDate.plusDays(12),
        )
        val coldEst = coldReport.durationEstimateForDomain("learning")!!
        assertEquals(CalibrationMaturity.COLD_START, coldEst.maturity)
        assertTrue("N_eff should be < 5 for 3 samples, got ${coldEst.effectiveSampleSize}", coldEst.effectiveSampleSize < 5.0)
        assertEquals("Cold start must keep estimatedMinutes unchanged", 60, coldEst.recommendedMinutes(60))

        // 2. 180-day drift: Days 0..89 ratio 1.40x, Days 90..179 ratio 1.05x
        val driftObs = (0 until 180).map { day ->
            val ratio = if (day < 90) 1.40 else 1.05
            CalibrationObservation(
                operationId = "drift-$day",
                planItemId = "p-$day",
                domain = "learning",
                actionType = "COMPLETE",
                estimatedMinutes = 60,
                actualMinutes = (60 * ratio).toInt(),
                slot = SlotPreference.MORNING,
                effectiveDate = startDate.plusDays(day.toLong()),
                createdAtMs = day * 1000L,
            )
        }
        val day179Report = BayesianCalibrationEngine.evaluate(
            observations = driftObs,
            today = startDate.plusDays(179),
        )
        val drifted = day179Report.durationEstimateForDomain("learning")!!
        assertEquals(CalibrationMaturity.ACTIVE, drifted.maturity)
        // Naive average is 1.225; 45-day half-life Bayesian estimate should track down around ~1.115 (< 1.15)
        assertTrue(
            "Half-life 45d Bayesian ratio should track smoothly below 1.15 (vs naive 1.225), got ${drifted.posteriorRatio}",
            drifted.posteriorRatio in 1.06..1.15,
        )

        // 3. Right-censoring survival defense: PARTIAL / too_hard postpones raise P75 & posterior
        val censoredObs = driftObs.takeLast(10) + (1..6).map { idx ->
            CalibrationObservation(
                operationId = "cens-$idx",
                planItemId = "pc-$idx",
                domain = "learning",
                actionType = "POSTPONE",
                estimatedMinutes = 60,
                actualMinutes = null,
                deferralReason = "too_hard",
                slot = SlotPreference.MORNING,
                effectiveDate = startDate.plusDays(179),
                createdAtMs = 200_000L + idx,
            )
        }
        val censoredReport = BayesianCalibrationEngine.evaluate(
            observations = censoredObs,
            today = startDate.plusDays(179),
        )
        val censEst = censoredReport.durationEstimateForDomain("learning")!!
        assertEquals(6, censEst.censoredCount)
        assertTrue("Right-censored P75 ratio should reflect timeouts (>1.20), got ${censEst.rightCensoredP75Ratio}", censEst.rightCensoredP75Ratio >= 1.20)
    }

    // =========================================================================
    // F5: Automatic 5-day anomaly detection + isolation + 1-tap category reset
    //     + non-causal sleep-energy correlation & declared vs revealed mirror
    // =========================================================================
    @Test
    fun f5_anomalyDetectionIsolationCategoryResetAndPreferenceMirrorWork() {
        val obs = mutableListOf<CalibrationObservation>()
        // Baseline: 6 normal days with 100% completion
        for (d in 12 downTo 7) {
            obs += CalibrationObservation(
                operationId = "base-$d-a", planItemId = "i-$d-a", domain = "career", goalId = "g1",
                actionType = "COMPLETE", estimatedMinutes = 40, actualMinutes = 48,
                slot = SlotPreference.MORNING, effectiveDate = today.minusDays(d.toLong()),
                createdAtMs = (20 - d) * 1000L,
            )
            obs += CalibrationObservation(
                operationId = "base-$d-b", planItemId = "i-$d-b", domain = "career", goalId = "g1",
                actionType = "COMPLETE", estimatedMinutes = 40, actualMinutes = 48,
                slot = SlotPreference.AFTERNOON, effectiveDate = today.minusDays(d.toLong()),
                createdAtMs = (20 - d) * 1000L + 100L,
            )
        }
        // Recent 5 consecutive untagged days: sudden drop to 0% completion (all postponed)
        for (d in 4 downTo 0) {
            obs += CalibrationObservation(
                operationId = "drop-$d", planItemId = "id-$d", domain = "career", goalId = "g2",
                actionType = "POSTPONE", estimatedMinutes = 40, actualMinutes = null,
                deferralReason = "low_priority",
                slot = SlotPreference.EVENING, effectiveDate = today.minusDays(d.toLong()),
                createdAtMs = (30 - d) * 1000L,
            )
        }

        val goals = listOf(
            GoalDeclaration("g1", "career", "核心研发", declaredPriority = 4),
            GoalDeclaration("g2", "career", "名义高优目标", declaredPriority = 5),
        )

        val unflagged = BayesianCalibrationEngine.evaluate(
            observations = obs,
            goals = goals,
            today = today,
        )
        assertNotNull("F5 must trigger anomaly prompt after 5-day >40% drop", unflagged.anomalyPeriodPrompt)
        assertEquals(5, unflagged.anomalyPeriodPrompt!!.consecutiveDays)
        assertTrue(unflagged.anomalyPeriodPrompt!!.dropPercent > 40.0)

        // Declared vs Revealed preference mirror highlights g2 mismatch gently
        val g2Mirror = unflagged.goalPreferenceMirrors.first { it.goalId == "g2" }
        assertEquals(0, g2Mirror.revealedMinutes)
        assertTrue(g2Mirror.lowPriorityDeferralCount >= 2)
        assertTrue(g2Mirror.alignmentNote.contains("不重要了"))

        // Once user marks those 5 days as EXAM_CRUNCH, anomaly prompt disappears!
        val abnormalReviews = (4 downTo 0).map { d ->
            DailyReviewRecord(
                logicalDate = today.minusDays(d.toLong()),
                overallEnergy = DailyEnergyLevel.LOW,
                regimeTag = DailyRegimeTag.EXAM_CRUNCH,
            )
        }
        val isolated = BayesianCalibrationEngine.evaluate(
            observations = obs,
            dailyReviews = abnormalReviews,
            goals = goals,
            today = today,
        )
        assertNull("Tagged abnormal days must clear anomaly prompt", isolated.anomalyPeriodPrompt)

        // Category 1-tap reset clears career back to empty/cold-start
        val afterReset = BayesianCalibrationEngine.evaluate(
            observations = obs,
            resetCutoffs = mapOf("dur:career" to 1_000_000L),
            today = today,
        )
        assertNull(afterReset.durationEstimateForDomain("career"))

        // Sleep-Energy non-causal observational correlation
        val reviews = listOf(
            DailyReviewRecord(today.minusDays(3), DailyEnergyLevel.LOW, DailyRegimeTag.NORMAL),
            DailyReviewRecord(today.minusDays(2), DailyEnergyLevel.LOW, DailyRegimeTag.NORMAL),
            DailyReviewRecord(today.minusDays(1), DailyEnergyLevel.HIGH, DailyRegimeTag.NORMAL),
            DailyReviewRecord(today, DailyEnergyLevel.HIGH, DailyRegimeTag.NORMAL),
        )
        val sleeps = listOf(5.5, 6.0, 7.8, 8.0).mapIndexed { idx, hrs ->
            val d = today.minusDays((3 - idx).toLong()).toString()
            HealthMeasurement(
                id = "sl-$idx", kind = HealthMetricKind.SLEEP, rawValue = hrs, rawUnit = "h",
                canonicalValue = hrs, canonicalUnit = "h", granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = d, observedStartAt = idx * 1000L, observedEndAt = idx * 1000L, recordedAt = idx * 1000L,
                timezone = "Asia/Shanghai", source = "manual:quick_daily",
            )
        }
        val corrReport = BayesianCalibrationEngine.evaluate(
            observations = emptyList(),
            dailyReviews = reviews,
            healthMeasurements = sleeps,
            today = today,
        )
        val corr = corrReport.sleepEnergyCorrelation
        assertNotNull(corr)
        assertEquals(4, corr!!.pairedDays)
        assertEquals(0.0, corr.lowSleepHighEnergyShare!!, 0.001)
        assertEquals(1.0, corr.adequateSleepHighEnergyShare!!, 0.001)
        assertTrue("Must explicitly include non-causal disclaimer", corr.nonCausalDisclaimer.contains("不构成因果"))
    }

    @Test
    fun domainCalibrationPackageContainsZeroAndroidSdkImports() {
        val dir = locateDir("代码/android/app/src/main/java/com/project011/lifehealthplanner/domain/calibration")
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue(files.isNotEmpty())
        files.forEach { file ->
            val badImports = file.readLines().filter {
                it.trim().startsWith("import android.") || it.trim().startsWith("import androidx.")
            }
            assertTrue("Pure Kotlin domain/calibration file ${file.name} must not import Android SDK: $badImports", badImports.isEmpty())
        }
    }

    private fun locateDir(repoRelativePath: String): File {
        val strippedAndroid = repoRelativePath.removePrefix("代码/android/")
        val strippedApp = strippedAndroid.removePrefix("app/")
        val candidates = listOf(strippedApp, strippedAndroid, repoRelativePath).distinct()
        var dir: File? = File(".").absoluteFile.normalize()
        while (dir != null) {
            for (c in candidates) {
                val f = File(dir, c)
                if (f.isDirectory) return f
            }
            dir = dir.parentFile
        }
        error("Unable to locate $repoRelativePath")
    }
}
