package com.project011.lifehealthplanner.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.project011.lifehealthplanner.MainActivity
import com.project011.lifehealthplanner.R
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import java.util.concurrent.TimeUnit

enum class ReminderDeliveryMode {
    EXACT_ALARM,
    CALENDAR_FALLBACK,
    EXACT_ALARM_UNAVAILABLE,
}

data class ReminderChannelPlan(
    val mode: ReminderDeliveryMode,
    val scheduleLocalExactAlarms: Boolean,
    val calendarFallbackAlarmMinutes: Int?,
)

/**
 * Pure mutually-exclusive reminder channel resolver (OriginOS F6 dual-insurance, zero double-ring).
 *
 * Invariant: local `AlarmManager` exact alarms and native calendar `HAS_ALARM=1` fallback reminders
 * are NEVER active at the same time.
 */
object ReminderChannelStrategy {
    const val DEFAULT_CALENDAR_FALLBACK_MINUTES: Int = 15

    fun resolveDeliveryMode(
        canScheduleExactAlarms: Boolean,
        userPreferCalendarFallback: Boolean,
    ): ReminderDeliveryMode = when {
        userPreferCalendarFallback -> ReminderDeliveryMode.CALENDAR_FALLBACK
        canScheduleExactAlarms -> ReminderDeliveryMode.EXACT_ALARM
        else -> ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE
    }

    fun shouldUseLocalExactAlarm(mode: ReminderDeliveryMode): Boolean =
        mode == ReminderDeliveryMode.EXACT_ALARM

    fun calendarFallbackAlarmMinutes(
        mode: ReminderDeliveryMode,
        reminderMinutes: List<Int>,
        defaultFallbackMinutes: Int = DEFAULT_CALENDAR_FALLBACK_MINUTES,
    ): Int? {
        if (mode != ReminderDeliveryMode.CALENDAR_FALLBACK) return null
        return reminderMinutes
            .firstOrNull { it in 0..1_440 }
            ?: defaultFallbackMinutes.coerceIn(0, 1_440)
    }

    fun resolveChannelPlan(
        canScheduleExactAlarms: Boolean,
        userPreferCalendarFallback: Boolean,
        reminderMinutes: List<Int> = listOf(DEFAULT_CALENDAR_FALLBACK_MINUTES),
    ): ReminderChannelPlan {
        val mode = resolveDeliveryMode(
            canScheduleExactAlarms = canScheduleExactAlarms,
            userPreferCalendarFallback = userPreferCalendarFallback,
        )
        return ReminderChannelPlan(
            mode = mode,
            scheduleLocalExactAlarms = shouldUseLocalExactAlarm(mode),
            calendarFallbackAlarmMinutes = calendarFallbackAlarmMinutes(mode, reminderMinutes),
        )
    }
}

data class ScheduledAlarmRequest(
    val requestCode: Int,
    val itemId: String,
    val reminderMinutes: Int,
    val triggerAtEpochMs: Long,
    val title: String,
    val message: String,
)

data class ReminderScheduleResult(
    val mode: ReminderDeliveryMode,
    val scheduledAlarmCount: Int,
    val skippedExpiredCount: Int,
    val calendarFallbackAlarmMinutes: Int?,
)

data class BatchReminderRescheduleResult(
    val mode: ReminderDeliveryMode,
    val scheduledAlarmCount: Int,
    val cancelledItemCount: Int,
    val skippedExpiredCount: Int,
    val itemCalendarFallbackMinutes: Map<String, Int?>,
)

data class ReminderNotificationSpec(
    val notificationId: Int,
    val privateTitle: String,
    val privateText: String,
    val publicTitle: String,
    val publicText: String,
    val isVisibilityPrivate: Boolean,
    val targetDestination: String,
    val planItemId: String,
)

/**
 * Pure abstraction over Android [AlarmManager] for deterministic JVM unit testing.
 */
interface AlarmGateway {
    fun canScheduleExactAlarms(): Boolean

    fun setExactAndAllowWhileIdle(request: ScheduledAlarmRequest): Boolean

    fun cancel(requestCode: Int, itemId: String, reminderMinutes: Int)
}

/**
 * Tracks active alarm minute offsets per plan item so `cancelItem(itemId)` can reliably cancel
 * every `PendingIntent` even when the caller only holds `itemId`.
 */
interface ScheduledAlarmRegistry {
    fun getScheduledMinutes(itemId: String): Set<Int>

    fun saveScheduledMinutes(itemId: String, minutes: Set<Int>)

    fun remove(itemId: String)

    fun removeMinute(itemId: String, minute: Int)

    fun allItemIds(): Set<String>
}

