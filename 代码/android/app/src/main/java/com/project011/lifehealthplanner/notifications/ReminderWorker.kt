package com.project011.lifehealthplanner.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class ReminderWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val title = inputData.getString(KEY_TITLE) ?: return Result.failure()
        val itemId = inputData.getString(KEY_ITEM_ID) ?: return Result.failure()
        val message = inputData.getString(KEY_MESSAGE)
            ?: ExactReminderScheduler.DEFAULT_REMINDER_MESSAGE
        ExactReminderScheduler.showReminderNotification(
            context = applicationContext,
            itemId = itemId,
            title = title,
            message = message,
        )
        return Result.success()
    }

    companion object {
        private const val KEY_TITLE = "title"
        private const val KEY_ITEM_ID = "item_id"
        private const val KEY_MESSAGE = "message"
        private const val DAILY_REVIEW_WORK_NAME = "daily-review"

        fun schedule(context: Context, item: PlanItemEntity, reminderMinutes: Int) {
            val triggerAt = item.startAt - TimeUnit.MINUTES.toMillis(reminderMinutes.toLong())
            val delay = (triggerAt - System.currentTimeMillis()).coerceAtLeast(0)
            val data = Data.Builder()
                .putString(KEY_TITLE, item.title)
                .putString(KEY_ITEM_ID, item.id)
                .build()
            val work = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(data)
                .addTag(ReminderPolicy.itemTag(item.id))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ReminderPolicy.workName(item.id, reminderMinutes),
                ExistingWorkPolicy.REPLACE,
                work,
            )
        }

        fun cancel(context: Context, itemId: String) {
            runCatching {
                WorkManager.getInstance(context).cancelAllWorkByTag(ReminderPolicy.itemTag(itemId))
            }
            runCatching {
                ExactReminderScheduler(context).cancelItem(itemId)
            }
        }

        fun createChannel(context: Context) {
            ExactReminderScheduler.createNotificationChannel(context)
        }

        /**
         * Schedules the daily evening review notification without resetting tonight's pending work
         * on repeated cold starts (fixes X6).
         */
        fun scheduleDailyReview(
            context: Context,
            targetHour: Int = DailyReviewSchedulePolicy.DEFAULT_HOUR,
            targetMinute: Int = DailyReviewSchedulePolicy.DEFAULT_MINUTE,
        ) {
            require(targetHour in 0..23) { "targetHour must be in 0..23" }
            require(targetMinute in 0..59) { "targetMinute must be in 0..59" }

            val appContext = context.applicationContext ?: context
            val prefs = appContext.getSharedPreferences(
                DailyReviewSchedulePolicy.PREFS_NAME,
                Context.MODE_PRIVATE,
            )
            val alreadyScheduled = prefs.getBoolean(
                DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_SCHEDULED,
                false,
            )
            val scheduledHour = if (prefs.contains(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_HOUR)) {
                prefs.getInt(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_HOUR, -1)
                    .takeIf { it in 0..23 }
            } else {
                null
            }
            val scheduledMinute = if (prefs.contains(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_MINUTE)) {
                prefs.getInt(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_MINUTE, -1)
                    .takeIf { it in 0..59 }
            } else {
                null
            }

            val enqueueMode = DailyReviewSchedulePolicy.resolveEnqueueMode(
                alreadyScheduled = alreadyScheduled,
                scheduledHour = scheduledHour,
                scheduledMinute = scheduledMinute,
                targetHour = targetHour,
                targetMinute = targetMinute,
            )
            if (enqueueMode == DailyReviewEnqueueMode.SKIP) return

            val delay = DailyReviewSchedulePolicy.initialDelayMillis(
                now = ZonedDateTime.now(),
                targetHour = targetHour,
                targetMinute = targetMinute,
            )
            val data = Data.Builder()
                .putString(KEY_TITLE, "晚间复盘")
                .putString(KEY_ITEM_ID, DAILY_REVIEW_WORK_NAME)
                .putString(KEY_MESSAGE, "记录今天的完成情况、难度和精力，为下一周期调整计划。")
                .build()
            val work = PeriodicWorkRequestBuilder<ReminderWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(data)
                .addTag(DAILY_REVIEW_WORK_NAME)
                .build()

            val policy = when (enqueueMode) {
                DailyReviewEnqueueMode.KEEP -> ExistingPeriodicWorkPolicy.KEEP
                DailyReviewEnqueueMode.UPDATE -> ExistingPeriodicWorkPolicy.UPDATE
                DailyReviewEnqueueMode.SKIP -> return
            }
            WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
                DAILY_REVIEW_WORK_NAME,
                policy,
                work,
            )
            prefs.edit()
                .putBoolean(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_SCHEDULED, true)
                .putInt(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_HOUR, targetHour)
                .putInt(DailyReviewSchedulePolicy.KEY_DAILY_REVIEW_MINUTE, targetMinute)
                .apply()
        }
    }
}
