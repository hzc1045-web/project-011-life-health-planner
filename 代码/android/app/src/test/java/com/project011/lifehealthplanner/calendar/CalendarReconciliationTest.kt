package com.project011.lifehealthplanner.calendar

import com.project011.lifehealthplanner.data.local.PlanItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class CalendarReconciliationTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun t11AllDayHolidayInUtcPlus8DoesNotBlock24hAndAppCalendarIsExcluded() {
        val appCalendarId = 42L
        val holidayCalendarId = 100L
        val workCalendarId = 200L

        val holidayStartUtc = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()
        val holidayEndUtc = Instant.parse("2026-10-02T00:00:00Z").toEpochMilli()

        val meetingStart = LocalDate.of(2026, 10, 1)
            .atTime(14, 0)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()
        val meetingEnd = LocalDate.of(2026, 10, 1)
            .atTime(15, 30)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()

        val ownAppEventStart = LocalDate.of(2026, 10, 1)
            .atTime(9, 0)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()
        val ownAppEventEnd = LocalDate.of(2026, 10, 1)
            .atTime(10, 0)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()

        val instances = listOf(
            // UTC midnight all-day holiday (would become 08:00-next day 08:00 in Asia/Shanghai if mishandled)
            RawCalendarInstance(
                calendarId = holidayCalendarId,
                beginEpochMs = holidayStartUtc,
                endEpochMs = holidayEndUtc,
                allDay = true,
                availability = CalendarAvailability.BUSY,
                status = CalendarEventStatus.CONFIRMED,
                title = "国庆节",
            ),
            // App's own dedicated calendar item (must never self-block)
            RawCalendarInstance(
                calendarId = appCalendarId,
                beginEpochMs = ownAppEventStart,
                endEpochMs = ownAppEventEnd,
                allDay = false,
                availability = CalendarAvailability.BUSY,
                status = CalendarEventStatus.CONFIRMED,
                title = "个人安排",
            ),
            // External normal meeting
            RawCalendarInstance(
                calendarId = workCalendarId,
                beginEpochMs = meetingStart,
                endEpochMs = meetingEnd,
                allDay = false,
                availability = CalendarAvailability.BUSY,
                status = CalendarEventStatus.CONFIRMED,
                title = "项目评审会",
            ),
            // External FREE event (must be excluded)
            RawCalendarInstance(
                calendarId = workCalendarId,
                beginEpochMs = ownAppEventStart,
                endEpochMs = ownAppEventEnd,
                allDay = false,
                availability = CalendarAvailability.FREE,
                status = CalendarEventStatus.CONFIRMED,
                title = "可选讲座",
            ),
            // External CANCELED event (must be excluded)
            RawCalendarInstance(
                calendarId = workCalendarId,
                beginEpochMs = ownAppEventStart,
                endEpochMs = ownAppEventEnd,
                allDay = false,
                availability = CalendarAvailability.BUSY,
                status = CalendarEventStatus.CANCELED,
                title = "已取消会议",
            ),
            // Invalid zero-length event (must be excluded)
            RawCalendarInstance(
                calendarId = workCalendarId,
                beginEpochMs = meetingStart,
                endEpochMs = meetingStart,
                allDay = false,
                availability = CalendarAvailability.BUSY,
                status = CalendarEventStatus.CONFIRMED,
                title = "无效事件",
            ),
        )

        val result = CalendarBusyParser.parse(
            instances = instances,
            appCalendarId = appCalendarId,
            zoneId = shanghai,
            allDayPolicy = CalendarAllDayPolicy.BANNER_NON_BLOCKING,
        )

        assertEquals(CalendarReadStatus.VERIFIED, result.status)
        assertEquals(
            listOf(CalendarAllDayBanner(LocalDate.of(2026, 10, 1), "国庆节")),
            result.allDayBanners,
        )
        assertEquals(1, result.busyBlocks.size)
        val meetingBlock = result.busyBlocks.single()
        assertEquals(LocalDate.of(2026, 10, 1), meetingBlock.logicalDate)
        assertEquals(14 * 60, meetingBlock.startMin)
        assertEquals(15 * 60 + 30, meetingBlock.endMin)
        assertEquals("项目评审会", meetingBlock.label)
        assertFalse(meetingBlock.isAllDay)
    }

    @Test
    fun allDayExplicitBlockFullDayUsesLocalMidnightNotUtcShiftedWindow() {
        val holidayStartUtc = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()
        val holidayEndUtc = Instant.parse("2026-10-04T00:00:00Z").toEpochMilli()

        val result = CalendarBusyParser.parse(
            instances = listOf(
                RawCalendarInstance(
                    calendarId = 100L,
                    beginEpochMs = holidayStartUtc,
                    endEpochMs = holidayEndUtc,
                    allDay = true,
                    title = "国庆假期",
                ),
            ),
            appCalendarId = 42L,
            zoneId = shanghai,
            allDayPolicy = CalendarAllDayPolicy.BLOCK_FULL_DAY,
        )

        assertEquals(
            listOf(
                LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 2),
                LocalDate.of(2026, 10, 3),
            ),
            result.allDayBanners.map { it.logicalDate },
        )
        assertEquals(3, result.busyBlocks.size)
        val firstDay = result.busyBlocks.first()
        assertEquals(LocalDate.of(2026, 10, 1), firstDay.logicalDate)
        assertEquals(0, firstDay.startMin)
        assertEquals(1_440, firstDay.endMin)
        assertTrue(firstDay.isAllDay)
        assertEquals(
            LocalDate.of(2026, 10, 1).atStartOfDay(shanghai).toInstant().toEpochMilli(),
            firstDay.startEpochMs,
        )
        assertEquals(
            LocalDate.of(2026, 10, 2).atStartOfDay(shanghai).toInstant().toEpochMilli(),
            firstDay.endEpochMs,
        )
    }

    @Test
    fun previousDayAllDayEventDoesNotLeakIntoNextLocalDayQuery() {
        val store = FakeCalendarEventStore(appCalendarId = 42L)
        // 2026-09-30 all-day event in UTC ends at 2026-10-01T00:00:00Z (= 10-01 08:00 Asia/Shanghai)
        store.addExternalInstance(
            RawCalendarInstance(
                calendarId = 100L,
                beginEpochMs = Instant.parse("2026-09-30T00:00:00Z").toEpochMilli(),
                endEpochMs = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli(),
                allDay = true,
                title = "昨日节日",
            ),
        )
        store.addExternalInstance(
            RawCalendarInstance(
                calendarId = 100L,
                beginEpochMs = Instant.parse("2026-10-01T00:00:00Z").toEpochMilli(),
                endEpochMs = Instant.parse("2026-10-02T00:00:00Z").toEpochMilli(),
                allDay = true,
                title = "国庆节",
            ),
        )

        val manager = CalendarManager(store = store, defaultZoneId = { shanghai })
        val oct1Start = LocalDate.of(2026, 10, 1).atStartOfDay(shanghai).toInstant()
        val oct1End = LocalDate.of(2026, 10, 2).atStartOfDay(shanghai).toInstant()

        val result = manager.readBusyBlocksWithStatus(
            start = oct1Start,
            end = oct1End,
            zoneId = shanghai,
        )

        assertEquals(CalendarReadStatus.VERIFIED, result.status)
        assertEquals(
            listOf(CalendarAllDayBanner(LocalDate.of(2026, 10, 1), "国庆节")),
            result.allDayBanners,
        )
        assertTrue(result.busyBlocks.isEmpty())
    }

    @Test
    fun crossMidnightTimedEventSplitsCleanlyAcrossLocalDays() {
        val startMs = LocalDate.of(2026, 10, 1)
            .atTime(22, 30)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()
        val endMs = LocalDate.of(2026, 10, 2)
            .atTime(1, 15)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()

        val result = CalendarBusyParser.parse(
            instances = listOf(
                RawCalendarInstance(
                    calendarId = 200L,
                    beginEpochMs = startMs,
                    endEpochMs = endMs,
                    allDay = false,
                    title = "跨夜值班",
                ),
            ),
            appCalendarId = 42L,
            zoneId = shanghai,
        )

        assertEquals(2, result.busyBlocks.size)
        assertEquals(LocalDate.of(2026, 10, 1), result.busyBlocks[0].logicalDate)
        assertEquals(22 * 60 + 30, result.busyBlocks[0].startMin)
        assertEquals(1_440, result.busyBlocks[0].endMin)
        assertEquals(LocalDate.of(2026, 10, 2), result.busyBlocks[1].logicalDate)
        assertEquals(0, result.busyBlocks[1].startMin)
        assertEquals(75, result.busyBlocks[1].endMin)
    }

    @Test
    fun missingReadPermissionReturnsUnverifiedNoPermission() {
        val store = FakeCalendarEventStore(readPermission = false, writePermission = false)
        val manager = CalendarManager(store = store, defaultZoneId = { shanghai })
        val start = Instant.parse("2026-10-01T00:00:00Z")
        val end = Instant.parse("2026-10-02T00:00:00Z")

        val result = manager.readBusyBlocksWithStatus(start, end, shanghai)

        assertEquals(CalendarReadStatus.UNVERIFIED_NO_PERMISSION, result.status)
        assertTrue(result.busyBlocks.isEmpty())
        assertTrue(result.allDayBanners.isEmpty())
        assertTrue(manager.readBusyBlocks(start, end).isEmpty())
    }

    @Test
    fun t12CrashBetweenCalendarInsertAndLinkPersistenceReusesEventWithoutDuplicates() {
        val store = FakeCalendarEventStore(appCalendarId = 42L)
        val manager = CalendarManager(store = store, defaultZoneId = { shanghai })
        val item = samplePlanItem(
            id = "plan-1:item-42",
            domain = "learning",
            title = "系统设计复盘",
            description = "整理本周笔记",
        )

        // Attempt 1: insert into calendar succeeds, then simulate process crash BEFORE Room saves CalendarLinkEntity.
        val firstLink = manager.upsertPlanItemIdempotent(item)
        assertNotNull(firstLink)
        assertEquals(1, store.appEvents().size)
        assertEquals(1, store.insertCount)
        assertEquals(0, store.updateCount)

        // Simulate restart with empty calendar_links and slightly rescheduled end time.
        val rescheduledItem = item.copy(endAt = item.endAt + 15 * 60_000L)
        val reconciledLink = manager.upsertPlanItemIdempotent(rescheduledItem)

        assertNotNull(reconciledLink)
        assertEquals(firstLink!!.eventId, reconciledLink!!.eventId)
        assertEquals(firstLink.calendarId, reconciledLink.calendarId)
        assertEquals(1, store.appEvents().size)
        assertEquals(1, store.insertCount)
        assertEquals(1, store.updateCount)
        assertEquals(
            CalendarEventPolicy.customAppUri(item.id),
            store.appEvents().single().request.customAppUri,
        )
        assertEquals(rescheduledItem.endAt, store.appEvents().single().request.endAtEpochMs)
    }

    @Test
    fun x4DeleteByPlanItemCleansUpOrphanedEventEvenWithoutSavedLink() {
        val store = FakeCalendarEventStore(appCalendarId = 42L)
        val manager = CalendarManager(store = store, defaultZoneId = { shanghai })
        val item = samplePlanItem(
            id = "plan-1:skipped-item",
            domain = "learning",
            title = "英语精读",
            description = "阅读 2 篇",
        )

        assertNotNull(manager.upsertPlanItemIdempotent(item))
        assertEquals(1, store.appEvents().size)

        // Delete without having a stored CalendarLinkEntity (e.g. crash before link save or direct Outbox cleanup)
        val deleted = manager.deleteByPlanItem(planItemId = item.id, existingLink = null)

        assertTrue(deleted)
        assertTrue(store.appEvents().isEmpty())
    }

    @Test
    fun healthDomainAndSensitiveKeywordsAreMaskedByDefaultWhileNormalTasksRemainReadable() {
        val healthItem = samplePlanItem(
            id = "item-health",
            domain = "health",
            title = "晚间测血压",
            description = "记录收缩压与舒张压",
        )
        val disguisedSensitiveItem = samplePlanItem(
            id = "item-work-med",
            domain = "life",
            title = "去医院复查并取药",
            description = "带上上次血糖化验单",
        )
        val learningItem = samplePlanItem(
            id = "item-learn",
            domain = "learning",
            title = "算法题练习",
            description = "完成 2 道动态规划",
        )

        val maskedHealth = CalendarEventPolicy.sanitizeForCalendar(healthItem, maskSensitive = true)
        assertEquals("个人安排", maskedHealth.title)
        assertEquals("", maskedHealth.description)
        assertTrue(maskedHealth.isMasked)

        val maskedKeyword = CalendarEventPolicy.sanitizeForCalendar(disguisedSensitiveItem, maskSensitive = true)
        assertEquals("个人安排", maskedKeyword.title)
        assertEquals("", maskedKeyword.description)
        assertTrue(maskedKeyword.isMasked)

        val unmaskedLearning = CalendarEventPolicy.sanitizeForCalendar(learningItem, maskSensitive = true)
        assertEquals("算法题练习", unmaskedLearning.title)
        assertEquals("完成 2 道动态规划", unmaskedLearning.description)
        assertFalse(unmaskedLearning.isMasked)

        val optOutMask = CalendarEventPolicy.sanitizeForCalendar(healthItem, maskSensitive = false)
        assertEquals("晚间测血压", optOutMask.title)
        assertEquals("记录收缩压与舒张压", optOutMask.description)
        assertFalse(optOutMask.isMasked)
    }

    @Test
    fun hasAlarmDefaultsToZeroAndTogglesCleanlyForCalendarFallback() {
        val store = FakeCalendarEventStore(appCalendarId = 42L)
        val manager = CalendarManager(store = store, defaultZoneId = { shanghai })
        val item = samplePlanItem(
            id = "item-alarm-toggle",
            domain = "health",
            title = "降压药提醒",
            description = "饭后服用",
        )

        // Default mode: Exact Alarm handles reminder -> calendar MUST have HAS_ALARM = 0 and no reminder rows.
        val link = manager.upsertPlanItemIdempotent(item, fallbackCalendarAlarmMinutes = null)
        assertNotNull(link)
        val initialEvent = store.appEvents().single()
        assertFalse(initialEvent.request.hasAlarm)
        assertNull(store.eventAlarms[link!!.eventId])
        // Also confirms sensitive masking happened inside CalendarManager write path
        assertEquals("个人安排", initialEvent.request.title)
        assertEquals("", initialEvent.request.description)

        // Switch to OriginOS calendar fallback: HAS_ALARM = 1 with 15 min native alert (same eventId reused).
        val fallbackLink = manager.upsertPlanItemIdempotent(item, fallbackCalendarAlarmMinutes = 15)
        assertEquals(link.eventId, fallbackLink?.eventId)
        val fallbackEvent = store.appEvents().single()
        assertTrue(fallbackEvent.request.hasAlarm)
        assertEquals(15, store.eventAlarms[link.eventId])

        // Switch back to exact alarm: HAS_ALARM returns to 0 and native calendar reminder is stripped.
        val backLink = manager.upsertPlanItemIdempotent(item, fallbackCalendarAlarmMinutes = null)
        assertEquals(link.eventId, backLink?.eventId)
        val restoredEvent = store.appEvents().single()
        assertFalse(restoredEvent.request.hasAlarm)
        assertNull(store.eventAlarms[link.eventId])
    }

    private fun samplePlanItem(
        id: String,
        domain: String,
        title: String,
        description: String,
    ): PlanItemEntity {
        val start = LocalDate.of(2026, 10, 1)
            .atTime(10, 0)
            .atZone(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
        return PlanItemEntity(
            id = id,
            planId = "plan-1",
            domain = domain,
            title = title,
            description = description,
            startAt = start,
            endAt = start + 30 * 60_000L,
            priority = 4,
            energy = "medium",
            estimatedCost = 0.0,
            reminderMinutesJson = "[15]",
            status = "planned",
        )
    }
}

