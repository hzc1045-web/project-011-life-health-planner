package com.project011.lifehealthplanner.domain.ledger

import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.domain.planner.WeekCommitmentDemand
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields

object LedgerActionType {
    const val COMPLETE: String = "COMPLETE"
    const val PARTIAL: String = "PARTIAL"
    const val SKIP: String = "SKIP"
    const val POSTPONE: String = "POSTPONE"
    const val REVOKE: String = "REVOKE"

    val PROGRESS_ACTIONS: Set<String> = setOf(COMPLETE, PARTIAL)
}

object CommitmentKind {
    const val WEEKLY_QUOTA: String = "WEEKLY_QUOTA"
    const val ONE_OFF_MILESTONE: String = "ONE_OFF_MILESTONE"
}

object CommitmentUnit {
    const val MINUTES: String = "MINUTES"
    const val SESSIONS: String = "SESSIONS"
}

data class CommitmentProgress(
    val commitmentId: String,
    val kind: String,
    val unit: String,
    val periodKey: String,
    val targetAmount: Int,
    val onTimeAmount: Int,
    val retroactiveAmount: Int,
    val carryoverFromPriorWeeksAmount: Int,
    val remainingOnTimeAmount: Int,
    val remainingRetroactiveAmount: Int,
    val onTimeRatio: Double,
    val retroactiveRatio: Double,
    val completedMinutesOnTime: Int,
    val completedMinutesRetroactive: Int,
    val completedSessionsOnTime: Int,
    val completedSessionsRetroactive: Int,
    val carryoverMinutesFromPriorWeeks: Int,
    val carryoverSessionsFromPriorWeeks: Int,
    val activeEntryCount: Int,
)

data class WeekCarryoverSummary(
    val targetWeekKey: String,
    val entryCount: Int,
    val totalMinutes: Int,
    val totalSessions: Int,
    val entries: List<CompletionLedgerEntity>,
)

data class WeekLedgerSummary(
    val targetWeekKey: String,
    val progressByCommitmentId: Map<String, CommitmentProgress>,
    val carryoverFromPriorWeeks: WeekCarryoverSummary,
)

/**
 * Pure Kotlin commitment progress & ISO-8601 week ledger engine (zero Android SDK dependencies).
 *
 * Single source of truth invariant: progress is ALWAYS derived from non-revoked
 * (`revokedByOperationId == null`) `COMPLETE`/`PARTIAL` rows in `completion_ledger` and never
 * from mutable counters.
 */
object CommitmentLedgerEngine {
    private val ISO_WEEK_FIELDS: WeekFields = WeekFields.ISO
    private val ISO_WEEK_REGEX: Regex = Regex("^(\\d{4})-W(\\d{2})$")

    fun weekKeyOf(date: LocalDate): String {
        val weekYear = date.get(ISO_WEEK_FIELDS.weekBasedYear())
        val weekNumber = date.get(ISO_WEEK_FIELDS.weekOfWeekBasedYear())
        return "${weekYear.toString().padStart(4, '0')}-W${weekNumber.toString().padStart(2, '0')}"
    }

    fun isIsoWeekKey(weekKey: String): Boolean = runCatching {
        weekStartDate(weekKey)
        true
    }.getOrDefault(false)

    fun weekStartDate(weekKey: String): LocalDate {
        val match = ISO_WEEK_REGEX.matchEntire(weekKey.trim())
            ?: throw IllegalArgumentException("Invalid ISO week key: $weekKey")
        val year = match.groupValues[1].toInt()
        val week = match.groupValues[2].toInt()
        require(week in 1..53) { "ISO week out of range: $weekKey" }
        // January 4 is always in ISO week 1 of its year.
        val weekOneMonday = LocalDate.of(year, 1, 4)
            .with(ISO_WEEK_FIELDS.dayOfWeek(), 1L)
        val monday = weekOneMonday.plusWeeks((week - 1).toLong())
        require(
            monday.get(ISO_WEEK_FIELDS.weekBasedYear()) == year &&
                monday.get(ISO_WEEK_FIELDS.weekOfWeekBasedYear()) == week,
        ) {
            "ISO week does not exist in year $year: $weekKey"
        }
        return monday
    }

    fun weekEndDate(weekKey: String): LocalDate = weekStartDate(weekKey).plusDays(6)

    fun previousWeekKey(weekKey: String): String =
        weekKeyOf(weekStartDate(weekKey).minusWeeks(1))

    fun nextWeekKey(weekKey: String): String =
        weekKeyOf(weekStartDate(weekKey).plusWeeks(1))

    /**
     * Number of calendar days remaining in the ISO week including [today] (Mon=7 .. Sun=1).
     */
    fun remainingDaysInWeek(today: LocalDate): Int =
        (8 - today.dayOfWeek.value).coerceIn(1, 7)

