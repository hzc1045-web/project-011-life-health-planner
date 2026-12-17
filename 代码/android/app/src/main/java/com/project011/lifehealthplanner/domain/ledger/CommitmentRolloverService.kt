package com.project011.lifehealthplanner.domain.ledger

import com.project011.lifehealthplanner.data.local.CommitmentEntity
import java.util.Locale

/**
 * Pure Kotlin Monday rollover service (F3 mitigation: eliminates cold blank Mondays).
 *
 * Clones the most recent historical active `WEEKLY_QUOTA` commitments into [targetWeekKey] with
 * deterministic IDs (`rollover:<rootSourceId>:<targetWeekKey>`) so repeated invocations are 100%
 * idempotent and never resurrect archived/paused quotas or roll over `ONE_OFF_MILESTONE` items.
 */
object CommitmentRolloverService {
    private const val ROLLOVER_ID_PREFIX: String = "rollover:"
    private const val CHANGE_REASON_PREFIX: String = "auto_rollover:"

    fun planRollover(
        existingCommitments: List<CommitmentEntity>,
        targetWeekKey: String,
        nowEpochMs: Long,
    ): List<CommitmentEntity> {
        require(CommitmentLedgerEngine.isIsoWeekKey(targetWeekKey)) {
            "targetWeekKey must be a valid ISO week key (YYYY-Www), got: $targetWeekKey"
        }

        val existingIds = existingCommitments.mapTo(hashSetOf()) { it.id }
        val targetWeekCommitments = existingCommitments.filter { it.periodKey == targetWeekKey }
        val targetRootIds = targetWeekCommitments.mapTo(hashSetOf()) { extractRootSourceId(it) }
        val targetLogicalKeys = targetWeekCommitments.mapTo(hashSetOf()) { logicalKey(it) }

        // Group all prior weekly quotas by lineage root so a newer archived/paused copy in W(n-1)
        // properly suppresses an older active copy in W(n-2), while an active chain rolls forward
        // from its latest week cleanly.
        val priorWeeklyQuotas = existingCommitments.filter { commitment ->
            commitment.kind.equals(CommitmentKind.WEEKLY_QUOTA, ignoreCase = true) &&
                CommitmentLedgerEngine.isIsoWeekKey(commitment.periodKey) &&
                CommitmentLedgerEngine.compareWeekKeys(commitment.periodKey, targetWeekKey) < 0
        }

        val latestPerRoot = priorWeeklyQuotas
            .groupBy { extractRootSourceId(it) }
            .values
            .mapNotNull { lineage ->
                lineage.maxWithOrNull(
                    compareBy<CommitmentEntity> {
                        CommitmentLedgerEngine.weekStartDate(it.periodKey)
                    }.thenBy { it.updatedAt }
                        .thenBy { it.createdAt }
                        .thenBy { it.id },
                )
            }

        // Also collapse any distinct roots that represent the exact same (domain, title)
        // by keeping the most recent state across weeks.
        val latestPerLogicalKey = latestPerRoot
            .groupBy { logicalKey(it) }
            .values
            .mapNotNull { group ->
                group.maxWithOrNull(
                    compareBy<CommitmentEntity> {
                        CommitmentLedgerEngine.weekStartDate(it.periodKey)
                    }.thenBy { it.updatedAt }
                        .thenBy { it.createdAt }
                        .thenBy { it.id },
                )
            }
            .sortedWith(
                compareByDescending<CommitmentEntity> { it.priority }
                    .thenBy { it.createdAt }
                    .thenBy { it.id },
            )

        val planned = mutableListOf<CommitmentEntity>()
        val plannedIds = hashSetOf<String>()
        val plannedRoots = hashSetOf<String>()
        val plannedKeys = hashSetOf<String>()

        for (source in latestPerLogicalKey) {
            if (!source.status.equals("active", ignoreCase = true)) continue

            val rootId = extractRootSourceId(source)
            val deterministicId = deterministicRolloverId(rootId, targetWeekKey)
            val key = logicalKey(source)

            if (
                deterministicId in existingIds ||
                deterministicId in plannedIds ||
                rootId in targetRootIds ||
                rootId in plannedRoots ||
                key in targetLogicalKeys ||
                key in plannedKeys
            ) {
                continue
            }

            planned += CommitmentEntity(
                id = deterministicId,
                goalId = source.goalId,
                kind = CommitmentKind.WEEKLY_QUOTA,
                unit = source.unit,
                targetAmount = source.targetAmount,
                minSessionMinutes = source.minSessionMinutes,
                periodKey = targetWeekKey,
                timezone = source.timezone,
                domain = source.domain,
                title = source.title,
                priority = source.priority,
                splittable = source.splittable,
                minChunkMinutes = source.minChunkMinutes,
                defaultDurationMinutes = source.defaultDurationMinutes,
                energyDemand = source.energyDemand,
                intensityLevel = source.intensityLevel,
                deadlineAt = null,
                status = "active",
                version = 1,
                changeReason = "$CHANGE_REASON_PREFIX${source.periodKey}:${source.id}",
                createdAt = nowEpochMs,
                updatedAt = nowEpochMs,
            )
            plannedIds += deterministicId
            plannedRoots += rootId
            plannedKeys += key
        }

        return planned
    }

    fun deterministicRolloverId(rootSourceId: String, targetWeekKey: String): String =
        "$ROLLOVER_ID_PREFIX$rootSourceId:$targetWeekKey"

    fun extractRootSourceId(commitment: CommitmentEntity): String {
        val id = commitment.id
        if (id.startsWith(ROLLOVER_ID_PREFIX)) {
            val withoutPrefix = id.removePrefix(ROLLOVER_ID_PREFIX)
            val lastColon = withoutPrefix.lastIndexOf(':')
            if (lastColon > 0) {
                val candidateRoot = withoutPrefix.substring(0, lastColon)
                if (candidateRoot.isNotBlank()) return candidateRoot
            }
        }
        return id
    }

    private fun logicalKey(commitment: CommitmentEntity): String =
        "${commitment.domain.trim().lowercase(Locale.ROOT)}|${commitment.title.trim().lowercase(Locale.ROOT)}"
}
