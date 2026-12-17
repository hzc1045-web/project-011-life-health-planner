package com.project011.lifehealthplanner.backup

import androidx.annotation.Keep
import com.google.gson.Gson
import com.project011.lifehealthplanner.data.BackupPayload
import com.project011.lifehealthplanner.data.BackupV1Compatibility
import com.project011.lifehealthplanner.data.local.ActionReceiptEntity
import com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity
import com.project011.lifehealthplanner.data.local.AiConsentReceiptEntity
import com.project011.lifehealthplanner.data.local.BackupManifestEntity
import com.project011.lifehealthplanner.data.local.CalendarLinkEntity
import com.project011.lifehealthplanner.data.local.CalibrationStatEntity
import com.project011.lifehealthplanner.data.local.CheckInEntity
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
import com.project011.lifehealthplanner.data.local.RiskAlertEntity
import com.project011.lifehealthplanner.data.local.RoutineBusyTemplateEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.data.local.UserProfileEntity
import com.project011.lifehealthplanner.data.remote.BackupEnvelopeDto
import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthNormalizationPolicy
import com.project011.lifehealthplanner.domain.health.HealthVerificationState
import com.project011.lifehealthplanner.health.OnDeviceStepSnapshot
import java.security.GeneralSecurityException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Keep
@Serializable
data class LhpEncFileEnvelope(
    @SerialName("magic") val magic: String = MAGIC,
    @SerialName("format_version") val formatVersion: Int = FORMAT_VERSION,
    @SerialName("created_at") val createdAt: String,
    @SerialName("kdf") val kdf: String = "PBKDF2WithHmacSHA256",
    @SerialName("iterations") val iterations: Int = 210_000,
    @SerialName("cipher") val cipher: String = "AES-256-GCM",
    @SerialName("salt") val salt: String,
    @SerialName("nonce") val nonce: String,
    @SerialName("ciphertext") val ciphertext: String,
    @SerialName("sha256") val sha256: String,
) {
    companion object {
        const val MAGIC: String = "LHPENC"
        const val FORMAT_VERSION: Int = 2
    }
}

// region Explicit @Serializable @Keep snapshot models (immune to R8 obfuscation)
@Keep
@Serializable
data class UserProfileSnapshot(
    @SerialName("id") val id: Int = 1,
    @SerialName("displayName") val displayName: String = "",
    @SerialName("birthDate") val birthDate: String = "",
    @SerialName("ageBand") val ageBand: String = "18-29",
    @SerialName("heightCm") val heightCm: Double? = null,
    @SerialName("weightKg") val weightKg: Double? = null,
    @SerialName("region") val region: String = "",
    @SerialName("emergencyNumber") val emergencyNumber: String = "",
    @SerialName("conditionsJson") val conditionsJson: String = "[]",
    @SerialName("allergiesJson") val allergiesJson: String = "[]",
    @SerialName("preferencesJson") val preferencesJson: String = "[]",
    @SerialName("workSchedule") val workSchedule: String = "",
    @SerialName("sleepHours") val sleepHours: Double = 8.0,
    @SerialName("weeklyBudget") val weeklyBudget: Double? = null,
    @SerialName("timezone") val timezone: String = "",
    @SerialName("appLockEnabled") val appLockEnabled: Boolean = true,
    @SerialName("onboardingComplete") val onboardingComplete: Boolean = false,
    @SerialName("updatedAt") val updatedAt: Long = 0L,
) {
    fun toEntity() = UserProfileEntity(
        id = id,
        displayName = displayName,
        birthDate = birthDate,
        ageBand = ageBand,
        heightCm = heightCm,
        weightKg = weightKg,
        region = region,
        emergencyNumber = emergencyNumber,
        conditionsJson = conditionsJson,
        allergiesJson = allergiesJson,
        preferencesJson = preferencesJson,
        workSchedule = workSchedule,
        sleepHours = sleepHours,
        weeklyBudget = weeklyBudget,
        timezone = timezone,
        appLockEnabled = appLockEnabled,
        onboardingComplete = onboardingComplete,
        updatedAt = updatedAt,
    )

    companion object {
        fun from(e: UserProfileEntity) = UserProfileSnapshot(
            id = e.id,
            displayName = e.displayName,
            birthDate = e.birthDate,
            ageBand = e.ageBand,
            heightCm = e.heightCm,
            weightKg = e.weightKg,
            region = e.region,
            emergencyNumber = e.emergencyNumber,
            conditionsJson = e.conditionsJson,
            allergiesJson = e.allergiesJson,
            preferencesJson = e.preferencesJson,
            workSchedule = e.workSchedule,
            sleepHours = e.sleepHours,
            weeklyBudget = e.weeklyBudget,
            timezone = e.timezone,
            appLockEnabled = e.appLockEnabled,
            onboardingComplete = e.onboardingComplete,
            updatedAt = e.updatedAt,
        )
    }
}

@Keep
@Serializable
data class LegacyHealthRecordSnapshot(
    @SerialName("id") val id: String,
    @SerialName("kind") val kind: String,
    @SerialName("value") val value: Double,
    @SerialName("unit") val unit: String,
    @SerialName("observedAt") val observedAt: Long,
    @SerialName("source") val source: String,
) {
    fun toEntity() = HealthRecordEntity(id, kind, value, unit, observedAt, source)
    companion object {
        fun from(e: HealthRecordEntity) = LegacyHealthRecordSnapshot(e.id, e.kind, e.value, e.unit, e.observedAt, e.source)
    }
}

