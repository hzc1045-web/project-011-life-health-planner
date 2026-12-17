package com.project011.lifehealthplanner.domain.health

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object StepCoverageStatus {
    const val PARTIAL_DAY = "PARTIAL_DAY"
    const val FULL_DAY_ESTIMATED = "FULL_DAY_ESTIMATED"
    const val REBOOT_GAP = "REBOOT_GAP"
}

/** Pure domain mirror of `step_anchors` (zero Android / Room dependencies). */
data class StepAnchorState(
    val logicalDate: String,
    val bootCount: Int,
    val baselineCounter: Long,
    val accumulatedBeforeReboot: Long,
    val lastCounter: Long,
    val firstObservedAt: Long,
    val lastObservedAt: Long,
    val coverageStatus: String,
)

data class StepObservationOutcome(
    val updatedAnchor: StepAnchorState,
    val observedDeltaToday: Long,
    val crossMidnightAmbiguousDelta: Long?,
    val coverageStatus: String,
    val isCoverageSufficientForPlanning: Boolean,
    val honestSummary: String,
    val disclosureNote: String,
)

/**
 * Information-theoretically honest hardware step interval tracker using Android's
 * `Settings.Global.BOOT_COUNT` (API 24+, zero special permissions) + monotonic counter checks.
 *
 * Key invariant (T9):
 * - If yesterday 22:00 observed 10,000 and today 08:00 (first sample today, no midnight sample)
 *   observes 11,000, the 1,000-step difference CANNOT be attributed between yesterday night and
 *   this morning. The tracker MUST display "覆盖不足/区间观测", NEVER claim today walked 1,000
 *   steps, and NEVER claim today's true total is 0 steps.
 * - Partial coverage NEVER triggers "insufficient exercise" load escalation.
 */
object StepIntervalTracker {
    private const val FULL_DAY_ANCHOR_GRACE_MINUTES = 30
    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun recordSample(
        currentCounter: Long,
        currentBootCount: Int,
        observedAtMs: Long,
        existingTodayAnchor: StepAnchorState?,
        previousDayAnchor: StepAnchorState? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): StepObservationOutcome {
        require(currentCounter >= 0L) { "Step counter must be non-negative" }
        val zonedNow = Instant.ofEpochMilli(observedAtMs).atZone(zoneId)
        val logicalDate = zonedNow.toLocalDate().toString()
        val minuteOfDay = zonedNow.hour * 60 + zonedNow.minute
        val timeText = zonedNow.format(TIME_FMT)

        // Case 1: First sample observed for `logicalDate`
        if (existingTodayAnchor == null || existingTodayAnchor.logicalDate != logicalDate) {
            val prevSameBoot = previousDayAnchor != null &&
                previousDayAnchor.bootCount == currentBootCount &&
                currentCounter >= previousDayAnchor.lastCounter
            val ambiguousDelta = if (prevSameBoot) {
                (currentCounter - previousDayAnchor!!.lastCounter).takeIf { it > 0L }
            } else {
                null
            }
            val startedNearMidnight = minuteOfDay <= FULL_DAY_ANCHOR_GRACE_MINUTES
            val coverageStatus = when {
                startedNearMidnight && (previousDayAnchor == null || prevSameBoot) ->
                    StepCoverageStatus.FULL_DAY_ESTIMATED
                previousDayAnchor != null && !prevSameBoot ->
                    StepCoverageStatus.REBOOT_GAP
                else -> StepCoverageStatus.PARTIAL_DAY
            }
            val anchor = StepAnchorState(
                logicalDate = logicalDate,
                bootCount = currentBootCount,
                baselineCounter = currentCounter,
                accumulatedBeforeReboot = 0L,
                lastCounter = currentCounter,
                firstObservedAt = observedAtMs,
                lastObservedAt = observedAtMs,
                coverageStatus = coverageStatus,
            )
            val prevTimeText = previousDayAnchor?.let {
                Instant.ofEpochMilli(it.lastObservedAt).atZone(zoneId).format(TIME_FMT)
            }
            val summary = when {
                coverageStatus == StepCoverageStatus.FULL_DAY_ESTIMATED ->
                    "今日已建立午夜基线（自 $timeText 起观测）"
                ambiguousDelta != null && prevTimeText != null ->
                    "今日覆盖不足 · 区间观测（自 $timeText 起计增量；跨午夜 $prevTimeText–$timeText 间 $ambiguousDelta 步无法归属）"
                coverageStatus == StepCoverageStatus.REBOOT_GAP ->
                    "今日覆盖不足 · 重启间隔（自 $timeText 起建立新基线）"
                else ->
                    "今日覆盖不足 · 区间观测（自 $timeText 起建立观测基线）"
            }
            val disclosure = if (ambiguousDelta != null) {
                "缺少零点采样，跨午夜增量不计入今日也不宣称今日为 0 步；后续打开 App 将累计自 $timeText 起的观测增量。"
            } else {
                "仅统计自 $timeText 起的本机传感器观测增量，不把覆盖不足当作 0 步，也不会触发运动不足加量。"
            }
            return StepObservationOutcome(
                updatedAnchor = anchor,
                observedDeltaToday = 0L,
                crossMidnightAmbiguousDelta = ambiguousDelta,
                coverageStatus = coverageStatus,
                isCoverageSufficientForPlanning = coverageStatus == StepCoverageStatus.FULL_DAY_ESTIMATED,
                honestSummary = summary,
                disclosureNote = disclosure,
            )
        }

        // Case 2: Subsequent sample on the SAME `logicalDate`
        val rebootDetected = currentBootCount != existingTodayAnchor.bootCount ||
            currentCounter < existingTodayAnchor.lastCounter

        val updatedAnchor: StepAnchorState
        val observedDelta: Long

        if (rebootDetected) {
            val deltaBeforeReboot = (existingTodayAnchor.lastCounter - existingTodayAnchor.baselineCounter)
                .coerceAtLeast(0L)
            val newAccumulated = existingTodayAnchor.accumulatedBeforeReboot + deltaBeforeReboot
            // After reboot, the hardware counter restarted at 0, so baseline for the new boot is 0
            // and all `currentCounter` steps occurred since boot (today or across reboot gap).
            updatedAnchor = existingTodayAnchor.copy(
                bootCount = currentBootCount,
                baselineCounter = 0L,
                accumulatedBeforeReboot = newAccumulated,
                lastCounter = currentCounter,
                lastObservedAt = maxOf(existingTodayAnchor.lastObservedAt, observedAtMs),
                coverageStatus = StepCoverageStatus.REBOOT_GAP,
            )
            observedDelta = newAccumulated + currentCounter
        } else {
            val currentBootDelta = (currentCounter - existingTodayAnchor.baselineCounter).coerceAtLeast(0L)
            observedDelta = existingTodayAnchor.accumulatedBeforeReboot + currentBootDelta
            updatedAnchor = existingTodayAnchor.copy(
                lastCounter = currentCounter,
                lastObservedAt = maxOf(existingTodayAnchor.lastObservedAt, observedAtMs),
            )
        }

        val firstTimeText = Instant.ofEpochMilli(updatedAnchor.firstObservedAt)
            .atZone(zoneId)
            .format(TIME_FMT)
        val summary = when (updatedAnchor.coverageStatus) {
            StepCoverageStatus.FULL_DAY_ESTIMATED ->
                "今日估计步数（自 $firstTimeText–$timeText）：$observedDelta 步"
            StepCoverageStatus.REBOOT_GAP ->
                "今日已观测步数增量 $observedDelta 步（含重启间隔，覆盖不足）"
            else ->
                "今日已观测步数增量（自 $firstTimeText 起）：$observedDelta 步（覆盖不足）"
        }
        val disclosure = when (updatedAnchor.coverageStatus) {
            StepCoverageStatus.FULL_DAY_ESTIMATED ->
                "基于本机计步传感器与 BOOT_COUNT 连续追踪估算，如佩戴手环请以手环全天日报为准。"
            StepCoverageStatus.REBOOT_GAP ->
                "检测到设备重启（BOOT_COUNT 变化），重启前最后一次采样至重启之间的步数无法恢复。"
            else ->
                "今日在 $firstTimeText 之前缺少采样，仅表示 $firstTimeText–$timeText 的已观测增量，不代表全天总步数。"
        }

        return StepObservationOutcome(
            updatedAnchor = updatedAnchor,
            observedDeltaToday = observedDelta,
            crossMidnightAmbiguousDelta = null,
            coverageStatus = updatedAnchor.coverageStatus,
            isCoverageSufficientForPlanning = updatedAnchor.coverageStatus == StepCoverageStatus.FULL_DAY_ESTIMATED,
            honestSummary = summary,
            disclosureNote = disclosure,
        )
    }