class InMemoryAlarmRegistry : ScheduledAlarmRegistry {
    private val map = linkedMapOf<String, Set<Int>>()

    @Synchronized
    override fun getScheduledMinutes(itemId: String): Set<Int> = map[itemId].orEmpty()

    @Synchronized
    override fun saveScheduledMinutes(itemId: String, minutes: Set<Int>) {
        if (minutes.isEmpty()) {
            map.remove(itemId)
        } else {
            map[itemId] = minutes.toSet()
        }
    }

    @Synchronized
    override fun remove(itemId: String) {
        map.remove(itemId)
    }

    @Synchronized
    override fun removeMinute(itemId: String, minute: Int) {
        val updated = map[itemId].orEmpty() - minute
        if (updated.isEmpty()) map.remove(itemId) else map[itemId] = updated
    }

    @Synchronized
    override fun allItemIds(): Set<String> = map.keys.toSet()
}

class SharedPreferencesAlarmRegistry(context: Context) : ScheduledAlarmRegistry {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun getScheduledMinutes(itemId: String): Set<Int> {
        val raw = prefs.getStringSet(itemKey(itemId), null).orEmpty()
        return raw.mapNotNull { it.toIntOrNull() }.toSet()
    }

    @Synchronized
    override fun saveScheduledMinutes(itemId: String, minutes: Set<Int>) {
        val editor = prefs.edit()
        if (minutes.isEmpty()) {
            editor.remove(itemKey(itemId))
        } else {
            editor.putStringSet(itemKey(itemId), minutes.mapTo(linkedSetOf()) { it.toString() })
        }
        editor.apply()
    }

    @Synchronized
    override fun remove(itemId: String) {
        prefs.edit().remove(itemKey(itemId)).apply()
    }

    @Synchronized
    override fun removeMinute(itemId: String, minute: Int) {
        val remaining = getScheduledMinutes(itemId) - minute
        saveScheduledMinutes(itemId, remaining)
    }

    @Synchronized
    override fun allItemIds(): Set<String> =
        prefs.all.keys
            .filter { it.startsWith(KEY_PREFIX) }
            .mapTo(linkedSetOf()) { it.removePrefix(KEY_PREFIX) }

    private fun itemKey(itemId: String): String = "$KEY_PREFIX$itemId"

    companion object {
        private const val PREFS_NAME = "exact_reminder_registry"
        private const val KEY_PREFIX = "item:"
    }
}

class AndroidAlarmGateway(private val context: Context) : AlarmGateway {
    override fun canScheduleExactAlarms(): Boolean =
        ExactReminderScheduler.canScheduleExactAlarms(context)

    override fun setExactAndAllowWhileIdle(request: ScheduledAlarmRequest): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            return false
        }
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ExactReminderScheduler.ACTION_FIRE_PLAN_REMINDER
            putExtra(ExactReminderScheduler.EXTRA_PLAN_ITEM_ID, request.itemId)
            putExtra(ExactReminderScheduler.EXTRA_REMINDER_TITLE, request.title)
            putExtra(ExactReminderScheduler.EXTRA_REMINDER_MESSAGE, request.message)
            putExtra(ExactReminderScheduler.EXTRA_REMINDER_MINUTES, request.reminderMinutes)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            request.requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                request.triggerAtEpochMs,
                pendingIntent,
            )
            true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun cancel(requestCode: Int, itemId: String, reminderMinutes: Int) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ExactReminderScheduler.ACTION_FIRE_PLAN_REMINDER
        }
        val existing = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        alarmManager.cancel(existing)
        existing.cancel()
    }
}

