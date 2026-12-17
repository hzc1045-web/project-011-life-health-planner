package com.project011.lifehealthplanner.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ExactReminderScheduler.ACTION_FIRE_PLAN_REMINDER) return
        val itemId = intent.getStringExtra(ExactReminderScheduler.EXTRA_PLAN_ITEM_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return
        val title = intent.getStringExtra(ExactReminderScheduler.EXTRA_REMINDER_TITLE)
            .orEmpty()
            .ifBlank { ExactReminderScheduler.PUBLIC_NOTIFICATION_TITLE }
        val message = intent.getStringExtra(ExactReminderScheduler.EXTRA_REMINDER_MESSAGE)
            .orEmpty()
            .ifBlank { ExactReminderScheduler.DEFAULT_REMINDER_MESSAGE }
        val reminderMinutes = intent.getIntExtra(ExactReminderScheduler.EXTRA_REMINDER_MINUTES, -1)

        val appContext = context.applicationContext ?: context
        if (reminderMinutes >= 0) {
            runCatching {
                SharedPreferencesAlarmRegistry(appContext).removeMinute(itemId, reminderMinutes)
            }
        }
        ExactReminderScheduler.showReminderNotification(
            context = appContext,
            itemId = itemId,
            title = title,
            message = message,
        )
    }
}
