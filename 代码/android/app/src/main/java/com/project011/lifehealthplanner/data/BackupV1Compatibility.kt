package com.project011.lifehealthplanner.data

import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity

/**
 * Normalizes v1 Gson-deserialized backup payloads where newly added Kotlin non-null properties on
 * [PlanItemEntity] may be populated with JVM zero/null defaults via Gson's UnsafeAllocator.
 */
object BackupV1Compatibility {
    private const val MIN_ESTIMATED_MINUTES = 15
    private const val DEFAULT_ESTIMATED_MINUTES = 30
    private const val DEFAULT_MIN_CHUNK_MINUTES = 25
    private const val DEFAULT_INTENSITY_LEVEL = "light"
    private const val DEFAULT_EMPTY_JSON_ARRAY = "[]"
    private const val DEFAULT_STATUS = "planned"
    private const val DEFAULT_ENERGY = "medium"
    private const val DEFAULT_DOMAIN = "life"
    private const val DEFAULT_VERSION = 1

    fun normalizePlanItemFromV1Backup(
        item: PlanItemEntity,
        fallbackUpdatedAt: Long = 0L,
    ): PlanItemEntity {
        val inferredEstimatedMinutes = when {
            item.estimatedMinutes > 0 -> item.estimatedMinutes
            item.endAt > item.startAt -> maxOf(
                MIN_ESTIMATED_MINUTES,
                ((item.endAt - item.startAt) / 60_000L).toInt(),
            )
            else -> DEFAULT_ESTIMATED_MINUTES
        }
        val normalizedUpdatedAt = when {
            item.updatedAt > 0L -> item.updatedAt
            fallbackUpdatedAt > 0L -> fallbackUpdatedAt
            item.startAt > 0L -> item.startAt
            else -> 0L
        }
        val normalizedCommitmentId = item.commitmentId?.takeIf { it.isNotBlank() }

        // Construct directly instead of calling item.copy(...) so Kotlin does not throw NPE when
        // reading non-null String properties left null by Gson UnsafeAllocator.
        return PlanItemEntity(
            id = normalizeNonNullAllowEmpty(item.id, ""),
            planId = normalizeNonNullAllowEmpty(item.planId, ""),
            domain = normalizeNonBlankString(item.domain, DEFAULT_DOMAIN),
            title = normalizeNonNullAllowEmpty(item.title, ""),
            description = normalizeNonNullAllowEmpty(item.description, ""),
            startAt = item.startAt,
            endAt = item.endAt,
            priority = item.priority,
            energy = normalizeNonBlankString(item.energy, DEFAULT_ENERGY),
            estimatedCost = item.estimatedCost,
            goalIdsJson = normalizeNonBlankString(item.goalIdsJson, DEFAULT_EMPTY_JSON_ARRAY),
            reminderMinutesJson = normalizeNonBlankString(item.reminderMinutesJson, DEFAULT_EMPTY_JSON_ARRAY),
            safetyTagsJson = normalizeNonBlankString(item.safetyTagsJson, DEFAULT_EMPTY_JSON_ARRAY),
            status = normalizeNonBlankString(item.status, DEFAULT_STATUS),
            commitmentId = normalizedCommitmentId,
            estimatedMinutes = inferredEstimatedMinutes,
            intensityLevel = normalizeNonBlankString(item.intensityLevel, DEFAULT_INTENSITY_LEVEL),
            splittable = item.splittable,
            minChunkMinutes = if (item.minChunkMinutes > 0) item.minChunkMinutes else DEFAULT_MIN_CHUNK_MINUTES,
            setupCommuteMinutes = item.setupCommuteMinutes.coerceAtLeast(0),
            recoveryMinutes = item.recoveryMinutes.coerceAtLeast(0),
            isLocked = item.isLocked,
            postponeCount = item.postponeCount.coerceAtLeast(0),
            dependsOnJson = normalizeNonBlankString(item.dependsOnJson, DEFAULT_EMPTY_JSON_ARRAY),
            version = if (item.version > 0) item.version else DEFAULT_VERSION,
            updatedAt = normalizedUpdatedAt,
        )
    }

    fun normalizeBackupPayloadV1(payload: BackupPayload): BackupPayload {
        val plans = normalizeList<PlanEntity>(payload.plans)
        val planCreatedAtById = plans.associate { it.id to it.createdAt }
        val normalizedPlanItems = normalizeList<PlanItemEntity>(payload.planItems).map { item ->
            val safePlanId = normalizeNonNullAllowEmpty(item.planId, "")
            val fallbackTs = planCreatedAtById[safePlanId]
                ?.takeIf { it > 0L }
                ?: payload.exportedAt.takeIf { it > 0L }
                ?: 0L
            normalizePlanItemFromV1Backup(item, fallbackUpdatedAt = fallbackTs)
        }
        return BackupPayload(
            version = if (payload.version > 0) payload.version else 1,
            exportedAt = payload.exportedAt,
            profile = payload.profile,
            healthRecords = normalizeList(payload.healthRecords),
            medications = normalizeList(payload.medications),
            goals = normalizeList(payload.goals),
            constraints = normalizeList(payload.constraints),
            plans = plans,
            planItems = normalizedPlanItems,
            checkIns = normalizeList(payload.checkIns),
            riskAlerts = normalizeList(payload.riskAlerts),
            calendarLinks = normalizeList(payload.calendarLinks),
            consentReceipts = normalizeList(payload.consentReceipts),
            backupManifests = normalizeList(payload.backupManifests),
        )
    }

    private fun normalizeNonBlankString(value: Any?, defaultValue: String): String =
        (value as? String)?.takeIf { it.isNotBlank() } ?: defaultValue

    private fun normalizeNonNullAllowEmpty(value: Any?, defaultValue: String): String =
        (value as? String) ?: defaultValue

    @Suppress("UNCHECKED_CAST")
    private fun <T> normalizeList(value: Any?): List<T> =
        (value as? List<T>) ?: emptyList()
}
