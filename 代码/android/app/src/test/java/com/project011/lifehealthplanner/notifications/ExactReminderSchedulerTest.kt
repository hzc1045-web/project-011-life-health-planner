package com.project011.lifehealthplanner.notifications

import com.project011.lifehealthplanner.calendar.CalendarManager
import com.project011.lifehealthplanner.calendar.FakeCalendarEventStore
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class ExactReminderSchedulerTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun channelStrategyEnforcesMutuallyExclusiveDualInsuranceWithZeroDoubleRing() {
        val exactMode = ReminderChannelStrategy.resolveChannelPlan(
            canScheduleExactAlarms = true,
            userPreferCalendarFallback = false,
            reminderMinutes = listOf(15),
        )
        assertEquals(ReminderDeliveryMode.EXACT_ALARM, exactMode.mode)
        assertTrue(exactMode.scheduleLocalExactAlarms)
        assertNull(exactMode.calendarFallbackAlarmMinutes)

        val revokedMode = ReminderChannelStrategy.resolveChannelPlan(
            canScheduleExactAlarms = false,
            userPreferCalendarFallback = false,
            reminderMinutes = listOf(15),
        )
        assertEquals(ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE, revokedMode.mode)
        assertFalse(revokedMode.scheduleLocalExactAlarms)
        assertNull(revokedMode.calendarFallbackAlarmMinutes)

        val fallbackWhenRevoked = ReminderChannelStrategy.resolveChannelPlan(
            canScheduleExactAlarms = false,
            userPreferCalendarFallback = true,
            reminderMinutes = listOf(15),
        )
        assertEquals(ReminderDeliveryMode.CALENDAR_FALLBACK, fallbackWhenRevoked.mode)
        assertFalse(fallbackWhenRevoked.scheduleLocalExactAlarms)
        assertEquals(15, fallbackWhenRevoked.calendarFallbackAlarmMinutes)

        val fallbackWhenUserPrefersIt = ReminderChannelStrategy.resolveChannelPlan(
            canScheduleExactAlarms = true,
            userPreferCalendarFallback = true,
            reminderMinutes = emptyList(),
        )
        assertEquals(ReminderDeliveryMode.CALENDAR_FALLBACK, fallbackWhenUserPrefersIt.mode)
        assertFalse(fallbackWhenUserPrefersIt.scheduleLocalExactAlarms)
        assertEquals(
            ReminderChannelStrategy.DEFAULT_CALENDAR_FALLBACK_MINUTES,
            fallbackWhenUserPrefersIt.calendarFallbackAlarmMinutes,
        )
    }

    @Test
    fun originOsPermissionRevocationAndFallbackSwitchNeverDoubleRing() {
        val baseNowMs = 1_790_000_000_000L
        val item = sampleItem(
            id = "item-originos",
            startAt = baseNowMs + TimeUnit.MINUTES.toMillis(60),
            reminderMinutesJson = "[15]",
        )
        val gateway = FakeAlarmGateway(canScheduleExact = true)
        val scheduler = ExactReminderScheduler(
            alarmGateway = gateway,
            registry = InMemoryAlarmRegistry(),
            nowEpochMs = { baseNowMs },
        )
        val calendarStore = FakeCalendarEventStore(appCalendarId = 42L)
        val calendarManager = CalendarManager(store = calendarStore, defaultZoneId = { shanghai })

        // Phase 1: Exact Alarm mode -> 1 local exact alarm, 0 calendar alarm.
        val exactResult = scheduler.scheduleForItem(item, userPreferCalendarFallback = false)
        val link1 = calendarManager.upsertPlanItemIdempotent(
            item = item,
            fallbackCalendarAlarmMinutes = exactResult.calendarFallbackAlarmMinutes,
        )
        assertEquals(ReminderDeliveryMode.EXACT_ALARM, exactResult.mode)
        assertEquals(1, gateway.activeAlarms.size)
        assertNull(calendarStore.eventAlarms[link1!!.eventId])
        assertFalse(calendarStore.appEvents().single().request.hasAlarm)

        // Phase 2: OriginOS revokes exact alarm permission -> switches to EXACT_ALARM_UNAVAILABLE.
        gateway.canScheduleExact = false
        val unavailableResult = scheduler.scheduleForItem(item, userPreferCalendarFallback = false)
        assertEquals(ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE, unavailableResult.mode)
        assertTrue(gateway.activeAlarms.isEmpty())
        assertNull(unavailableResult.calendarFallbackAlarmMinutes)

        // Phase 3: User taps "切到日历兜底" -> 0 local alarms, 15m calendar HAS_ALARM = 1.
        val fallbackResult = scheduler.scheduleForItem(item, userPreferCalendarFallback = true)
        val link2 = calendarManager.upsertPlanItemIdempotent(
            item = item,
            fallbackCalendarAlarmMinutes = fallbackResult.calendarFallbackAlarmMinutes,
        )
        assertEquals(ReminderDeliveryMode.CALENDAR_FALLBACK, fallbackResult.mode)
        assertTrue(gateway.activeAlarms.isEmpty())
        assertEquals(link1.eventId, link2!!.eventId)
        assertEquals(15, calendarStore.eventAlarms[link2.eventId])
        assertTrue(calendarStore.appEvents().single().request.hasAlarm)

        // Phase 4: User restores exact alarm permission and returns to local exact mode ->
        // local alarm resumes, calendar native alarm is stripped back to HAS_ALARM = 0.
        gateway.canScheduleExact = true
        val restoredResult = scheduler.scheduleForItem(item, userPreferCalendarFallback = false)
        val link3 = calendarManager.upsertPlanItemIdempotent(
            item = item,
            fallbackCalendarAlarmMinutes = restoredResult.calendarFallbackAlarmMinutes,
        )
        assertEquals(ReminderDeliveryMode.EXACT_ALARM, restoredResult.mode)
        assertEquals(1, gateway.activeAlarms.size)
        assertEquals(link1.eventId, link3!!.eventId)
        assertNull(calendarStore.eventAlarms[link3.eventId])
        assertFalse(calendarStore.appEvents().single().request.hasAlarm)
    }

    @Test
    fun skipsExpiredOffsetsSchedulesFutureOnesAndCancelsTrackedAlarms() {
        val baseNowMs = 1_790_000_000_000L
        val item = sampleItem(
            id = "item-multi-offset",
            startAt = baseNowMs + TimeUnit.MINUTES.toMillis(20),
            reminderMinutesJson = "[30, 15, 0]",
        )
        val gateway = FakeAlarmGateway(canScheduleExact = true)
        val scheduler = ExactReminderScheduler(
            alarmGateway = gateway,
            registry = InMemoryAlarmRegistry(),
            nowEpochMs = { baseNowMs },
        )

        val result = scheduler.scheduleForItem(item)
        assertEquals(ReminderDeliveryMode.EXACT_ALARM, result.mode)
        assertEquals(2, result.scheduledAlarmCount)
        assertEquals(1, result.skippedExpiredCount)
        assertEquals(2, gateway.activeAlarms.size)
        assertEquals(
            setOf(
                item.startAt - TimeUnit.MINUTES.toMillis(15),
                item.startAt,
            ),
            gateway.activeAlarms.values.map { it.triggerAtEpochMs }.toSet(),
        )

        // Cancel by itemId alone (registry resolves both 15m and 0m offsets)
        val cancelledCount = scheduler.cancelItem(item.id)
        assertEquals(2, cancelledCount)
        assertTrue(gateway.activeAlarms.isEmpty())
    }

    @Test
    fun rescheduleAllCancelsDeletedOrTerminalItemsAndRebuildsActiveOnes() {
        val baseNowMs = 1_790_000_000_000L
        val activeItem = sampleItem(
            id = "item-active",
            startAt = baseNowMs + TimeUnit.MINUTES.toMillis(45),
            reminderMinutesJson = "[15]",
            status = "planned",
        )
        val shelvedItem = sampleItem(
            id = "item-shelved",
            startAt = baseNowMs + TimeUnit.MINUTES.toMillis(50),
            reminderMinutesJson = "[15]",
            status = "shelved",
        )
        val orphanItem = sampleItem(
            id = "item-orphan",
            startAt = baseNowMs + TimeUnit.MINUTES.toMillis(90),
            reminderMinutesJson = "[10]",
            status = "planned",
        )

        val gateway = FakeAlarmGateway(canScheduleExact = true)
        val scheduler = ExactReminderScheduler(
            alarmGateway = gateway,
            registry = InMemoryAlarmRegistry(),
            nowEpochMs = { baseNowMs },
        )
        scheduler.scheduleForItem(orphanItem)
        scheduler.scheduleForItem(shelvedItem.copy(status = "planned"))
        assertEquals(2, gateway.activeAlarms.size)

        val batch = scheduler.rescheduleAll(listOf(activeItem, shelvedItem))
        assertEquals(ReminderDeliveryMode.EXACT_ALARM, batch.mode)
        assertEquals(1, batch.scheduledAlarmCount)
        assertEquals(2, batch.cancelledItemCount)
        assertEquals(1, gateway.activeAlarms.size)
        assertEquals("item-active", gateway.activeAlarms.values.single().itemId)
    }

    @Test
    fun lockscreenNotificationSpecHidesSensitiveDetailsAndTargetsTodayScreen() {
        val spec = ExactReminderScheduler.buildNotificationSpec(
            itemId = "plan-1:bp-med",
            title = "服用降压药并测量血压",
            message = "请按医嘱 19:00 服药",
        )

        assertTrue(spec.isVisibilityPrivate)
        assertEquals("人生健康规划助手", spec.publicTitle)
        assertEquals("有一项个人安排", spec.publicText)
        assertFalse(spec.publicTitle.contains("降压药"))
        assertFalse(spec.publicText.contains("血压"))
        assertEquals("服用降压药并测量血压", spec.privateTitle)
        assertEquals(ExactReminderScheduler.DESTINATION_TODAY, spec.targetDestination)
        assertEquals("today", spec.targetDestination)
        assertEquals("plan-1:bp-med", spec.planItemId)
    }

    @Test
    fun bootPolicyOnlyTriggersOnSupportedSystemBroadcasts() {
        assertTrue(ReminderBootPolicy.shouldTriggerReschedule(ReminderBootPolicy.ACTION_BOOT_COMPLETED))
        assertTrue(ReminderBootPolicy.shouldTriggerReschedule(ReminderBootPolicy.ACTION_TIME_SET))
        assertTrue(ReminderBootPolicy.shouldTriggerReschedule(ReminderBootPolicy.ACTION_TIMEZONE_CHANGED))
        assertTrue(
            ReminderBootPolicy.shouldTriggerReschedule(
                ReminderBootPolicy.ACTION_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            ),
        )
        assertFalse(ReminderBootPolicy.shouldTriggerReschedule(null))
        assertFalse(ReminderBootPolicy.shouldTriggerReschedule("android.intent.action.SCREEN_ON"))
    }

    @Test
    fun x6DailyReviewPolicyDoesNotResetTonightReviewWhenOpeningAppAt210001() {
        // Initial launch before metadata exists: schedule with KEEP
        assertTrue(
            DailyReviewSchedulePolicy.shouldReschedule(
                alreadyScheduled = false,
                scheduledHour = null,
                scheduledMinute = null,
                targetHour = 21,
                targetMinute = 0,
            ),
        )
        assertEquals(
            DailyReviewEnqueueMode.KEEP,
            DailyReviewSchedulePolicy.resolveEnqueueMode(
                alreadyScheduled = false,
                scheduledHour = null,
                scheduledMinute = null,
                targetHour = 21,
                targetMinute = 0,
            ),
        )

        // Already scheduled at 21:00; user opens app at 21:00:01 with unchanged target 21:00 -> SKIP!
        assertFalse(
            DailyReviewSchedulePolicy.shouldReschedule(
                alreadyScheduled = true,
                scheduledHour = 21,
                scheduledMinute = 0,
                targetHour = 21,
                targetMinute = 0,
            ),
        )
        assertEquals(
            DailyReviewEnqueueMode.SKIP,
            DailyReviewSchedulePolicy.resolveEnqueueMode(
                alreadyScheduled = true,
                scheduledHour = 21,
                scheduledMinute = 0,
                targetHour = 21,
                targetMinute = 0,
            ),
        )

        // User explicitly changes daily review target to 21:30 -> UPDATE!
        assertTrue(
            DailyReviewSchedulePolicy.shouldReschedule(
                alreadyScheduled = true,
                scheduledHour = 21,
                scheduledMinute = 0,
                targetHour = 21,
                targetMinute = 30,
            ),
        )
        assertEquals(
            DailyReviewEnqueueMode.UPDATE,
            DailyReviewSchedulePolicy.resolveEnqueueMode(
                alreadyScheduled = true,
                scheduledHour = 21,
                scheduledMinute = 0,
                targetHour = 21,
                targetMinute = 30,
            ),
        )

        // Delay sanity checks before and just after 21:00
        val before21 = ZonedDateTime.of(2026, 10, 1, 20, 45, 0, 0, shanghai)
        assertEquals(
            TimeUnit.MINUTES.toMillis(15),
            DailyReviewSchedulePolicy.initialDelayMillis(before21, 21, 0),
        )
        val after21 = ZonedDateTime.of(2026, 10, 1, 21, 0, 1, 0, shanghai)
        assertEquals(
            TimeUnit.HOURS.toMillis(24) - 1_000L,
            DailyReviewSchedulePolicy.initialDelayMillis(after21, 21, 0),
        )
    }

    private fun sampleItem(
        id: String,
        startAt: Long,
        reminderMinutesJson: String = "[15]",
        status: String = "planned",
    ): PlanItemEntity = PlanItemEntity(
        id = id,
        planId = "plan-1",
        domain = "learning",
        title = "深度学习 45 分钟",
        description = "完成架构文档阅读",
        startAt = startAt,
        endAt = startAt + TimeUnit.MINUTES.toMillis(45),
        priority = 4,
        energy = "medium",
        estimatedCost = 0.0,
        reminderMinutesJson = reminderMinutesJson,
        status = status,
    )
}

private class FakeAlarmGateway(
    var canScheduleExact: Boolean = true,
) : AlarmGateway {
    val activeAlarms = linkedMapOf<Int, ScheduledAlarmRequest>()

    override fun canScheduleExactAlarms(): Boolean = canScheduleExact

    override fun setExactAndAllowWhileIdle(request: ScheduledAlarmRequest): Boolean {
        if (!canScheduleExact) return false
        activeAlarms[request.requestCode] = request
        return true
    }

    override fun cancel(requestCode: Int, itemId: String, reminderMinutes: Int) {
        activeAlarms.remove(requestCode)
    }
}
