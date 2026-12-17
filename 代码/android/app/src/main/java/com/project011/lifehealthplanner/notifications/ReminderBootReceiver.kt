package com.project011.lifehealthplanner.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/**
 * Pure JVM-testable allowlist of system broadcasts that require reminder reconciliation.
 */
object ReminderBootPolicy {
    const val ACTION_BOOT_COMPLETED: String = "android.intent.action.BOOT_COMPLETED"
    const val ACTION_TIME_SET: String = "android.intent.action.TIME_SET"
    const val ACTION_TIMEZONE_CHANGED: String = "android.intent.action.TIMEZONE_CHANGED"
    const val ACTION_EXACT_ALARM_PERMISSION_STATE_CHANGED: String =
        "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

    val SUPPORTED_ACTIONS: Set<String> = setOf(
        ACTION_BOOT_COMPLETED,
        ACTION_TIME_SET,
        ACTION_TIMEZONE_CHANGED,
        ACTION_EXACT_ALARM_PERMISSION_STATE_CHANGED,
    )

    fun shouldTriggerReschedule(action: String?): Boolean =
        action != null && action in SUPPORTED_ACTIONS
}

fun interface ReminderRescheduleHandler {
    suspend fun reschedule(context: Context, triggerAction: String)
}

/**
 * Decoupled registration hook invoked by [ReminderRescheduleWorker] so Wave 2 (`LifeHealthApplication`
 * / `AppRepository`) can attach encrypted Room-backed rescheduling without circular dependencies.
 */
object ReminderRescheduleHook {
    @Volatile
    private var handler: ReminderRescheduleHandler? = null

    fun register(handler: ReminderRescheduleHandler) {
        this.handler = handler
    }

    fun unregister() {
        this.handler = null
    }

    internal fun current(): ReminderRescheduleHandler? = handler
}

class ReminderRescheduleWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val triggerAction = inputData.getString(KEY_TRIGGER_ACTION).orEmpty()
        runCatching { ExactReminderScheduler.createNotificationChannel(applicationContext) }
        runCatching { ReminderWorker.scheduleDailyReview(applicationContext) }

        val handler = ReminderRescheduleHook.current() ?: return Result.success()
        return try {
            handler.reschedule(applicationContext, triggerAction)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        internal const val UNIQUE_WORK_NAME: String = "reminder-boot-reschedule"
        internal const val KEY_TRIGGER_ACTION: String = "trigger_action"
        private const val MAX_RETRY_ATTEMPTS: Int = 3
    }
}

class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (!ReminderBootPolicy.shouldTriggerReschedule(action)) return

        val appContext = context.applicationContext ?: context
        val work = OneTimeWorkRequestBuilder<ReminderRescheduleWorker>()
            .setInputData(
                Data.Builder()
                    .putString(ReminderRescheduleWorker.KEY_TRIGGER_ACTION, action)
                    .build(),
            )
            .addTag(ReminderRescheduleWorker.UNIQUE_WORK_NAME)
            .build()
        runCatching {
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                ReminderRescheduleWorker.UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                work,
            )
        }
    }
}