@Keep
@Serializable
data class HealthRecordV2Snapshot(
    @SerialName("id") val id: String,
    @SerialName("kind") val kind: String,
    @SerialName("measurementGroupId") val measurementGroupId: String? = null,
    @SerialName("rawValue") val rawValue: Double,
    @SerialName("rawUnit") val rawUnit: String,
    @SerialName("canonicalValue") val canonicalValue: Double? = null,
    @SerialName("canonicalUnit") val canonicalUnit: String = "",
    @SerialName("measurementContext") val measurementContext: String = "unspecified",
    @SerialName("granularity") val granularity: String = "INSTANT",
    @SerialName("logicalDate") val logicalDate: String,
    @SerialName("observedStartAt") val observedStartAt: Long,
    @SerialName("observedEndAt") val observedEndAt: Long,
    @SerialName("recordedAt") val recordedAt: Long,
    @SerialName("timezone") val timezone: String,
    @SerialName("source") val source: String,
    @SerialName("verificationState") val verificationState: String = "CONFIRMED",
    @SerialName("rawSourceExcerpt") val rawSourceExcerpt: String = "",
) {
    fun toEntity() = HealthRecordV2Entity(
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

    companion object {
        fun from(e: HealthRecordV2Entity) = HealthRecordV2Snapshot(
            id = e.id,
            kind = e.kind,
            measurementGroupId = e.measurementGroupId,
            rawValue = e.rawValue,
            rawUnit = e.rawUnit,
            canonicalValue = e.canonicalValue,
            canonicalUnit = e.canonicalUnit,
            measurementContext = e.measurementContext,
            granularity = e.granularity,
            logicalDate = e.logicalDate,
            observedStartAt = e.observedStartAt,
            observedEndAt = e.observedEndAt,
            recordedAt = e.recordedAt,
            timezone = e.timezone,
            source = e.source,
            verificationState = e.verificationState,
            rawSourceExcerpt = e.rawSourceExcerpt,
        )
    }
}

@Keep
@Serializable
data class MedicationSnapshot(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("activeIngredient") val activeIngredient: String,
    @SerialName("dose") val dose: String,
    @SerialName("schedule") val schedule: String,
    @SerialName("contraindications") val contraindications: String = "",
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = MedicationEntity(id, name, activeIngredient, dose, schedule, contraindications, createdAt)
    companion object {
        fun from(e: MedicationEntity) = MedicationSnapshot(e.id, e.name, e.activeIngredient, e.dose, e.schedule, e.contraindications, e.createdAt)
    }
}

@Keep
@Serializable
data class LifeGoalSnapshot(
    @SerialName("id") val id: String,
    @SerialName("domain") val domain: String,
    @SerialName("title") val title: String,
    @SerialName("target") val target: String,
    @SerialName("priority") val priority: Int,
    @SerialName("targetDate") val targetDate: Long? = null,
    @SerialName("status") val status: String = "active",
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = LifeGoalEntity(id, domain, title, target, priority, targetDate, status, createdAt)
    companion object {
        fun from(e: LifeGoalEntity) = LifeGoalSnapshot(e.id, e.domain, e.title, e.target, e.priority, e.targetDate, e.status, e.createdAt)
    }
}

@Keep
@Serializable
data class ConstraintSnapshot(
    @SerialName("id") val id: String,
    @SerialName("kind") val kind: String,
    @SerialName("details") val details: String,
    @SerialName("isHard") val isHard: Boolean,
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = ConstraintEntity(id, kind, details, isHard, createdAt)
    companion object {
        fun from(e: ConstraintEntity) = ConstraintSnapshot(e.id, e.kind, e.details, e.isHard, e.createdAt)
    }
}

@Keep
@Serializable
data class PlanSnapshot(
    @SerialName("id") val id: String,
    @SerialName("title") val title: String,
    @SerialName("periodStart") val periodStart: Long,
    @SerialName("periodEnd") val periodEnd: Long,
    @SerialName("status") val status: String,
    @SerialName("riskLevel") val riskLevel: String,
    @SerialName("riskMessage") val riskMessage: String,
    @SerialName("summary") val summary: String,
    @SerialName("rationaleJson") val rationaleJson: String = "[]",
    @SerialName("reviewQuestionsJson") val reviewQuestionsJson: String = "[]",
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = PlanEntity(id, title, periodStart, periodEnd, status, riskLevel, riskMessage, summary, rationaleJson, reviewQuestionsJson, createdAt)
    companion object {
        fun from(e: PlanEntity) = PlanSnapshot(e.id, e.title, e.periodStart, e.periodEnd, e.status, e.riskLevel, e.riskMessage, e.summary, e.rationaleJson, e.reviewQuestionsJson, e.createdAt)
    }
}

@Keep
@Serializable
data class PlanItemSnapshot(
    @SerialName("id") val id: String,
    @SerialName("planId") val planId: String,
    @SerialName("domain") val domain: String,
    @SerialName("title") val title: String,
    @SerialName("description") val description: String,
    @SerialName("startAt") val startAt: Long,
    @SerialName("endAt") val endAt: Long,
    @SerialName("priority") val priority: Int,
    @SerialName("energy") val energy: String,
    @SerialName("estimatedCost") val estimatedCost: Double,
    @SerialName("goalIdsJson") val goalIdsJson: String = "[]",
    @SerialName("reminderMinutesJson") val reminderMinutesJson: String = "[]",
    @SerialName("safetyTagsJson") val safetyTagsJson: String = "[]",
    @SerialName("status") val status: String = "planned",
    @SerialName("commitmentId") val commitmentId: String? = null,
    @SerialName("estimatedMinutes") val estimatedMinutes: Int = 30,
    @SerialName("intensityLevel") val intensityLevel: String = "light",
    @SerialName("splittable") val splittable: Boolean = false,
    @SerialName("minChunkMinutes") val minChunkMinutes: Int = 25,
    @SerialName("setupCommuteMinutes") val setupCommuteMinutes: Int = 0,
    @SerialName("recoveryMinutes") val recoveryMinutes: Int = 0,
    @SerialName("isLocked") val isLocked: Boolean = false,
    @SerialName("postponeCount") val postponeCount: Int = 0,
    @SerialName("dependsOnJson") val dependsOnJson: String = "[]",
    @SerialName("version") val version: Int = 1,
    @SerialName("updatedAt") val updatedAt: Long = 0L,
) {
    fun toEntity() = PlanItemEntity(
        id = id,
        planId = planId,
        domain = domain,
        title = title,
        description = description,
        startAt = startAt,
        endAt = endAt,
        priority = priority,
        energy = energy,
        estimatedCost = estimatedCost,
        goalIdsJson = goalIdsJson,
        reminderMinutesJson = reminderMinutesJson,
        safetyTagsJson = safetyTagsJson,
        status = status,
        commitmentId = commitmentId,
        estimatedMinutes = estimatedMinutes,
        intensityLevel = intensityLevel,
        splittable = splittable,
        minChunkMinutes = minChunkMinutes,
        setupCommuteMinutes = setupCommuteMinutes,
        recoveryMinutes = recoveryMinutes,
        isLocked = isLocked,
        postponeCount = postponeCount,
        dependsOnJson = dependsOnJson,
        version = version,
        updatedAt = updatedAt,
    )

    companion object {
        fun from(e: PlanItemEntity) = PlanItemSnapshot(
            id = e.id,
            planId = e.planId,
            domain = e.domain,
            title = e.title,
            description = e.description,
            startAt = e.startAt,
            endAt = e.endAt,
            priority = e.priority,
            energy = e.energy,
            estimatedCost = e.estimatedCost,
            goalIdsJson = e.goalIdsJson,
            reminderMinutesJson = e.reminderMinutesJson,
            safetyTagsJson = e.safetyTagsJson,
            status = e.status,
            commitmentId = e.commitmentId,
            estimatedMinutes = e.estimatedMinutes,
            intensityLevel = e.intensityLevel,
            splittable = e.splittable,
            minChunkMinutes = e.minChunkMinutes,
            setupCommuteMinutes = e.setupCommuteMinutes,
            recoveryMinutes = e.recoveryMinutes,
            isLocked = e.isLocked,
            postponeCount = e.postponeCount,
            dependsOnJson = e.dependsOnJson,
            version = e.version,
            updatedAt = e.updatedAt,
        )
    }
}

@Keep
@Serializable
data class CheckInSnapshot(
    @SerialName("id") val id: String,
    @SerialName("planItemId") val planItemId: String,
    @SerialName("status") val status: String,
    @SerialName("difficulty") val difficulty: Int,
    @SerialName("energy") val energy: Int,
    @SerialName("note") val note: String,
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = CheckInEntity(id, planItemId, status, difficulty, energy, note, createdAt)
    companion object {
        fun from(e: CheckInEntity) = CheckInSnapshot(e.id, e.planItemId, e.status, e.difficulty, e.energy, e.note, e.createdAt)
    }
}

@Keep
@Serializable
data class RiskAlertSnapshot(
    @SerialName("id") val id: String,
    @SerialName("level") val level: String,
    @SerialName("message") val message: String,
    @SerialName("source") val source: String,
    @SerialName("createdAt") val createdAt: Long = 0L,
    @SerialName("resolvedAt") val resolvedAt: Long? = null,
) {
    fun toEntity() = RiskAlertEntity(id, level, message, source, createdAt, resolvedAt)
    companion object {
        fun from(e: RiskAlertEntity) = RiskAlertSnapshot(e.id, e.level, e.message, e.source, e.createdAt, e.resolvedAt)
    }
}

@Keep
@Serializable
data class CommitmentSnapshot(
    @SerialName("id") val id: String,
    @SerialName("goalId") val goalId: String? = null,
    @SerialName("kind") val kind: String,
    @SerialName("unit") val unit: String,
    @SerialName("targetAmount") val targetAmount: Int,
    @SerialName("minSessionMinutes") val minSessionMinutes: Int = 15,
    @SerialName("periodKey") val periodKey: String,
    @SerialName("timezone") val timezone: String,
    @SerialName("domain") val domain: String,
    @SerialName("title") val title: String,
    @SerialName("priority") val priority: Int = 3,
    @SerialName("splittable") val splittable: Boolean = false,
    @SerialName("minChunkMinutes") val minChunkMinutes: Int = 25,
    @SerialName("defaultDurationMinutes") val defaultDurationMinutes: Int = 30,
    @SerialName("energyDemand") val energyDemand: String = "medium",
    @SerialName("intensityLevel") val intensityLevel: String = "light",
    @SerialName("deadlineAt") val deadlineAt: Long? = null,
    @SerialName("status") val status: String = "active",
    @SerialName("version") val version: Int = 1,
    @SerialName("changeReason") val changeReason: String = "",
    @SerialName("createdAt") val createdAt: Long = 0L,
    @SerialName("updatedAt") val updatedAt: Long = 0L,
) {
    fun toEntity() = CommitmentEntity(
        id, goalId, kind, unit, targetAmount, minSessionMinutes, periodKey, timezone, domain, title,
        priority, splittable, minChunkMinutes, defaultDurationMinutes, energyDemand, intensityLevel,
        deadlineAt, status, version, changeReason, createdAt, updatedAt,
    )

    companion object {
        fun from(e: CommitmentEntity) = CommitmentSnapshot(
            e.id, e.goalId, e.kind, e.unit, e.targetAmount, e.minSessionMinutes, e.periodKey, e.timezone,
            e.domain, e.title, e.priority, e.splittable, e.minChunkMinutes, e.defaultDurationMinutes,
            e.energyDemand, e.intensityLevel, e.deadlineAt, e.status, e.version, e.changeReason,
            e.createdAt, e.updatedAt,
        )
    }
}

@Keep
@Serializable
data class CompletionLedgerSnapshot(
    @SerialName("operationId") val operationId: String,
    @SerialName("planItemId") val planItemId: String,
    @SerialName("commitmentId") val commitmentId: String? = null,
    @SerialName("actionType") val actionType: String,
    @SerialName("actualMinutes") val actualMinutes: Int? = null,
    @SerialName("isEstimated") val isEstimated: Boolean = false,
    @SerialName("countsAsSession") val countsAsSession: Boolean = false,
    @SerialName("effectiveDate") val effectiveDate: String,
    @SerialName("effectiveWeek") val effectiveWeek: String,
    @SerialName("originalCommitmentWeek") val originalCommitmentWeek: String,
    @SerialName("deferralReason") val deferralReason: String? = null,
    @SerialName("difficulty") val difficulty: Int? = null,
    @SerialName("energy") val energy: Int? = null,
    @SerialName("revokedByOperationId") val revokedByOperationId: String? = null,
    @SerialName("note") val note: String = "",
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = CompletionLedgerEntity(
        operationId, planItemId, commitmentId, actionType, actualMinutes, isEstimated, countsAsSession,
        effectiveDate, effectiveWeek, originalCommitmentWeek, deferralReason, difficulty, energy,
        revokedByOperationId, note, createdAt,
    )

    companion object {
        fun from(e: CompletionLedgerEntity) = CompletionLedgerSnapshot(
            e.operationId, e.planItemId, e.commitmentId, e.actionType, e.actualMinutes, e.isEstimated,
            e.countsAsSession, e.effectiveDate, e.effectiveWeek, e.originalCommitmentWeek,
            e.deferralReason, e.difficulty, e.energy, e.revokedByOperationId, e.note, e.createdAt,
        )
    }
}

@Keep
@Serializable
data class RoutineBusyTemplateSnapshot(
    @SerialName("id") val id: String,
    @SerialName("dayOfWeekMask") val dayOfWeekMask: Int,
    @SerialName("startMin") val startMin: Int,
    @SerialName("endMin") val endMin: Int,
    @SerialName("label") val label: String,
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("createdAt") val createdAt: Long = 0L,
    @SerialName("updatedAt") val updatedAt: Long = 0L,
) {
    fun toEntity() = RoutineBusyTemplateEntity(id, dayOfWeekMask, startMin, endMin, label, enabled, createdAt, updatedAt)
    companion object {
        fun from(e: RoutineBusyTemplateEntity) = RoutineBusyTemplateSnapshot(e.id, e.dayOfWeekMask, e.startMin, e.endMin, e.label, e.enabled, e.createdAt, e.updatedAt)
    }
}

@Keep
@Serializable
data class AdHocBusyBlockSnapshot(
    @SerialName("id") val id: String,
    @SerialName("logicalDate") val logicalDate: String,
    @SerialName("startMin") val startMin: Int,
    @SerialName("endMin") val endMin: Int,
    @SerialName("label") val label: String,
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = AdHocBusyBlockEntity(id, logicalDate, startMin, endMin, label, createdAt)
    companion object {
        fun from(e: AdHocBusyBlockEntity) = AdHocBusyBlockSnapshot(e.id, e.logicalDate, e.startMin, e.endMin, e.label, e.createdAt)
    }
}

@Keep
@Serializable
data class ActionReceiptSnapshot(
    @SerialName("operationId") val operationId: String,
    @SerialName("commandType") val commandType: String,
    @SerialName("targetId") val targetId: String,
    @SerialName("expectedVersion") val expectedVersion: Int,
    @SerialName("status") val status: String,
    @SerialName("reversePayloadJson") val reversePayloadJson: String = "",
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = ActionReceiptEntity(operationId, commandType, targetId, expectedVersion, status, reversePayloadJson, createdAt)
    companion object {
        fun from(e: ActionReceiptEntity) = ActionReceiptSnapshot(e.operationId, e.commandType, e.targetId, e.expectedVersion, e.status, e.reversePayloadJson, e.createdAt)
    }
}

@Keep
@Serializable
data class DailyReviewSnapshot(
    @SerialName("logicalDate") val logicalDate: String,
    @SerialName("overallEnergy") val overallEnergy: String? = null,
    @SerialName("regimeTag") val regimeTag: String = "NORMAL",
    @SerialName("note") val note: String = "",
    @SerialName("createdAt") val createdAt: Long = 0L,
    @SerialName("updatedAt") val updatedAt: Long = 0L,
) {
    fun toEntity() = DailyReviewEntity(logicalDate, overallEnergy, regimeTag, note, createdAt, updatedAt)
    companion object {
        fun from(e: DailyReviewEntity) = DailyReviewSnapshot(e.logicalDate, e.overallEnergy, e.regimeTag, e.note, e.createdAt, e.updatedAt)
    }
}

@Keep
@Serializable
data class CalibrationStatSnapshotDto(
    @SerialName("statKey") val statKey: String,
    @SerialName("statType") val statType: String,
    @SerialName("posteriorValue") val posteriorValue: Double,
    @SerialName("effectiveSampleSize") val effectiveSampleSize: Double,
    @SerialName("censoredCount") val censoredCount: Int = 0,
    @SerialName("lastComputedAt") val lastComputedAt: Long = 0L,
    @SerialName("isUserReset") val isUserReset: Boolean = false,
) {
    fun toEntity() = CalibrationStatEntity(statKey, statType, posteriorValue, effectiveSampleSize, censoredCount, lastComputedAt, isUserReset)
    companion object {
        fun from(e: CalibrationStatEntity) = CalibrationStatSnapshotDto(e.statKey, e.statType, e.posteriorValue, e.effectiveSampleSize, e.censoredCount, e.lastComputedAt, e.isUserReset)
    }
}

@Keep
@Serializable
data class AiConsentReceiptSnapshot(
    @SerialName("id") val id: String,
    @SerialName("endpoint") val endpoint: String,
    @SerialName("fieldSummaryJson") val fieldSummaryJson: String,
    @SerialName("createdAt") val createdAt: Long = 0L,
) {
    fun toEntity() = AiConsentReceiptEntity(id, endpoint, fieldSummaryJson, createdAt)
    companion object {
        fun from(e: AiConsentReceiptEntity) = AiConsentReceiptSnapshot(e.id, e.endpoint, e.fieldSummaryJson, e.createdAt)
    }
}

@Keep
@Serializable
data class BackupManifestSnapshot(
    @SerialName("id") val id: String,
    @SerialName("createdAt") val createdAt: Long,
    @SerialName("sha256") val sha256: String,
    @SerialName("serverReceiptId") val serverReceiptId: String,
    @SerialName("status") val status: String,
) {
    fun toEntity() = BackupManifestEntity(id, createdAt, sha256, serverReceiptId, status)
    companion object {
        fun from(e: BackupManifestEntity) = BackupManifestSnapshot(e.id, e.createdAt, e.sha256, e.serverReceiptId, e.status)
    }
}

@Keep
@Serializable
data class BackupPayloadV2(
    @SerialName("version") val version: Int = CURRENT_VERSION,
    @SerialName("exportedAt") val exportedAt: Long,
    @SerialName("profile") val profile: UserProfileSnapshot? = null,
    @SerialName("healthRecords") val healthRecords: List<LegacyHealthRecordSnapshot> = emptyList(),
    @SerialName("healthRecordsV2") val healthRecordsV2: List<HealthRecordV2Snapshot> = emptyList(),
    @SerialName("medications") val medications: List<MedicationSnapshot> = emptyList(),
    @SerialName("goals") val goals: List<LifeGoalSnapshot> = emptyList(),
    @SerialName("constraints") val constraints: List<ConstraintSnapshot> = emptyList(),
    @SerialName("plans") val plans: List<PlanSnapshot> = emptyList(),
    @SerialName("planItems") val planItems: List<PlanItemSnapshot> = emptyList(),
    @SerialName("checkIns") val checkIns: List<CheckInSnapshot> = emptyList(),
    @SerialName("riskAlerts") val riskAlerts: List<RiskAlertSnapshot> = emptyList(),
    @SerialName("commitments") val commitments: List<CommitmentSnapshot> = emptyList(),
    @SerialName("completionLedger") val completionLedger: List<CompletionLedgerSnapshot> = emptyList(),
    @SerialName("routineBusyTemplates") val routineBusyTemplates: List<RoutineBusyTemplateSnapshot> = emptyList(),
    @SerialName("adHocBusyBlocks") val adHocBusyBlocks: List<AdHocBusyBlockSnapshot> = emptyList(),
    @SerialName("actionReceipts") val actionReceipts: List<ActionReceiptSnapshot> = emptyList(),
    @SerialName("dailyReviews") val dailyReviews: List<DailyReviewSnapshot> = emptyList(),
    @SerialName("calibrationStats") val calibrationStats: List<CalibrationStatSnapshotDto> = emptyList(),
    @SerialName("consentReceipts") val consentReceipts: List<AiConsentReceiptSnapshot> = emptyList(),
    @SerialName("backupManifests") val backupManifests: List<BackupManifestSnapshot> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION: Int = 2
    }
}
// endregion

