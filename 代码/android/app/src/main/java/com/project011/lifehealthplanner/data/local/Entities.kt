package com.project011.lifehealthplanner.data.local

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Keep
@Entity(tableName = "user_profile")
data class UserProfileEntity(
    @PrimaryKey val id: Int = 1,
    val displayName: String = "",
    val birthDate: String = "",
    val ageBand: String = "18-29",
    val heightCm: Double? = null,
    val weightKg: Double? = null,
    val region: String = "",
    val emergencyNumber: String = "",
    val conditionsJson: String = "[]",
    val allergiesJson: String = "[]",
    val preferencesJson: String = "[]",
    val workSchedule: String = "",
    val sleepHours: Double = 8.0,
    val weeklyBudget: Double? = null,
    val timezone: String = "",
    val appLockEnabled: Boolean = true,
    val onboardingComplete: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(tableName = "health_records", indices = [Index("kind"), Index("observedAt")])
data class HealthRecordEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val value: Double,
    val unit: String,
    val observedAt: Long,
    val source: String,
)

@Keep
@Entity(tableName = "medications", indices = [Index("activeIngredient")])
data class MedicationEntity(
    @PrimaryKey val id: String,
    val name: String,
    val activeIngredient: String,
    val dose: String,
    val schedule: String,
    val contraindications: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(tableName = "life_goals", indices = [Index("domain"), Index("status")])
data class LifeGoalEntity(
    @PrimaryKey val id: String,
    val domain: String,
    val title: String,
    val target: String,
    val priority: Int,
    val targetDate: Long? = null,
    val status: String = "active",
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(tableName = "constraints", indices = [Index("kind")])
data class ConstraintEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val details: String,
    val isHard: Boolean,
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(tableName = "plans", indices = [Index("periodStart"), Index("status")])
data class PlanEntity(
    @PrimaryKey val id: String,
    val title: String,
    val periodStart: Long,
    val periodEnd: Long,
    val status: String,
    val riskLevel: String,
    val riskMessage: String,
    val summary: String,
    val rationaleJson: String = "[]",
    val reviewQuestionsJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "plan_items",
    foreignKeys = [
        ForeignKey(
            entity = PlanEntity::class,
            parentColumns = ["id"],
            childColumns = ["planId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("planId"),
        Index("startAt"),
        Index("status"),
        Index("commitmentId"),
    ],
)
data class PlanItemEntity(
    @PrimaryKey val id: String,
    val planId: String,
    val domain: String,
    val title: String,
    val description: String,
    val startAt: Long,
    val endAt: Long,
    val priority: Int,
    val energy: String,
    val estimatedCost: Double,
    val goalIdsJson: String = "[]",
    val reminderMinutesJson: String = "[]",
    val safetyTagsJson: String = "[]",
    val status: String = "planned",
    val commitmentId: String? = null,
    val estimatedMinutes: Int = 30,
    val intensityLevel: String = "light",
    val splittable: Boolean = false,
    val minChunkMinutes: Int = 25,
    val setupCommuteMinutes: Int = 0,
    val recoveryMinutes: Int = 0,
    val isLocked: Boolean = false,
    val postponeCount: Int = 0,
    val dependsOnJson: String = "[]",
    val version: Int = 1,
    val updatedAt: Long = 0L,
)

@Keep
@Entity(
    tableName = "check_ins",
    indices = [Index("planItemId"), Index("createdAt")],
)
data class CheckInEntity(
    @PrimaryKey val id: String,
    val planItemId: String,
    val status: String,
    val difficulty: Int,
    val energy: Int,
    val note: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(tableName = "risk_alerts", indices = [Index("level"), Index("createdAt")])
data class RiskAlertEntity(
    @PrimaryKey val id: String,
    val level: String,
    val message: String,
    val source: String,
    val createdAt: Long = System.currentTimeMillis(),
    val resolvedAt: Long? = null,
)

@Keep
@Entity(tableName = "calendar_links")
data class CalendarLinkEntity(
    @PrimaryKey val planItemId: String,
    val eventId: Long,
    val calendarId: Long,
)

@Keep
@Entity(tableName = "ai_consent_receipts", indices = [Index("createdAt")])
data class AiConsentReceiptEntity(
    @PrimaryKey val id: String,
    val endpoint: String,
    val fieldSummaryJson: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(tableName = "backup_manifests", indices = [Index("createdAt")])
data class BackupManifestEntity(
    @PrimaryKey val id: String,
    val createdAt: Long,
    val sha256: String,
    val serverReceiptId: String,
    val status: String,
)

@Keep
@Entity(
    tableName = "commitments",
    foreignKeys = [
        ForeignKey(
            entity = LifeGoalEntity::class,
            parentColumns = ["id"],
            childColumns = ["goalId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index("goalId"),
        Index("periodKey"),
        Index("status"),
        Index("kind"),
    ],
)
data class CommitmentEntity(
    @PrimaryKey val id: String,
    val goalId: String? = null,
    val kind: String,
    val unit: String,
    val targetAmount: Int,
    val minSessionMinutes: Int = 15,
    val periodKey: String,
    val timezone: String,
    val domain: String,
    val title: String,
    val priority: Int = 3,
    val splittable: Boolean = false,
    val minChunkMinutes: Int = 25,
    val defaultDurationMinutes: Int = 30,
    val energyDemand: String = "medium",
    val intensityLevel: String = "light",
    val deadlineAt: Long? = null,
    val status: String = "active",
    val version: Int = 1,
    val changeReason: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "completion_ledger",
    foreignKeys = [
        ForeignKey(
            entity = PlanItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["planItemId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = CommitmentEntity::class,
            parentColumns = ["id"],
            childColumns = ["commitmentId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index("planItemId"),
        Index("commitmentId"),
        Index("effectiveWeek"),
        Index("originalCommitmentWeek"),
        Index("createdAt"),
    ],
)
data class CompletionLedgerEntity(
    @PrimaryKey val operationId: String,
    val planItemId: String,
    val commitmentId: String? = null,
    val actionType: String,
    val actualMinutes: Int? = null,
    val isEstimated: Boolean = false,
    val countsAsSession: Boolean = false,
    val effectiveDate: String,
    val effectiveWeek: String,
    val originalCommitmentWeek: String,
    val deferralReason: String? = null,
    val difficulty: Int? = null,
    val energy: Int? = null,
    val revokedByOperationId: String? = null,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "routine_busy_templates",
    indices = [Index("enabled")],
)
data class RoutineBusyTemplateEntity(
    @PrimaryKey val id: String,
    val dayOfWeekMask: Int,
    val startMin: Int,
    val endMin: Int,
    val label: String,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "ad_hoc_busy_blocks",
    indices = [Index("logicalDate")],
)
data class AdHocBusyBlockEntity(
    @PrimaryKey val id: String,
    val logicalDate: String,
    val startMin: Int,
    val endMin: Int,
    val label: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "action_receipts",
    indices = [Index("targetId"), Index("createdAt")],
)
data class ActionReceiptEntity(
    @PrimaryKey val operationId: String,
    val commandType: String,
    val targetId: String,
    val expectedVersion: Int,
    val status: String,
    val reversePayloadJson: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "sync_outbox",
    foreignKeys = [
        ForeignKey(
            entity = PlanItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["planItemId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("planItemId"),
        Index("syncStatus"),
        Index("targetType"),
        Index("updatedAt"),
    ],
)
data class SyncOutboxEntity(
    @PrimaryKey val outboxId: String,
    val targetType: String,
    val planItemId: String,
    val itemVersion: Int,
    val desiredAction: String,
    val syncStatus: String,
    val retryCount: Int = 0,
    val lastError: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

// region Stage 2 Entities (health_records_v2, daily_reviews, calibration_stats, step_anchors)
@Keep
@Entity(
    tableName = "health_records_v2",
    indices = [
        Index("kind"),
        Index("logicalDate"),
        Index("measurementGroupId"),
        Index("verificationState"),
        Index("observedEndAt"),
        Index(value = ["kind", "logicalDate"]),
    ],
)
data class HealthRecordV2Entity(
    @PrimaryKey val id: String,
    val kind: String,
    val measurementGroupId: String? = null,
    val rawValue: Double,
    val rawUnit: String,
    val canonicalValue: Double? = null,
    val canonicalUnit: String = "",
    val measurementContext: String = "unspecified",
    val granularity: String = "INSTANT",
    val logicalDate: String,
    val observedStartAt: Long,
    val observedEndAt: Long,
    val recordedAt: Long,
    val timezone: String,
    val source: String,
    val verificationState: String = "CONFIRMED",
    val rawSourceExcerpt: String = "",
)

@Keep
@Entity(
    tableName = "daily_reviews",
    indices = [Index("regimeTag"), Index("updatedAt")],
)
data class DailyReviewEntity(
    @PrimaryKey val logicalDate: String,
    val overallEnergy: String? = null,
    val regimeTag: String = "NORMAL",
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Keep
@Entity(
    tableName = "calibration_stats",
    indices = [Index("statType")],
)
data class CalibrationStatEntity(
    @PrimaryKey val statKey: String,
    val statType: String,
    val posteriorValue: Double,
    val effectiveSampleSize: Double,
    val censoredCount: Int = 0,
    val lastComputedAt: Long = System.currentTimeMillis(),
    val isUserReset: Boolean = false,
)

@Keep
@Entity(tableName = "step_anchors")
data class StepAnchorEntity(
    @PrimaryKey val logicalDate: String,
    val bootCount: Int,
    val baselineCounter: Long,
    val accumulatedBeforeReboot: Long,
    val lastCounter: Long,
    val firstObservedAt: Long,
    val lastObservedAt: Long,
    val coverageStatus: String,
)
// endregion