    fun compareWeekKeys(a: String, b: String): Int {
        val startA = runCatching { weekStartDate(a) }.getOrNull()
        val startB = runCatching { weekStartDate(b) }.getOrNull()
        return if (startA != null && startB != null) {
            startA.compareTo(startB)
        } else {
            a.compareTo(b)
        }
    }

    /**
     * Aggregates dual-metric progress for every commitment in [commitments]:
     * - **onTime**: completed within the commitment's own period (`effectiveWeek == periodKey &&
     *   originalCommitmentWeek == periodKey`; for `ONE_OFF_MILESTONE`, all non-revoked progress).
     * - **retroactive**: attributed to the commitment's original period
     *   (`originalCommitmentWeek == periodKey`), including cross-week catch-up done later without
     *   altering prior-week on-time history or polluting the later week's own quota.
     * - **carryoverFromPriorWeeks**: work executed during [targetWeekKey] whose
     *   `originalCommitmentWeek != targetWeekKey`, isolated from [targetWeekKey]'s own quota.
     */
    fun computeProgress(
        commitments: List<CommitmentEntity>,
        ledger: List<CompletionLedgerEntity>,
        targetWeekKey: String,
    ): Map<String, CommitmentProgress> {
        val activeProgressEntries = ledger.filter(::isActiveProgressEntry)
        val entriesByCommitmentId = activeProgressEntries
            .filter { !it.commitmentId.isNullOrBlank() }
            .groupBy { it.commitmentId!! }

        val result = LinkedHashMap<String, CommitmentProgress>(commitments.size)
        for (commitment in commitments) {
            val entries = entriesByCommitmentId[commitment.id].orEmpty()
            val isMilestone = commitment.kind.equals(CommitmentKind.ONE_OFF_MILESTONE, ignoreCase = true)

            val onTimeEntries = if (isMilestone) {
                entries
            } else {
                entries.filter { entry ->
                    entry.effectiveWeek == commitment.periodKey &&
                        entry.originalCommitmentWeek == commitment.periodKey
                }
            }

            val retroactiveEntries = if (isMilestone) {
                entries
            } else {
                entries.filter { entry ->
                    entry.originalCommitmentWeek == commitment.periodKey
                }
            }

            val carryoverEntries = entries.filter { entry ->
                entry.effectiveWeek == targetWeekKey &&
                    entry.originalCommitmentWeek != targetWeekKey
            }

            val onTimeMinutes = sumMinutes(onTimeEntries)
            val retroactiveMinutes = sumMinutes(retroactiveEntries)
            val carryoverMinutes = sumMinutes(carryoverEntries)

            val onTimeSessions = countSessions(onTimeEntries)
            val retroactiveSessions = countSessions(retroactiveEntries)
            val carryoverSessions = countSessions(carryoverEntries)

            val isSessionsUnit = commitment.unit.equals(CommitmentUnit.SESSIONS, ignoreCase = true)
            val onTimeAmount = if (isSessionsUnit) onTimeSessions else onTimeMinutes
            val retroactiveAmount = if (isSessionsUnit) retroactiveSessions else retroactiveMinutes
            val carryoverAmount = if (isSessionsUnit) carryoverSessions else carryoverMinutes

            val safeTarget = commitment.targetAmount.coerceAtLeast(0)
            val remainingOnTime = (safeTarget - onTimeAmount).coerceAtLeast(0)
            val remainingRetroactive = (safeTarget - retroactiveAmount).coerceAtLeast(0)
            val onTimeRatio = if (safeTarget > 0) {
                (onTimeAmount.toDouble() / safeTarget.toDouble()).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
            val retroactiveRatio = if (safeTarget > 0) {
                (retroactiveAmount.toDouble() / safeTarget.toDouble()).coerceIn(0.0, 1.0)
            } else {
                1.0
            }

            result[commitment.id] = CommitmentProgress(
                commitmentId = commitment.id,
                kind = commitment.kind,
                unit = commitment.unit,
                periodKey = commitment.periodKey,
                targetAmount = safeTarget,
                onTimeAmount = onTimeAmount,
                retroactiveAmount = retroactiveAmount,
                carryoverFromPriorWeeksAmount = carryoverAmount,
                remainingOnTimeAmount = remainingOnTime,
                remainingRetroactiveAmount = remainingRetroactive,
                onTimeRatio = onTimeRatio,
                retroactiveRatio = retroactiveRatio,
                completedMinutesOnTime = onTimeMinutes,
                completedMinutesRetroactive = retroactiveMinutes,
                completedSessionsOnTime = onTimeSessions,
                completedSessionsRetroactive = retroactiveSessions,
                carryoverMinutesFromPriorWeeks = carryoverMinutes,
                carryoverSessionsFromPriorWeeks = carryoverSessions,
                activeEntryCount = entries.size,
            )
        }
        return result
    }

    /**
     * Isolates all active completions executed in [targetWeekKey] that belong to an earlier
     * commitment week (`originalCommitmentWeek != targetWeekKey`), ensuring prior-week catch-up
     * never pollutes [targetWeekKey]'s own weekly quota metrics.
     */
    fun computeCarryoverFromPriorWeeks(
        ledger: List<CompletionLedgerEntity>,
        targetWeekKey: String,
    ): WeekCarryoverSummary {
        val carryoverEntries = ledger.filter { entry ->
            isActiveProgressEntry(entry) &&
                entry.effectiveWeek == targetWeekKey &&
                entry.originalCommitmentWeek != targetWeekKey
        }
        return WeekCarryoverSummary(
            targetWeekKey = targetWeekKey,
            entryCount = carryoverEntries.size,
            totalMinutes = sumMinutes(carryoverEntries),
            totalSessions = countSessions(carryoverEntries),
            entries = carryoverEntries,
        )
    }

    fun computeWeekSummary(
        commitments: List<CommitmentEntity>,
        ledger: List<CompletionLedgerEntity>,
        targetWeekKey: String,
    ): WeekLedgerSummary = WeekLedgerSummary(
        targetWeekKey = targetWeekKey,
        progressByCommitmentId = computeProgress(commitments, ledger, targetWeekKey),
        carryoverFromPriorWeeks = computeCarryoverFromPriorWeeks(ledger, targetWeekKey),
    )

    /**
     * Converts active remaining commitments into [WeekCommitmentDemand] inputs for
     * [com.project011.lifehealthplanner.domain.planner.WeekCapacityAnalyzer] and
     * [com.project011.lifehealthplanner.domain.planner.RhClpsPlanner].
     */
    fun toWeekCommitmentDemands(
        commitments: List<CommitmentEntity>,
        ledger: List<CompletionLedgerEntity>,
        targetWeekKey: String,
        today: LocalDate,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<WeekCommitmentDemand> {
        val progressById = computeProgress(commitments, ledger, targetWeekKey)
        val weekEnd = runCatching { weekEndDate(targetWeekKey) }.getOrElse {
            today.plusDays((remainingDaysInWeek(today) - 1).toLong())
        }

        val demands = mutableListOf<WeekCommitmentDemand>()
        for (commitment in commitments) {
            if (!commitment.status.equals("active", ignoreCase = true)) continue
            val isMilestone = commitment.kind.equals(CommitmentKind.ONE_OFF_MILESTONE, ignoreCase = true)
            if (!isMilestone && commitment.periodKey != targetWeekKey) continue

            val progress = progressById[commitment.id] ?: continue
            val remainingUnits = progress.remainingRetroactiveAmount
            if (remainingUnits <= 0) continue

            val isSessionsUnit = commitment.unit.equals(CommitmentUnit.SESSIONS, ignoreCase = true)
            val perSessionMinutes = commitment.defaultDurationMinutes
                .coerceAtLeast(commitment.minSessionMinutes)
                .coerceAtLeast(15)
            val remainingMinutes = if (isSessionsUnit) {
                remainingUnits * perSessionMinutes
            } else {
                remainingUnits
            }
            if (remainingMinutes <= 0) continue

            val effectiveSplittable: Boolean
            val effectiveMinChunk: Int
            if (isSessionsUnit && remainingUnits > 1) {
                effectiveSplittable = true
                effectiveMinChunk = if (commitment.splittable) {
                    commitment.minChunkMinutes.coerceAtLeast(15)
                } else {
                    perSessionMinutes
                }
            } else {
                effectiveSplittable = commitment.splittable
                effectiveMinChunk = commitment.minChunkMinutes.coerceAtLeast(15)
            }

            val deadlineDayOffset = when {
                commitment.deadlineAt != null -> {
                    val deadlineDate = Instant.ofEpochMilli(commitment.deadlineAt)
                        .atZone(zoneId)
                        .toLocalDate()
                    ChronoUnit.DAYS.between(today, deadlineDate).toInt().coerceAtLeast(0)
                }
                !isMilestone -> {
                    ChronoUnit.DAYS.between(today, weekEnd).toInt().coerceAtLeast(0)
                }
                else -> null
            }

            demands += WeekCommitmentDemand(
                commitmentId = commitment.id,
                title = commitment.title,
                domain = commitment.domain,
                priority = commitment.priority.coerceIn(1, 5),
                remainingMinutes = remainingMinutes,
                minChunkMinutes = effectiveMinChunk,
                splittable = effectiveSplittable,
                deadlineDayOffset = deadlineDayOffset,
            )
        }
        return demands
    }

    private fun isActiveProgressEntry(entry: CompletionLedgerEntity): Boolean =
        entry.revokedByOperationId == null &&
            entry.actionType in LedgerActionType.PROGRESS_ACTIONS

    private fun sumMinutes(entries: List<CompletionLedgerEntity>): Int =
        entries.sumOf { (it.actualMinutes ?: 0).coerceAtLeast(0) }

    private fun countSessions(entries: List<CompletionLedgerEntity>): Int =
        entries.count { it.countsAsSession }
}