enum class BackupRestoreErrorKind {
    INVALID_ENVELOPE,
    INTEGRITY_TAMPERED,
    WRONG_PASSWORD_OR_CORRUPT,
    UNSUPPORTED_VERSION,
    SCHEMA_OR_FK_INVALID,
}

class BackupRestoreException(
    val kind: BackupRestoreErrorKind,
    override val message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

data class ValidatedRestoreBundle(
    val sourceVersion: Int,
    val exportedAt: Long,
    val profile: UserProfileEntity?,
    val healthRecords: List<HealthRecordEntity>,
    val healthRecordsV2: List<HealthRecordV2Entity>,
    val medications: List<MedicationEntity>,
    val goals: List<LifeGoalEntity>,
    val constraints: List<ConstraintEntity>,
    val plans: List<PlanEntity>,
    val planItems: List<PlanItemEntity>,
    val checkIns: List<CheckInEntity>,
    val riskAlerts: List<RiskAlertEntity>,
    val commitments: List<CommitmentEntity>,
    val completionLedger: List<CompletionLedgerEntity>,
    val routineBusyTemplates: List<RoutineBusyTemplateEntity>,
    val adHocBusyBlocks: List<AdHocBusyBlockEntity>,
    val actionReceipts: List<ActionReceiptEntity>,
    val dailyReviews: List<DailyReviewEntity>,
    val calibrationStats: List<CalibrationStatEntity>,
    val consentReceipts: List<AiConsentReceiptEntity>,
    val backupManifests: List<BackupManifestEntity>,
)

/**
 * Compile-time `kotlinx.serialization` codec + sandboxed validator for portable `.lhpenc` V2
 * encrypted backups (and read-only legacy V1 backup compatibility via Gson).
 *
 * Guarantees:
 * - Zero API keys / companion credentials exported.
 * - Device-specific hardware step snapshots (`on_device_sensor:type_step_counter`) excluded on restore.
 * - Password arrays ALWAYS wiped in `try/finally`.
 * - Wrong password, tampered ciphertext/SHA-256, corrupt JSON, or broken FK fails inside the
 *   in-memory sandbox BEFORE touching Room (T14).
 */
object BackupV2Codec {
    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = true
    }

    private val legacyGson: Gson = Gson()

    fun encodePayloadV2(payload: BackupPayloadV2): String = json.encodeToString(payload)

    fun decodePayloadV2(rawJson: String): BackupPayloadV2 = json.decodeFromString(rawJson)

    fun encryptToLhpEnc(payload: BackupPayloadV2, password: CharArray): Pair<String, LhpEncFileEnvelope> {
        try {
            val plaintext = encodePayloadV2(payload)
            val cryptoEnvelope = BackupCrypto.encrypt(plaintext, password)
            val lhpEnvelope = LhpEncFileEnvelope(
                magic = LhpEncFileEnvelope.MAGIC,
                formatVersion = LhpEncFileEnvelope.FORMAT_VERSION,
                createdAt = cryptoEnvelope.createdAt,
                salt = cryptoEnvelope.salt,
                nonce = cryptoEnvelope.nonce,
                ciphertext = cryptoEnvelope.ciphertext,
                sha256 = cryptoEnvelope.sha256,
            )
            return json.encodeToString(lhpEnvelope) to lhpEnvelope
        } finally {
            password.fill('\u0000')
        }
    }

    /**
     * Decrypts either a V2 `.lhpenc` envelope OR a legacy V1 `BackupEnvelopeDto` JSON string,
     * validates schema/version/units/FKs completely in sandbox memory, and returns a ready-to-apply
     * [ValidatedRestoreBundle]. Throws [BackupRestoreException] on any integrity/auth/FK failure.
     */
    fun decryptAndValidateInSandbox(
        rawEnvelopeText: String,
        password: CharArray,
    ): ValidatedRestoreBundle {
        try {
            val trimmed = rawEnvelopeText.trim()
            if (trimmed.isEmpty()) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.INVALID_ENVELOPE,
                    "备份文件内容为空，原数据库保持完好未改动",
                )
            }

            val cryptoEnvelope = parseEnvelope(trimmed)
            val decryptedPlaintext = try {
                BackupCrypto.decrypt(cryptoEnvelope, password)
            } catch (error: IllegalArgumentException) {
                val msg = error.message.orEmpty()
                if ("完整性" in msg || "sha256" in msg.lowercase()) {
                    throw BackupRestoreException(
                        BackupRestoreErrorKind.INTEGRITY_TAMPERED,
                        "备份文件完整性校验失败（文件可能已被篡改或损坏），原数据库完好无损",
                        error,
                    )
                }
                throw BackupRestoreException(
                    BackupRestoreErrorKind.WRONG_PASSWORD_OR_CORRUPT,
                    "备份解密失败：$msg；原数据库完好无损",
                    error,
                )
            } catch (error: GeneralSecurityException) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.WRONG_PASSWORD_OR_CORRUPT,
                    "恢复密码错误或密文已被篡改（AES-GCM 认证失败），原数据库完好无损",
                    error,
                )
            } catch (error: Exception) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.WRONG_PASSWORD_OR_CORRUPT,
                    "备份解压或解密失败，请核对密码和文件完整性；原数据库完好无损",
                    error,
                )
            }

            return parseAndValidatePlaintextInSandbox(decryptedPlaintext)
        } finally {
            password.fill('\u0000')
        }
    }

    fun parseAndValidatePlaintextInSandbox(plaintextJson: String): ValidatedRestoreBundle {
        val version = detectPayloadVersion(plaintextJson)
            ?: throw BackupRestoreException(
                BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                "无法识别备份内容结构，原数据库完好无损",
            )

        return when (version) {
            BackupPayloadV2.CURRENT_VERSION -> {
                val payload = try {
                    decodePayloadV2(plaintextJson)
                } catch (error: Exception) {
                    throw BackupRestoreException(
                        BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                        "V2 备份内容解析失败：${error.message}；原数据库完好无损",
                        error,
                    )
                }
                validateAndBuildBundleFromV2(payload)
            }
            1 -> {
                val rawV1 = try {
                    legacyGson.fromJson(plaintextJson, BackupPayload::class.java)
                        ?: error("empty v1 payload")
                } catch (error: Exception) {
                    throw BackupRestoreException(
                        BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                        "V1 备份内容解析失败：${error.message}；原数据库完好无损",
                        error,
                    )
                }
                val normalized = BackupV1Compatibility.normalizeBackupPayloadV1(rawV1)
                validateAndBuildBundleFromV1(normalized)
            }
            else -> throw BackupRestoreException(
                BackupRestoreErrorKind.UNSUPPORTED_VERSION,
                "不支持的备份版本（version=$version），请升级应用后再恢复；原数据库完好无损",
            )
        }
    }

    private fun parseEnvelope(trimmed: String): BackupEnvelopeDto {
        if (trimmed.contains("\"magic\"") && trimmed.contains(LhpEncFileEnvelope.MAGIC)) {
            val lhp = try {
                json.decodeFromString<LhpEncFileEnvelope>(trimmed)
            } catch (error: Exception) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.INVALID_ENVELOPE,
                    "无法解析 .lhpenc 加密包头，请确认文件完整；原数据库完好无损",
                    error,
                )
            }
            if (lhp.magic != LhpEncFileEnvelope.MAGIC) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.INVALID_ENVELOPE,
                    "无效的 .lhpenc 文件标识，原数据库完好无损",
                )
            }
            if (lhp.formatVersion !in 1..LhpEncFileEnvelope.FORMAT_VERSION) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.UNSUPPORTED_VERSION,
                    "不支持的 .lhpenc 格式版本（${lhp.formatVersion}），原数据库完好无损",
                )
            }
            return BackupEnvelopeDto(
                version = lhp.formatVersion,
                createdAt = lhp.createdAt,
                salt = lhp.salt,
                nonce = lhp.nonce,
                ciphertext = lhp.ciphertext,
                sha256 = lhp.sha256,
            )
        }

        // Legacy V1 Companion BackupEnvelopeDto fallback
        val legacy = try {
            legacyGson.fromJson(trimmed, BackupEnvelopeDto::class.java)
        } catch (error: Exception) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.INVALID_ENVELOPE,
                "不是有效的加密备份文件，原数据库完好无损",
                error,
            )
        }
        if (legacy == null ||
            legacy.salt.isNullOrBlank() ||
            legacy.nonce.isNullOrBlank() ||
            legacy.ciphertext.isNullOrBlank() ||
            legacy.sha256.isNullOrBlank()
        ) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.INVALID_ENVELOPE,
                "加密备份缺少必要字段（salt/nonce/ciphertext/sha256），原数据库完好无损",
            )
        }
        return legacy
    }

    private fun detectPayloadVersion(plaintextJson: String): Int? = runCatching {
        val obj = com.google.gson.JsonParser.parseString(plaintextJson).asJsonObject
        obj.get("version")?.asInt
    }.getOrNull()

    private fun validateAndBuildBundleFromV2(payload: BackupPayloadV2): ValidatedRestoreBundle {
        val profile = payload.profile?.toEntity()
        val goals = payload.goals.map { it.toEntity() }
        val plans = payload.plans.map { it.toEntity() }
        val planItems = payload.planItems.map { it.toEntity() }
        val commitments = payload.commitments.map { it.toEntity() }
        val ledger = payload.completionLedger.map { it.toEntity() }
        val healthV2 = payload.healthRecordsV2
            .map { it.toEntity() }
            .filterNot {
                it.source == OnDeviceStepSnapshot.SOURCE ||
                    it.granularity == HealthGranularity.SINCE_BOOT_DELTA
            }
        val legacyHealth = payload.healthRecords
            .map { it.toEntity() }
            .filterNot { it.source == OnDeviceStepSnapshot.SOURCE }

        validateReferentialAndDomainIntegrity(
            goals = goals,
            plans = plans,
            planItems = planItems,
            commitments = commitments,
            ledger = ledger,
            healthRecordsV2 = healthV2,
        )

        return ValidatedRestoreBundle(
            sourceVersion = payload.version,
            exportedAt = payload.exportedAt,
            profile = profile,
            healthRecords = legacyHealth,
            healthRecordsV2 = healthV2,
            medications = payload.medications.map { it.toEntity() },
            goals = goals,
            constraints = payload.constraints.map { it.toEntity() },
            plans = plans,
            planItems = planItems,
            checkIns = payload.checkIns.map { it.toEntity() },
            riskAlerts = payload.riskAlerts.map { it.toEntity() },
            commitments = commitments,
            completionLedger = ledger,
            routineBusyTemplates = payload.routineBusyTemplates.map { it.toEntity() },
            adHocBusyBlocks = payload.adHocBusyBlocks.map { it.toEntity() },
            actionReceipts = payload.actionReceipts.map { it.toEntity() },
            dailyReviews = payload.dailyReviews.map { it.toEntity() },
            calibrationStats = payload.calibrationStats.map { it.toEntity() },
            consentReceipts = payload.consentReceipts.map { it.toEntity() },
            backupManifests = payload.backupManifests.map { it.toEntity() },
        )
    }

    private fun validateAndBuildBundleFromV1(payload: BackupPayload): ValidatedRestoreBundle {
        val legacyHealth = payload.healthRecords
            .filterNot { it.source == OnDeviceStepSnapshot.SOURCE }
        val convertedV2 = legacyHealth.map { legacy ->
            val norm = HealthNormalizationPolicy.normalize(
                rawKind = legacy.kind,
                rawValue = legacy.value,
                rawUnit = legacy.unit,
                measurementContext = if (HealthMetricKind.normalizeKind(legacy.kind) == HealthMetricKind.RESTING_HEART_RATE) {
                    HealthMeasurementContext.RESTING
                } else {
                    HealthMeasurementContext.UNSPECIFIED
                },
                observedAtMs = legacy.observedAt,
                forceConfirmedOutlier = true,
            )
            HealthRecordV2Entity(
                id = legacy.id,
                kind = norm.kind,
                measurementGroupId = null,
                rawValue = legacy.value,
                rawUnit = norm.rawUnit,
                canonicalValue = norm.canonicalValue,
                canonicalUnit = norm.canonicalUnit,
                measurementContext = norm.measurementContext,
                granularity = when {
                    legacy.source == "manual:iqoo_watch_gt_e2b" -> HealthGranularity.DAILY_TOTAL
                    legacy.source.startsWith("health_connect:") &&
                        norm.kind in setOf(
                            HealthMetricKind.STEPS,
                            HealthMetricKind.DISTANCE,
                            HealthMetricKind.ACTIVE_CALORIES,
                            HealthMetricKind.SLEEP,
                        ) -> HealthGranularity.INTERVAL
                    else -> HealthGranularity.INSTANT
                },
                logicalDate = HealthNormalizationPolicy.logicalDateOf(legacy.observedAt),
                observedStartAt = legacy.observedAt,
                observedEndAt = legacy.observedAt,
                recordedAt = legacy.observedAt,
                timezone = payload.profile?.timezone?.ifBlank { "Asia/Shanghai" } ?: "Asia/Shanghai",
                source = legacy.source,
                verificationState = norm.verificationState,
                rawSourceExcerpt = "",
            )
        }

        validateReferentialAndDomainIntegrity(
            goals = payload.goals,
            plans = payload.plans,
            planItems = payload.planItems,
            commitments = emptyList(),
            ledger = emptyList(),
            healthRecordsV2 = convertedV2,
        )

        return ValidatedRestoreBundle(
            sourceVersion = 1,
            exportedAt = payload.exportedAt,
            profile = payload.profile,
            healthRecords = legacyHealth,
            healthRecordsV2 = convertedV2,
            medications = payload.medications,
            goals = payload.goals,
            constraints = payload.constraints,
            plans = payload.plans,
            planItems = payload.planItems,
            checkIns = payload.checkIns,
            riskAlerts = payload.riskAlerts,
            commitments = emptyList(),
            completionLedger = emptyList(),
            routineBusyTemplates = emptyList(),
            adHocBusyBlocks = emptyList(),
            actionReceipts = emptyList(),
            dailyReviews = emptyList(),
            calibrationStats = emptyList(),
            consentReceipts = payload.consentReceipts,
            backupManifests = payload.backupManifests,
        )
    }

    private fun validateReferentialAndDomainIntegrity(
        goals: List<LifeGoalEntity>,
        plans: List<PlanEntity>,
        planItems: List<PlanItemEntity>,
        commitments: List<CommitmentEntity>,
        ledger: List<CompletionLedgerEntity>,
        healthRecordsV2: List<HealthRecordV2Entity>,
    ) {
        val goalIds = goals.map { it.id }.toSet()
        val planIds = plans.map { it.id }.toSet()
        val itemIds = planItems.map { it.id }.toSet()
        val commitmentIds = commitments.map { it.id }.toSet()

        if (plans.any { it.id.isBlank() } || planItems.any { it.id.isBlank() }) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                "备份校验失败：存在空主键的计划记录，原数据库完好无损",
            )
        }
        val brokenPlanItem = planItems.firstOrNull { it.planId !in planIds }
        if (brokenPlanItem != null) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                "备份外键校验失败：任务 ${brokenPlanItem.id} 引用了不存在的计划 ${brokenPlanItem.planId}，原数据库完好无损",
            )
        }
        val brokenCommitment = commitments.firstOrNull { it.goalId != null && it.goalId !in goalIds }
        if (brokenCommitment != null) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                "备份外键校验失败：承诺 ${brokenCommitment.id} 引用了不存在的目标 ${brokenCommitment.goalId}，原数据库完好无损",
            )
        }
        val brokenLedgerItem = ledger.firstOrNull { it.planItemId !in itemIds }
        if (brokenLedgerItem != null) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                "备份外键校验失败：账本记录 ${brokenLedgerItem.operationId} 引用了不存在的任务 ${brokenLedgerItem.planItemId}，原数据库完好无损",
            )
        }
        val brokenLedgerCommitment = ledger.firstOrNull { it.commitmentId != null && it.commitmentId !in commitmentIds }
        if (brokenLedgerCommitment != null) {
            throw BackupRestoreException(
                BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                "备份外键校验失败：账本记录 ${brokenLedgerCommitment.operationId} 引用了不存在的承诺 ${brokenLedgerCommitment.commitmentId}，原数据库完好无损",
            )
        }
        for (record in healthRecordsV2) {
            if (record.id.isBlank() || record.logicalDate.isBlank() || !record.rawValue.isFinite()) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                    "备份健康数据校验失败：记录 ${record.id} 存在非法数值或缺失日期，原数据库完好无损",
                )
            }
            if (record.verificationState == HealthVerificationState.CONFIRMED &&
                (record.canonicalValue == null || !record.canonicalValue.isFinite())
            ) {
                throw BackupRestoreException(
                    BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID,
                    "备份健康数据单位校验失败：已确认记录 ${record.id} 缺少标准换算值，原数据库完好无损",
                )
            }
        }
    }
}

