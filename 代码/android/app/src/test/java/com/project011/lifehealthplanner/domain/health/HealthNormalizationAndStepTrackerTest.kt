package com.project011.lifehealthplanner.domain.health

import com.project011.lifehealthplanner.domain.RiskDetector
import com.project011.lifehealthplanner.domain.RiskLevel
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthNormalizationAndStepTrackerTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    // =========================================================================
    // T6: Blood glucose mmol/L vs mg/dL, missing unit -> PENDING_UNIT,
    //     X2 exercise heart rate 180 bpm must NEVER lock planning.
    // =========================================================================
    @Test
    fun t6_glucoseUnitsNormalizeEquivalentlyMissingUnitPendingAndExerciseHrNeverLocks() {
        val now = Instant.parse("2026-12-17T04:00:00Z")
        val nowMs = now.toEpochMilli()

        // 1. 5.5 mmol/L vs 99 mg/dL -> both normalize to ~5.5 mmol/L and evaluate NORMAL
        val mmolNorm = HealthNormalizationPolicy.normalize(
            rawKind = "blood_glucose",
            rawValue = 5.5,
            rawUnit = "mmol/L",
            measurementContext = HealthMeasurementContext.FASTING,
            observedAtMs = nowMs,
        )
        val mgdlNorm = HealthNormalizationPolicy.normalize(
            rawKind = "blood_glucose",
            rawValue = 99.0,
            rawUnit = "mg/dL",
            measurementContext = HealthMeasurementContext.FASTING,
            observedAtMs = nowMs,
        )
        assertEquals(HealthVerificationState.CONFIRMED, mmolNorm.verificationState)
        assertEquals(HealthVerificationState.CONFIRMED, mgdlNorm.verificationState)
        assertEquals(5.5, mmolNorm.canonicalValue!!, 0.01)
        assertEquals(5.494, mgdlNorm.canonicalValue!!, 0.02)
        assertEquals("mmol/L", mgdlNorm.canonicalUnit)

        val mmolMeasurement = toMeasurement("g-mmol", mmolNorm, "2026-12-17", nowMs)
        val mgdlMeasurement = toMeasurement("g-mgdl", mgdlNorm, "2026-12-17", nowMs)
        assertEquals(RiskLevel.NORMAL, HealthNormalizationPolicy.evaluateMeasurementRisk(mmolMeasurement).level)
        assertEquals(RiskLevel.NORMAL, HealthNormalizationPolicy.evaluateMeasurementRisk(mgdlMeasurement).level)

        // Extreme glucose (both units) still triggers URGENT properly
        val highMgdl = HealthNormalizationPolicy.normalize("blood_glucose", 320.0, "mg/dL", observedAtMs = nowMs)
        assertEquals(
            RiskLevel.URGENT,
            HealthNormalizationPolicy.evaluateMeasurementRisk(toMeasurement("g-high", highMgdl, "2026-12-17", nowMs)).level,
        )
        val lowMmol = HealthNormalizationPolicy.normalize("blood_glucose", 2.5, "mmol/L", observedAtMs = nowMs)
        assertEquals(
            RiskLevel.URGENT,
            HealthNormalizationPolicy.evaluateMeasurementRisk(toMeasurement("g-low", lowMmol, "2026-12-17", nowMs)).level,
        )

        // 2. Missing unit -> PENDING_UNIT, canonicalValue=null (NEVER guesses by numeric magnitude!)
        val missingUnit = HealthNormalizationPolicy.normalize(
            rawKind = "blood_glucose",
            rawValue = 5.5,
            rawUnit = "",
            observedAtMs = nowMs,
        )
        assertEquals(HealthVerificationState.PENDING_UNIT, missingUnit.verificationState)
        assertNull("Missing unit must never guess canonicalValue", missingUnit.canonicalValue)
        val pendingMeasurement = toMeasurement("g-pending", missingUnit, "2026-12-17", nowMs)
        assertEquals(RiskLevel.NORMAL, HealthNormalizationPolicy.evaluateMeasurementRisk(pendingMeasurement).level)
        assertEquals(
            RiskLevel.NORMAL,
            RiskDetector.assessForPlanningV2("", "", listOf(pendingMeasurement), now).level,
        )

        // 3. X2: Exercise heart rate 180 bpm (and unspecified 180 bpm) MUST NOT lock planning
        val exerciseHr = HealthNormalizationPolicy.normalize(
            rawKind = "heart_rate",
            rawValue = 180.0,
            rawUnit = "bpm",
            measurementContext = HealthMeasurementContext.EXERCISE,
            observedAtMs = nowMs,
        )
        val exerciseHrRec = toMeasurement("hr-run", exerciseHr, "2026-12-17", nowMs)
        val exDetail = HealthNormalizationPolicy.evaluateMeasurementRisk(exerciseHrRec)
        assertEquals(RiskLevel.NORMAL, exDetail.level)
        assertFalse("Exercise peak 180 bpm must not block planning", exDetail.blocksPlanning)
        assertEquals(
            RiskLevel.NORMAL,
            RiskDetector.assessForPlanningV2("跑步恢复", "", listOf(exerciseHrRec), now).level,
        )

        val unspecifiedHighHr = HealthNormalizationPolicy.normalize(
            rawKind = "heart_rate",
            rawValue = 182.0,
            rawUnit = "bpm",
            measurementContext = HealthMeasurementContext.UNSPECIFIED,
            observedAtMs = nowMs,
        )
        val unspecDetail = HealthNormalizationPolicy.evaluateMeasurementRisk(
            toMeasurement("hr-unspec", unspecifiedHighHr, "2026-12-17", nowMs),
        )
        assertEquals(RiskLevel.NORMAL, unspecDetail.level)
        assertFalse(unspecDetail.blocksPlanning)
        assertNotNull("Should provide gentle verification advisory", unspecDetail.advisoryMessage)

        // 4. Endurance athlete resting HR 44 bpm stays NORMAL; true resting 155 bpm is URGENT
        val enduranceRhr = HealthNormalizationPolicy.normalize(
            rawKind = "resting_heart_rate",
            rawValue = 44.0,
            rawUnit = "bpm",
            observedAtMs = nowMs,
        )
        assertEquals(
            RiskLevel.NORMAL,
            HealthNormalizationPolicy.evaluateMeasurementRisk(toMeasurement("rhr-44", enduranceRhr, "2026-12-17", nowMs)).level,
        )
        val dangerousRhr = HealthNormalizationPolicy.normalize(
            rawKind = "resting_heart_rate",
            rawValue = 155.0,
            rawUnit = "bpm",
            observedAtMs = nowMs,
        )
        assertEquals(
            RiskLevel.URGENT,
            HealthNormalizationPolicy.evaluateMeasurementRisk(toMeasurement("rhr-155", dangerousRhr, "2026-12-17", nowMs)).level,
        )
    }

    @Test
    fun weightUnitsAndSuddenOutlierFlaggedWithoutBlockingSave() {
        val t1 = Instant.parse("2026-12-16T00:00:00Z").toEpochMilli()
        val t2 = Instant.parse("2026-12-17T00:00:00Z").toEpochMilli()

        val jin = HealthNormalizationPolicy.normalize("weight", 130.0, "斤", observedAtMs = t1)
        assertEquals(HealthVerificationState.CONFIRMED, jin.verificationState)
        assertEquals(65.0, jin.canonicalValue!!, 0.001)
        assertEquals("kg", jin.canonicalUnit)

        val baseline = toMeasurement("w-1", jin, "2026-12-16", t1)
        val typoJump = HealthNormalizationPolicy.normalize(
            rawKind = "weight",
            rawValue = 86.0,
            rawUnit = "kg",
            recentConfirmedSameKind = listOf(baseline),
            observedAtMs = t2,
        )
        assertEquals(HealthVerificationState.SUSPECT_OUTLIER, typoJump.verificationState)
        assertNotNull(typoJump.warningMessage)
        // Outlier stays NORMAL for clinical risk gate (prompts typo review rather than urgent lockout)
        assertEquals(
            RiskLevel.NORMAL,
            HealthNormalizationPolicy.evaluateMeasurementRisk(toMeasurement("w-2", typoJump, "2026-12-17", t2)).level,
        )
    }

    // =========================================================================
    // T9: Honest StepIntervalTracker — yesterday 22:00 10,000 -> today 08:00 11,000
    //     without midnight sample shows "覆盖不足/区间观测", NEVER claims today walked
    //     1000 steps and NEVER treats partial coverage as 0 steps.
    // =========================================================================
    @Test
    fun t9_crossMidnightWithoutZeroSampleReportsPartialCoverageHonestlyAndDetectsBootCountReboot() {
        val yesterday2200 = LocalDate.of(2026, 12, 16).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        val today0800 = LocalDate.of(2026, 12, 17).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val today1400 = LocalDate.of(2026, 12, 17).atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val today1900 = LocalDate.of(2026, 12, 17).atTime(19, 0).atZone(zone).toInstant().toEpochMilli()

        val yesterdayAnchor = StepAnchorState(
            logicalDate = "2026-12-16",
            bootCount = 12,
            baselineCounter = 3_000L,
            accumulatedBeforeReboot = 0L,
            lastCounter = 10_000L,
            firstObservedAt = yesterday2200 - 3_600_000L,
            lastObservedAt = yesterday2200,
            coverageStatus = StepCoverageStatus.PARTIAL_DAY,
        )

        // First observation today at 08:00 with counter 11,000 (same bootCount=12)
        val morning = StepIntervalTracker.recordSample(
            currentCounter = 11_000L,
            currentBootCount = 12,
            observedAtMs = today0800,
            existingTodayAnchor = null,
            previousDayAnchor = yesterdayAnchor,
            zoneId = zone,
        )
        assertEquals(StepCoverageStatus.PARTIAL_DAY, morning.coverageStatus)
        assertFalse("Partial day must not trigger exercise-deficit planning escalation", morning.isCoverageSufficientForPlanning)
        assertEquals(0L, morning.observedDeltaToday)
        assertEquals(1_000L, morning.crossMidnightAmbiguousDelta)
        assertTrue("Summary must honestly mark 覆盖不足", morning.honestSummary.contains("覆盖不足"))
        assertTrue("Summary must honestly mark 区间观测", morning.honestSummary.contains("区间观测"))
        assertFalse("Must NOT falsely claim today walked 1000 steps", morning.honestSummary.contains("今日步数 1000"))

        // Afternoon observation at 14:00 (counter 13,500) -> honest delta since 08:00 is 2,500
        val afternoon = StepIntervalTracker.recordSample(
            currentCounter = 13_500L,
            currentBootCount = 12,
            observedAtMs = today1400,
            existingTodayAnchor = morning.updatedAnchor,
            zoneId = zone,
        )
        assertEquals(2_500L, afternoon.observedDeltaToday)
        assertEquals(StepCoverageStatus.PARTIAL_DAY, afternoon.coverageStatus)
        assertTrue(afternoon.honestSummary.contains("08:00"))
        assertTrue(afternoon.honestSummary.contains("2500"))

        // Device reboot detected strictly via Settings.Global.BOOT_COUNT (12 -> 13), counter resets to 1,200
        val afterReboot = StepIntervalTracker.recordSample(
            currentCounter = 1_200L,
            currentBootCount = 13,
            observedAtMs = today1900,
            existingTodayAnchor = afternoon.updatedAnchor,
            zoneId = zone,
        )
        assertEquals(StepCoverageStatus.REBOOT_GAP, afterReboot.coverageStatus)
        assertEquals(2_500L, afterReboot.updatedAnchor.accumulatedBeforeReboot)
        assertEquals(3_700L, afterReboot.observedDeltaToday)
        assertFalse(afterReboot.isCoverageSufficientForPlanning)
    }

    // =========================================================================
    // T10 + X6: Yesterday backfill with partial fields & revised value belongs to
    //           yesterday, does NOT overwrite today, does NOT clear yesterday's
    //           unfilled fields, and coverage beats source priority.
    // =========================================================================
    @Test
    fun t10AndX6_yesterdayBackfillPreservesTodayAndUnfilledYesterdayFieldsAndCoverageWins() {
        val yesterday = "2026-12-16"
        val today = "2026-12-17"
        val y2000 = LocalDate.of(2026, 12, 16).atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
        val t0900 = LocalDate.of(2026, 12, 17).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val t2130 = LocalDate.of(2026, 12, 17).atTime(21, 30).atZone(zone).toInstant().toEpochMilli()

        val initialRecords = mutableListOf(
            // Yesterday's existing weight & sleep
            HealthMeasurement(
                id = "y-weight", kind = HealthMetricKind.WEIGHT, rawValue = 68.0, rawUnit = "kg",
                canonicalValue = 68.0, canonicalUnit = "kg", granularity = HealthGranularity.INSTANT,
                logicalDate = yesterday, observedStartAt = y2000, observedEndAt = y2000, recordedAt = y2000,
                timezone = zone.id, source = "manual",
            ),
            HealthMeasurement(
                id = "y-sleep", kind = HealthMetricKind.SLEEP, rawValue = 6.8, rawUnit = "h",
                canonicalValue = 6.8, canonicalUnit = "h", granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = yesterday, observedStartAt = y2000, observedEndAt = y2000, recordedAt = y2000,
                timezone = zone.id, source = "manual:quick_daily",
            ),
            // Today's existing sleep & evening watch daily steps + partial morning Health Connect sync
            HealthMeasurement(
                id = "t-sleep", kind = HealthMetricKind.SLEEP, rawValue = 7.6, rawUnit = "h",
                canonicalValue = 7.6, canonicalUnit = "h", granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = today, observedStartAt = t0900, observedEndAt = t0900, recordedAt = t0900,
                timezone = zone.id, source = "manual:quick_daily",
            ),
            HealthMeasurement(
                id = "t-steps-hc-morning", kind = HealthMetricKind.STEPS, rawValue = 1_500.0, rawUnit = "步",
                canonicalValue = 1_500.0, canonicalUnit = "步", granularity = HealthGranularity.INTERVAL,
                logicalDate = today, observedStartAt = t0900 - 3_600_000L, observedEndAt = t0900, recordedAt = t0900,
                timezone = zone.id, source = "health_connect:aggregate",
            ),
            HealthMeasurement(
                id = "t-steps-watch-evening", kind = HealthMetricKind.STEPS, rawValue = 9_400.0, rawUnit = "步",
                canonicalValue = 9_400.0, canonicalUnit = "步", granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = today, observedStartAt = t0900 - 3_600_000L, observedEndAt = t2130, recordedAt = t2130,
                timezone = zone.id, source = "manual:quick_daily",
            ),
        )

        // Backfill yesterday steps=10,200 today, then revise yesterday steps=11,500
        val backfill1 = HealthMeasurement(
            id = "y-steps-1", kind = HealthMetricKind.STEPS, rawValue = 10_200.0, rawUnit = "步",
            canonicalValue = 10_200.0, canonicalUnit = "步", granularity = HealthGranularity.DAILY_TOTAL,
            logicalDate = yesterday, observedStartAt = y2000, observedEndAt = y2000, recordedAt = t0900,
            timezone = zone.id, source = "manual:quick_daily",
        )
        val superseded1 = HealthNormalizationPolicy.findRecordsToSupersede(initialRecords, backfill1)
        assertTrue("Backfilling yesterday steps must NOT supersede today or yesterday's sleep/weight", superseded1.isEmpty())
        initialRecords += backfill1

        val backfill2 = backfill1.copy(id = "y-steps-2", rawValue = 11_500.0, canonicalValue = 11_500.0, recordedAt = t0900 + 60_000L)
        val superseded2 = HealthNormalizationPolicy.findRecordsToSupersede(initialRecords, backfill2)
        assertEquals(listOf("y-steps-1"), superseded2)
        val updated = initialRecords.map {
            if (it.id in superseded2) it.copy(verificationState = HealthVerificationState.SUPERSEDED) else it
        } + backfill2

        val yesterdaySummary = HealthNormalizationPolicy.resolveDailySummariesForDate(updated, yesterday).associateBy { it.kind }
        assertEquals(11_500.0, yesterdaySummary.getValue(HealthMetricKind.STEPS).canonicalValue, 0.001)
        assertEquals(6.8, yesterdaySummary.getValue(HealthMetricKind.SLEEP).canonicalValue, 0.001)
        assertEquals(68.0, yesterdaySummary.getValue(HealthMetricKind.WEIGHT).canonicalValue, 0.001)

        val todaySummary = HealthNormalizationPolicy.resolveDailySummariesForDate(updated, today).associateBy { it.kind }
        assertEquals(7.6, todaySummary.getValue(HealthMetricKind.SLEEP).canonicalValue, 0.001)
        // Coverage beats source priority: evening 9,400 daily report beats partial morning 1,500 HC sync!
        assertEquals(9_400.0, todaySummary.getValue(HealthMetricKind.STEPS).canonicalValue, 0.001)

        // Fresh sleep deficit: returns null on a date with no sleep record (F10 zero-disturbance fallback)
        assertNull(HealthNormalizationPolicy.computeFreshSleepDeficitHours(updated, "2026-12-18", 8.0))
        assertEquals(0.4, HealthNormalizationPolicy.computeFreshSleepDeficitHours(updated, today, 8.0)!!, 0.01)
    }

    @Test
    fun domainHealthPackageContainsZeroAndroidSdkImports() {
        val dir = locateDir("代码/android/app/src/main/java/com/project011/lifehealthplanner/domain/health")
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue(files.isNotEmpty())
        files.forEach { file ->
            val badImports = file.readLines().filter {
                it.trim().startsWith("import android.") || it.trim().startsWith("import androidx.")
            }
            assertTrue("Pure Kotlin domain/health file ${file.name} must not import Android SDK: $badImports", badImports.isEmpty())
        }
    }

    private fun toMeasurement(
        id: String,
        norm: NormalizedMeasurementResult,
        logicalDate: String,
        observedMs: Long,
    ) = HealthMeasurement(
        id = id,
        kind = norm.kind,
        rawValue = norm.rawValue,
        rawUnit = norm.rawUnit,
        canonicalValue = norm.canonicalValue,
        canonicalUnit = norm.canonicalUnit,
        measurementContext = norm.measurementContext,
        granularity = HealthGranularity.INSTANT,
        logicalDate = logicalDate,
        observedStartAt = observedMs,
        observedEndAt = observedMs,
        recordedAt = observedMs,
        timezone = zone.id,
        source = "test",
        verificationState = norm.verificationState,
    )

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