    fun summarizeAnchor(
        anchor: StepAnchorState,
        today: LocalDate,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): StepObservationOutcome? {
        if (anchor.logicalDate != today.toString()) return null
        val observedDelta = (
            anchor.accumulatedBeforeReboot + (anchor.lastCounter - anchor.baselineCounter).coerceAtLeast(0L)
            ).coerceAtLeast(0L)
        val firstTimeText = Instant.ofEpochMilli(anchor.firstObservedAt).atZone(zoneId).format(TIME_FMT)
        val lastTimeText = Instant.ofEpochMilli(anchor.lastObservedAt).atZone(zoneId).format(TIME_FMT)
        val summary = when (anchor.coverageStatus) {
            StepCoverageStatus.FULL_DAY_ESTIMATED ->
                "今日估计步数（$firstTimeText–$lastTimeText）：$observedDelta 步"
            StepCoverageStatus.REBOOT_GAP ->
                "今日已观测步数增量 $observedDelta 步（含重启间隔，覆盖不足）"
            else ->
                if (observedDelta == 0L) {
                    "今日覆盖不足 · 区间观测（自 $firstTimeText 起已建立基线）"
                } else {
                    "今日已观测步数增量（自 $firstTimeText 起）：$observedDelta 步（覆盖不足）"
                }
        }
        val disclosure = when (anchor.coverageStatus) {
            StepCoverageStatus.FULL_DAY_ESTIMATED ->
                "基于本机传感器与 BOOT_COUNT 估算。"
            StepCoverageStatus.REBOOT_GAP ->
                "检测到设备重启，重启间隙步数无法补回，绝不触发运动不足加量。"
            else ->
                "缺少零点前连续采样，仅展示区间已观测增量，不把覆盖不足当作 0 步。"
        }
        return StepObservationOutcome(
            updatedAnchor = anchor,
            observedDeltaToday = observedDelta,
            crossMidnightAmbiguousDelta = null,
            coverageStatus = anchor.coverageStatus,
            isCoverageSufficientForPlanning = anchor.coverageStatus == StepCoverageStatus.FULL_DAY_ESTIMATED,
            honestSummary = summary,
            disclosureNote = disclosure,
        )
    }
}