/**
 * Pure JVM policy for F9 persistent SAF rolling `.lhpenc` backups & 14-day gentle reminder banner.
 */
object SafBackupPolicy {
    const val FILE_EXTENSION: String = ".lhpenc"
    const val FILE_PREFIX: String = "life-health-backup-"
    const val MAX_ROLLING_FILES: Int = 5
    const val REMINDER_INTERVAL_DAYS: Long = 14L
    const val REMINDER_INTERVAL_MS: Long = REMINDER_INTERVAL_DAYS * 24L * 60L * 60L * 1000L

    private val FILE_TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun buildRollingFileName(
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val stamp = Instant.ofEpochMilli(nowMs).atZone(zoneId).format(FILE_TS_FMT)
        return "$FILE_PREFIX$stamp$FILE_EXTENSION"
    }

    /**
     * Given existing file names in the user's SAF backup tree, returns the oldest rolling
     * `.lhpenc` files that should be pruned to retain at most [maxKeep] newest files.
     */
    fun selectFilesToPrune(
        existingFileNames: List<String>,
        maxKeep: Int = MAX_ROLLING_FILES,
    ): List<String> {
        val keep = maxKeep.coerceAtLeast(1)
        val managed = existingFileNames
            .filter { it.startsWith(FILE_PREFIX) && it.endsWith(FILE_EXTENSION) }
            .sorted() // ISO-like YYYYMMDD-HHmmss sorts chronologically
        return if (managed.size <= keep) emptyList() else managed.take(managed.size - keep)
    }

    /**
     * F9 gentle backup reminder: only reminds when there is unbacked-up data AND at least 14 days
     * have passed since the last successful encrypted backup (or since initial data write if never backed up).
     */
    fun shouldShowBackupReminder(
        lastBackupAtMs: Long,
        lastDataWriteAtMs: Long,
        firstDataWriteAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (lastDataWriteAtMs <= 0L) return false
        return if (lastBackupAtMs <= 0L) {
            val anchor = if (firstDataWriteAtMs > 0L) firstDataWriteAtMs else lastDataWriteAtMs
            nowMs - anchor >= REMINDER_INTERVAL_MS
        } else {
            lastDataWriteAtMs > lastBackupAtMs && (nowMs - lastBackupAtMs) >= REMINDER_INTERVAL_MS
        }
    }

    fun daysSinceLastBackup(lastBackupAtMs: Long, nowMs: Long): Long? {
        if (lastBackupAtMs <= 0L || nowMs < lastBackupAtMs) return null
        return (nowMs - lastBackupAtMs) / (24L * 60L * 60L * 1000L)
    }
}