class ExactReminderScheduler(
    private val alarmGateway: AlarmGateway,
    private val registry: ScheduledAlarmRegistry = InMemoryAlarmRegistry(),
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context) : this(
        alarmGateway = AndroidAlarmGateway(context.applicationContext ?: context),
        registry = SharedPreferencesAlarmRegistry(context.applicationContext ?: context),
        nowEpochMs = System::currentTimeMillis,
    )

    fun canScheduleExactAlarms(): Boolean = alarmGateway.canScheduleExactAlarms()

    fun resolveDeliveryMode(userPreferCalendarFallback: Boolean = false): ReminderDeliveryMode =
        ReminderChannelStrategy.resolveDeliveryMode(
            canScheduleExactAlarms = alarmGateway.canScheduleExactAlarms(),
            userPreferCalendarFallback = userPreferCalendarFallback,
        )

    fun scheduleForItem(
        item: PlanItemEntity,
        userPreferCalendarFallback: Boolean = false,
    ): ReminderScheduleResult = scheduleForItem(
        item = item,
        reminderMinutes = ReminderPolicy.parseMinutes(item.reminderMinutesJson),
        userPreferCalendarFallback = userPreferCalendarFallback,
    )

    fun scheduleForItem(
        item: PlanItemEntity,
        reminderMinutes: List<Int>,
        userPreferCalendarFallback: Boolean = false,
    ): ReminderScheduleResult {
        val validMinutes = reminderMinutes.filter { it in 0..1_440 }.distinct()
        cancelItem(item.id, validMinutes)

        val mode = resolveDeliveryMode(userPreferCalendarFallback)
        if (ReminderPolicy.shouldCancel(item.status)) {
            return ReminderScheduleResult(
                mode = mode,
                scheduledAlarmCount = 0,
                skippedExpiredCount = 0,
                calendarFallbackAlarmMinutes = null,
            )
        }

        val nowMs = nowEpochMs()
        return when (mode) {
            ReminderDeliveryMode.CALENDAR_FALLBACK -> {
                val fallbackMinutes = if (item.startAt > nowMs) {
                    ReminderChannelStrategy.calendarFallbackAlarmMinutes(mode, validMinutes)
                } else {
                    null
                }
                ReminderScheduleResult(
                    mode = mode,
                    scheduledAlarmCount = 0,
                    skippedExpiredCount = if (item.startAt <= nowMs) validMinutes.size else 0,
                    calendarFallbackAlarmMinutes = fallbackMinutes,
                )
            }

            ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE -> ReminderScheduleResult(
                mode = mode,
                scheduledAlarmCount = 0,
                skippedExpiredCount = 0,
                calendarFallbackAlarmMinutes = null,
            )

            ReminderDeliveryMode.EXACT_ALARM -> {
                val scheduledMinutes = linkedSetOf<Int>()
                var skippedExpiredCount = 0
                var permissionRevoked = false

                for (minutes in validMinutes) {
                    val triggerAtMs = item.startAt - TimeUnit.MINUTES.toMillis(minutes.toLong())
                    if (triggerAtMs <= nowMs) {
                        skippedExpiredCount += 1
                        continue
                    }
                    val request = ScheduledAlarmRequest(
                        requestCode = alarmRequestCode(item.id, minutes),
                        itemId = item.id,
                        reminderMinutes = minutes,
                        triggerAtEpochMs = triggerAtMs,
                        title = item.title,
                        message = DEFAULT_REMINDER_MESSAGE,
                    )
                    if (alarmGateway.setExactAndAllowWhileIdle(request)) {
                        scheduledMinutes.add(minutes)
                    } else if (!alarmGateway.canScheduleExactAlarms()) {
                        permissionRevoked = true
                    }
                }
                if (scheduledMinutes.isNotEmpty()) {
                    registry.saveScheduledMinutes(item.id, scheduledMinutes)
                }
                ReminderScheduleResult(
                    mode = if (permissionRevoked) {
                        ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE
                    } else {
                        ReminderDeliveryMode.EXACT_ALARM
                    },
                    scheduledAlarmCount = scheduledMinutes.size,
                    skippedExpiredCount = skippedExpiredCount,
                    calendarFallbackAlarmMinutes = null,
                )
            }
        }
    }

    fun cancelItem(
        itemId: String,
        knownReminderMinutes: Collection<Int> = emptyList(),
    ): Int {
        val minutesToCancel = (registry.getScheduledMinutes(itemId) + knownReminderMinutes)
            .filter { it in 0..1_440 }
            .toSet()
        for (minutes in minutesToCancel) {
            alarmGateway.cancel(
                requestCode = alarmRequestCode(itemId, minutes),
                itemId = itemId,
                reminderMinutes = minutes,
            )
        }
        registry.remove(itemId)
        return minutesToCancel.size
    }

    fun rescheduleAll(
        items: List<PlanItemEntity>,
        userPreferCalendarFallback: Boolean = false,
    ): BatchReminderRescheduleResult {
        val presentIds = items.mapTo(hashSetOf()) { it.id }
        var cancelledItemCount = 0
        for (trackedId in registry.allItemIds()) {
            if (trackedId !in presentIds) {
                cancelItem(trackedId)
                cancelledItemCount += 1
            }
        }

        var effectiveMode = resolveDeliveryMode(userPreferCalendarFallback)
        var scheduledAlarmCount = 0
        var skippedExpiredCount = 0
        val fallbackByItem = linkedMapOf<String, Int?>()

        for (item in items) {
            val minutes = ReminderPolicy.parseMinutes(item.reminderMinutesJson)
            if (ReminderPolicy.shouldCancel(item.status)) {
                if (cancelItem(item.id, minutes) > 0) {
                    cancelledItemCount += 1
                }
                fallbackByItem[item.id] = null
                continue
            }
            val result = scheduleForItem(
                item = item,
                reminderMinutes = minutes,
                userPreferCalendarFallback = userPreferCalendarFallback,
            )
            scheduledAlarmCount += result.scheduledAlarmCount
            skippedExpiredCount += result.skippedExpiredCount
            fallbackByItem[item.id] = result.calendarFallbackAlarmMinutes
            if (result.mode == ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE) {
                effectiveMode = result.mode
            }
        }

        return BatchReminderRescheduleResult(
            mode = effectiveMode,
            scheduledAlarmCount = scheduledAlarmCount,
            cancelledItemCount = cancelledItemCount,
            skippedExpiredCount = skippedExpiredCount,
            itemCalendarFallbackMinutes = fallbackByItem,
        )
    }

    companion object {
        const val CHANNEL_ID: String = "plan_reminders"
        const val ACTION_FIRE_PLAN_REMINDER: String =
            "com.project011.lifehealthplanner.action.FIRE_PLAN_REMINDER"

        const val EXTRA_NAVIGATE_DESTINATION: String = "navigate_destination"
        const val DESTINATION_TODAY: String = "today"
        const val EXTRA_PLAN_ITEM_ID: String = "plan_item_id"
        const val EXTRA_REMINDER_TITLE: String = "reminder_title"
        const val EXTRA_REMINDER_MESSAGE: String = "reminder_message"
        const val EXTRA_REMINDER_MINUTES: String = "reminder_minutes"

        const val PUBLIC_NOTIFICATION_TITLE: String = "人生健康规划助手"
        const val PUBLIC_NOTIFICATION_TEXT: String = "有一项个人安排"
        const val DEFAULT_REMINDER_MESSAGE: String = "计划即将开始，打开应用确认当前状态。"

        const val KEY_PREFER_CALENDAR_FALLBACK: String = "prefer_calendar_fallback"

        fun notificationId(itemId: String): Int = itemId.hashCode()

        fun alarmRequestCode(itemId: String, reminderMinutes: Int): Int =
            ReminderPolicy.alarmRequestCode(itemId, reminderMinutes)

        fun canScheduleExactAlarms(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
            return alarmManager.canScheduleExactAlarms()
        }

        fun createExactAlarmSettingsIntent(context: Context): Intent {
            val packageUri = Uri.fromParts("package", context.packageName, null)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun isCalendarFallbackPreferred(context: Context): Boolean =
            context
                .getSharedPreferences(DailyReviewSchedulePolicy.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_PREFER_CALENDAR_FALLBACK, false)

        fun setCalendarFallbackPreferred(context: Context, preferred: Boolean) {
            context
                .getSharedPreferences(DailyReviewSchedulePolicy.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PREFER_CALENDAR_FALLBACK, preferred)
                .apply()
        }

        fun buildNotificationSpec(
            itemId: String,
            title: String,
            message: String = DEFAULT_REMINDER_MESSAGE,
        ): ReminderNotificationSpec = ReminderNotificationSpec(
            notificationId = notificationId(itemId),
            privateTitle = title.trim().ifBlank { PUBLIC_NOTIFICATION_TITLE },
            privateText = message.trim().ifBlank { DEFAULT_REMINDER_MESSAGE },
            publicTitle = PUBLIC_NOTIFICATION_TITLE,
            publicText = PUBLIC_NOTIFICATION_TEXT,
            isVisibilityPrivate = true,
            targetDestination = DESTINATION_TODAY,
            planItemId = itemId,
        )

        fun buildTodayLaunchIntent(context: Context, itemId: String): Intent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_NAVIGATE_DESTINATION, DESTINATION_TODAY)
                putExtra(EXTRA_PLAN_ITEM_ID, itemId)
            }

        fun createNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "计划提醒",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "已确认生活计划的本地提醒"
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            manager.createNotificationChannel(channel)
        }

        fun showReminderNotification(
            context: Context,
            itemId: String,
            title: String,
            message: String = DEFAULT_REMINDER_MESSAGE,
        ): Boolean {
            createNotificationChannel(context)
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }

            val spec = buildNotificationSpec(itemId = itemId, title = title, message = message)
            val contentIntent = PendingIntent.getActivity(
                context,
                spec.notificationId,
                buildTodayLaunchIntent(context, itemId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(spec.publicTitle)
                .setContentText(spec.publicText)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(spec.privateTitle)
                .setContentText(spec.privateText)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build()

            NotificationManagerCompat.from(context).notify(spec.notificationId, notification)
            return true
        }
    }
}
