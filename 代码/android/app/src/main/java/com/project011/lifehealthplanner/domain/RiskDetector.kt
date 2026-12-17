package com.project011.lifehealthplanner.domain

import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.domain.health.HealthMeasurement
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthNormalizationPolicy
import com.project011.lifehealthplanner.domain.health.HealthVerificationState
import java.time.Duration
import java.time.Instant

enum class RiskLevel { NORMAL, CAUTION, URGENT }

data class PlanningRiskAssessment(
    val level: RiskLevel,
    val message: String = "",
)

object RiskDetector {
    private val urgent = listOf(
        Regex("胸痛.*(呼吸|出汗|晕)"),
        Regex("呼吸(非常|严重)?困难"),
        Regex("无法呼吸"),
        Regex("一侧.*(无力|麻木)"),
        Regex("言语不清"),
        Regex("大量出血"),
        Regex("失去意识"),
        Regex("自杀|轻生|伤害自己"),
    )
    private val caution = listOf(
        Regex("持续发烧"),
        Regex("反复头晕"),
        Regex("药物.*(过敏|皮疹)"),
        Regex("血压.*(很高|很低)"),
    )

    fun detect(text: String): RiskLevel = when {
        urgent.any { it.containsMatchIn(text) } -> RiskLevel.URGENT
        caution.any { it.containsMatchIn(text) } -> RiskLevel.CAUTION
        else -> RiskLevel.NORMAL
    }

    /**
     * Combines free-text focus/profile with trustworthy `health_records_v2` measurements
     * (unit-normalized, context-aware for X2 exercise heart rate & mmol/L vs mg/dL glucose).
     */
    fun assessForPlanningV2(
        focus: String,
        profileText: String,
        healthRecordsV2: Iterable<HealthMeasurement> = emptyList(),
        now: Instant = Instant.now(),
    ): PlanningRiskAssessment {
        val textRisk = detect("$focus\n$profileText")
        if (textRisk == RiskLevel.URGENT) {
            return PlanningRiskAssessment(
                RiskLevel.URGENT,
                "画像或计划描述包含需要立即关注的健康风险",
            )
        }

        val metricAssessment = HealthNormalizationPolicy.assessRecentV2Metrics(healthRecordsV2, now)
        if (metricAssessment.level == RiskLevel.URGENT) return metricAssessment
        return if (metricAssessment.level == RiskLevel.CAUTION || textRisk == RiskLevel.CAUTION) {
            PlanningRiskAssessment(
                RiskLevel.CAUTION,
                metricAssessment.message.ifBlank { "近期健康信息提示需要谨慎安排" },
            )
        } else {
            PlanningRiskAssessment(RiskLevel.NORMAL)
        }
    }

    /**
     * Combines the free-text focus/profile with recent manually entered or
     * Health Connect metrics. Delegates metric normalization through [HealthNormalizationPolicy]
     * so unit conversions (mmol/L vs mg/dL) and context-aware heart rate rules apply uniformly.
     */
    fun assessForPlanning(
        focus: String,
        profileText: String,
        healthRecords: Iterable<HealthRecordEntity> = emptyList(),
        now: Instant = Instant.now(),
    ): PlanningRiskAssessment {
        val v2Measurements = healthRecords.map { legacyToMeasurement(it) }
        return assessForPlanningV2(
            focus = focus,
            profileText = profileText,
            healthRecordsV2 = v2Measurements,
            now = now,
        )
    }

    fun detectHealthRecords(
        healthRecords: Iterable<HealthRecordEntity>,
        now: Instant = Instant.now(),
    ): RiskLevel = HealthNormalizationPolicy
        .assessRecentV2Metrics(healthRecords.map { legacyToMeasurement(it) }, now)
        .level

    fun detectHealthMeasurements(
        measurements: Iterable<HealthMeasurement>,
        now: Instant = Instant.now(),
    ): RiskLevel = HealthNormalizationPolicy.assessRecentV2Metrics(measurements, now).level

    private fun legacyToMeasurement(record: HealthRecordEntity): HealthMeasurement {
        val normalized = HealthNormalizationPolicy.normalize(
            rawKind = record.kind,
            rawValue = record.value,
            rawUnit = record.unit,
            measurementContext = if (HealthMetricKind.normalizeKind(record.kind) == HealthMetricKind.RESTING_HEART_RATE) {
                HealthMeasurementContext.RESTING
            } else {
                HealthMeasurementContext.UNSPECIFIED
            },
            observedAtMs = record.observedAt,
            forceConfirmedOutlier = true,
        )
        return HealthMeasurement(
            id = record.id,
            kind = normalized.kind,
            rawValue = record.value,
            rawUnit = record.unit,
            canonicalValue = normalized.canonicalValue,
            canonicalUnit = normalized.canonicalUnit,
            measurementContext = normalized.measurementContext,
            logicalDate = HealthNormalizationPolicy.logicalDateOf(record.observedAt),
            observedStartAt = record.observedAt,
            observedEndAt = record.observedAt,
            recordedAt = record.observedAt,
            timezone = "Asia/Shanghai",
            source = record.source,
            verificationState = if (normalized.canonicalValue == null) {
                HealthVerificationState.PENDING_UNIT
            } else {
                HealthVerificationState.CONFIRMED
            },
        )
    }

    private val RECENT_METRIC_WINDOW: Duration = Duration.ofHours(48)
}
