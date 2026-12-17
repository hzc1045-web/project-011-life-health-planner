package com.project011.lifehealthplanner.notifications

import java.time.Duration
import java.time.ZonedDateTime

enum class DailyReviewEnqueueMode {
    SKIP,
    KEEP,
    UPDATE,
}

/**
 * Pure deterministic scheduling policy for the daily evening review worker (fixes X6).
 *
 * Prevents cold starts near 21:00 (e.g. opening the app at 21:00:01) from overwriting an
 * already-scheduled periodic worker and silently postponing tonight's review to tomorrow.
 */
object DailyReviewSchedulePolicy {
    const val PREFS_NAME: String = "reminder_schedule_meta"
    const val KEY_DAILY_REVIEW_SCHEDULED: String = "daily_review_scheduled"
    const val KEY_DAILY_REVIEW_HOUR: String = "daily_review_hour"
    const val KEY_DAILY_REVIEW_MINUTE: String = "daily_review_minute"

    const val DEFAULT_HOUR: Int = 21
    const val DEFAULT_MINUTE: Int = 0

    fun shouldReschedule(
        alreadyScheduled: Boolean,
        scheduledHour: Int?,
        scheduledMinute: Int?,
        targetHour: Int,
        targetMinute: Int,
    ): Boolean {
        if (!alreadyScheduled) return true
        if (scheduledHour == null || scheduledMinute == null) return true
        return scheduledHour != targetHour || scheduledMinute != targetMinute
    }

    fun resolveEnqueueMode(
        alreadyScheduled: Boolean,
        scheduledHour: Int?,
        scheduledMinute: Int?,
        targetHour: Int,
        targetMinute: Int,
    ): DailyReviewEnqueueMode {
        if (!shouldReschedule(alreadyScheduled, scheduledHour, scheduledMinute, targetHour, targetMinute)) {
            return DailyReviewEnqueueMode.SKIP
        }
        val targetChanged = alreadyScheduled &&
            scheduledHour != null &&
            scheduledMinute != null &&
            (scheduledHour != targetHour || scheduledMinute != targetMinute)
        return if (targetChanged) DailyReviewEnqueueMode.UPDATE else DailyReviewEnqueueMode.KEEP
    }

    fun initialDelayMillis(
        now: ZonedDateTime,
        targetHour: Int = DEFAULT_HOUR,
        targetMinute: Int = DEFAULT_MINUTE,
    ): Long {
        require(targetHour in 0..23) { "targetHour must be in 0..23" }
        require(targetMinute in 0..59) { "targetMinute must be in 0..59" }
        var nextReview = now
            .withHour(targetHour)
            .withMinute(targetMinute)
            .withSecond(0)
            .withNano(0)
        if (!nextReview.isAfter(now)) {
            nextReview = nextReview.plusDays(1)
        }
        return Duration.between(now, nextReview).toMillis()
    }
}
