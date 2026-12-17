package com.project011.lifehealthplanner.data

import com.project011.lifehealthplanner.domain.calibration.CalibrationStatSnapshot
import com.project011.lifehealthplanner.domain.calibration.DailyReviewRecord
import com.project011.lifehealthplanner.domain.health.HealthMeasurement
import com.project011.lifehealthplanner.domain.health.StepAnchorState
import com.project011.lifehealthplanner.data.local.CalibrationStatEntity
import com.project011.lifehealthplanner.data.local.DailyReviewEntity
import com.project011.lifehealthplanner.data.local.HealthRecordV2Entity
import com.project011.lifehealthplanner.data.local.StepAnchorEntity
import java.time.LocalDate

internal fun HealthRecordV2Entity.toDomain(): HealthMeasurement = HealthMeasurement(
    id = id,
    kind = kind,
    measurementGroupId = measurementGroupId,
    rawValue = rawValue,
    rawUnit = rawUnit,
    canonicalValue = canonicalValue,
    canonicalUnit = canonicalUnit,
    measurementContext = measurementContext,
    granularity = granularity,
    logicalDate = logicalDate,
    observedStartAt = observedStartAt,
    observedEndAt = observedEndAt,
    recordedAt = recordedAt,
    timezone = timezone,
    source = source,
    verificationState = verificationState,
    rawSourceExcerpt = rawSourceExcerpt,
)

internal fun StepAnchorEntity.toDomain(): StepAnchorState = StepAnchorState(
    logicalDate = logicalDate,
    bootCount = bootCount,
    baselineCounter = baselineCounter,
    accumulatedBeforeReboot = accumulatedBeforeReboot,
    lastCounter = lastCounter,
    firstObservedAt = firstObservedAt,
    lastObservedAt = lastObservedAt,
    coverageStatus = coverageStatus,
)

internal fun StepAnchorState.toEntity(): StepAnchorEntity = StepAnchorEntity(
    logicalDate = logicalDate,
    bootCount = bootCount,
    baselineCounter = baselineCounter,
    accumulatedBeforeReboot = accumulatedBeforeReboot,
    lastCounter = lastCounter,
    firstObservedAt = firstObservedAt,
    lastObservedAt = lastObservedAt,
    coverageStatus = coverageStatus,
)

internal fun DailyReviewEntity.toDomainOrNull(): DailyReviewRecord? =
    runCatching { LocalDate.parse(logicalDate) }.getOrNull()?.let { date ->
        DailyReviewRecord(
            logicalDate = date,
            overallEnergy = overallEnergy,
            regimeTag = regimeTag,
            note = note,
        )
    }

internal fun CalibrationStatSnapshot.toEntity(): CalibrationStatEntity = CalibrationStatEntity(
    statKey = statKey,
    statType = statType,
    posteriorValue = posteriorValue,
    effectiveSampleSize = effectiveSampleSize,
    censoredCount = censoredCount,
    lastComputedAt = lastComputedAt,
    isUserReset = isUserReset,
)