internal data class FakeStoredCalendarEvent(
    val eventId: Long,
    val calendarId: Long,
    val request: CalendarEventWriteRequest,
)

internal class FakeCalendarEventStore(
    private var appCalendarId: Long? = 42L,
    private val readPermission: Boolean = true,
    private val writePermission: Boolean = true,
) : CalendarEventStore {
    private var nextEventId: Long = 1_000L
    private val events = linkedMapOf<Long, FakeStoredCalendarEvent>()
    private val externalInstances = mutableListOf<RawCalendarInstance>()
    val eventAlarms = linkedMapOf<Long, Int?>()
    var insertCount: Int = 0
        private set
    var updateCount: Int = 0
        private set

    fun addExternalInstance(instance: RawCalendarInstance) {
        externalInstances.add(instance)
    }

    fun appEvents(): List<FakeStoredCalendarEvent> =
        events.values.filter { it.calendarId == appCalendarId }

    override fun hasReadPermission(): Boolean = readPermission

    override fun hasWritePermission(): Boolean = writePermission

    override fun findAppCalendarId(): Long? = if (readPermission) appCalendarId else null

    override fun findOrCreateAppCalendarId(): Long? {
        if (!readPermission || !writePermission) return null
        if (appCalendarId == null) appCalendarId = 42L
        return appCalendarId
    }

    override fun queryInstances(startEpochMs: Long, endEpochMs: Long): List<RawCalendarInstance> {
        if (!readPermission) return emptyList()
        val ownInstances = events.values.map { event ->
            RawCalendarInstance(
                calendarId = event.calendarId,
                beginEpochMs = event.request.startAtEpochMs,
                endEpochMs = event.request.endAtEpochMs,
                allDay = false,
                availability = CalendarAvailability.BUSY,
                status = CalendarEventStatus.CONFIRMED,
                title = event.request.title,
            )
        }
        return (externalInstances + ownInstances).filter {
            it.endEpochMs > startEpochMs && it.beginEpochMs < endEpochMs
        }
    }

    override fun findEventIdByCustomAppUri(calendarId: Long, customAppUri: String): Long? {
        if (!readPermission) return null
        return events.values.firstOrNull {
            it.calendarId == calendarId && it.request.customAppUri == customAppUri
        }?.eventId
    }

    override fun insertEvent(calendarId: Long, request: CalendarEventWriteRequest): Long? {
        if (!writePermission) return null
        val id = nextEventId++
        events[id] = FakeStoredCalendarEvent(id, calendarId, request)
        insertCount += 1
        return id
    }

    override fun updateEvent(
        calendarId: Long,
        eventId: Long,
        request: CalendarEventWriteRequest,
    ): Boolean {
        if (!writePermission) return false
        val existing = events[eventId] ?: return false
        if (existing.calendarId != calendarId) return false
        events[eventId] = FakeStoredCalendarEvent(eventId, calendarId, request)
        updateCount += 1
        return true
    }

    override fun deleteEvent(calendarId: Long, eventId: Long): Boolean {
        if (!writePermission) return false
        val existing = events[eventId]
        if (existing != null && existing.calendarId == calendarId) {
            events.remove(eventId)
            eventAlarms.remove(eventId)
        }
        return true
    }

    override fun replaceEventAlarm(eventId: Long, reminderMinutes: Int?): Boolean {
        if (!writePermission) return false
        val existing = events[eventId] ?: return false
        if (reminderMinutes == null) {
            eventAlarms.remove(eventId)
            events[eventId] = existing.copy(request = existing.request.copy(hasAlarm = false))
        } else {
            eventAlarms[eventId] = reminderMinutes
            events[eventId] = existing.copy(request = existing.request.copy(hasAlarm = true))
        }
        return true
    }
}
