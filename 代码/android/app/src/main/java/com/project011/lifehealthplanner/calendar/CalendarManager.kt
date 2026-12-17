package com.project011.lifehealthplanner.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.project011.lifehealthplanner.data.local.CalendarLinkEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.remote.BusyBlockDto
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class CalendarManager(
    private val store: CalendarEventStore,
    private val defaultZoneId: () -> ZoneId = ZoneId::systemDefault,
) {
    constructor(context: Context) : this(
        store = AndroidCalendarEventStore(context.applicationContext ?: context),
        defaultZoneId = ZoneId::systemDefault,
    )

    fun hasReadPermission(): Boolean = store.hasReadPermission()

    fun hasWritePermission(): Boolean = store.hasWritePermission()

    /**
     * Reads external busy blocks and all-day banners with explicit permission verification status.
     *
     * Fixes X3 (UTC midnight `ALL_DAY=1` normalization) and excludes the app's own local calendar
     * to prevent self-blocking.
     */
    fun readBusyBlocksWithStatus(
        start: Instant,
        end: Instant,
        zoneId: ZoneId = defaultZoneId(),
        allDayPolicy: CalendarAllDayPolicy = CalendarAllDayPolicy.BANNER_NON_BLOCKING,
    ): CalendarBusyReadResult {
        if (!store.hasReadPermission()) {
            return CalendarBusyReadResult(
                status = CalendarReadStatus.UNVERIFIED_NO_PERMISSION,
                busyBlocks = emptyList(),
                allDayBanners = emptyList(),
            )
        }
        if (!end.isAfter(start)) {
            return CalendarBusyReadResult(
                status = CalendarReadStatus.VERIFIED,
                busyBlocks = emptyList(),
                allDayBanners = emptyList(),
            )
        }
        val appCalendarId = store.findAppCalendarId()
        // Expand raw query window by +/-1 day so UTC-midnight ALL_DAY instances near local
        // timezone boundaries are always returned before exact local-date filtering in parser.
        val queryStartMs = start.minus(1, ChronoUnit.DAYS).toEpochMilli()
        val queryEndMs = end.plus(1, ChronoUnit.DAYS).toEpochMilli()
        val instances = store.queryInstances(queryStartMs, queryEndMs)
        return CalendarBusyParser.parse(
            instances = instances,
            appCalendarId = appCalendarId,
            zoneId = zoneId,
            allDayPolicy = allDayPolicy,
            filterStart = start,
            filterEnd = end,
        )
    }

    /**
     * Backwards-compatible busy-block reader returning anonymized DTOs for AI context and validation.
     */
    fun readBusyBlocks(start: Instant, end: Instant): List<BusyBlockDto> =
        readBusyBlocksWithStatus(start = start, end = end)
            .busyBlocks
            .map { block ->
                BusyBlockDto(
                    startAt = Instant.ofEpochMilli(block.startEpochMs).toString(),
                    endAt = Instant.ofEpochMilli(block.endEpochMs).toString(),
                    label = if (block.isAllDay) "全天忙碌" else "忙碌",
                )
            }

    /**
     * Idempotently writes or updates a plan item in the app's dedicated local calendar.
     *
     * T12 crash-safety: queries by [CalendarEventPolicy.customAppUri] before inserting so a
     * crash between CalendarProvider insert and Room `calendar_links` persistence reuses the
     * existing event instead of creating duplicates.
     *
     * Mutual-exclusion alarm policy: by default [fallbackCalendarAlarmMinutes] is `null`, setting
     * `HAS_ALARM = 0` and clearing native calendar reminders so AlarmManager and Calendar never
     * double-ring. Pass non-null minutes only when operating in calendar-fallback mode.
     */
    fun upsertPlanItemIdempotent(
        item: PlanItemEntity,
        maskSensitive: Boolean = true,
        fallbackCalendarAlarmMinutes: Int? = null,
    ): CalendarLinkEntity? {
        if (!store.hasReadPermission() || !store.hasWritePermission()) return null
        if (item.endAt <= item.startAt) return null
        val calendarId = store.findOrCreateAppCalendarId() ?: return null

        val customAppUri = CalendarEventPolicy.customAppUri(item.id)
        val sanitized = CalendarEventPolicy.sanitizeForCalendar(item, maskSensitive = maskSensitive)
        val normalizedFallbackMinutes = fallbackCalendarAlarmMinutes?.coerceIn(0, 1_440)
        val request = CalendarEventWriteRequest(
            startAtEpochMs = item.startAt,
            endAtEpochMs = item.endAt,
            title = sanitized.title,
            description = sanitized.description,
            timeZoneId = defaultZoneId().id,
            customAppUri = customAppUri,
            hasAlarm = normalizedFallbackMinutes != null,
        )

        val existingEventId = store.findEventIdByCustomAppUri(calendarId, customAppUri)
        if (existingEventId != null && store.updateEvent(calendarId, existingEventId, request)) {
            store.replaceEventAlarm(existingEventId, normalizedFallbackMinutes)
            return CalendarLinkEntity(
                planItemId = item.id,
                eventId = existingEventId,
                calendarId = calendarId,
            )
        }

        val insertedEventId = store.insertEvent(calendarId, request) ?: return null
        store.replaceEventAlarm(insertedEventId, normalizedFallbackMinutes)
        return CalendarLinkEntity(
            planItemId = item.id,
            eventId = insertedEventId,
            calendarId = calendarId,
        )
    }

    /**
     * Backwards-compatible wrapper that delegates to [upsertPlanItemIdempotent] with default
     * sensitive-field masking and zero native calendar alarms (`HAS_ALARM = 0`).
     */
    fun insertPlanItem(item: PlanItemEntity): CalendarLinkEntity? =
        upsertPlanItemIdempotent(
            item = item,
            maskSensitive = true,
            fallbackCalendarAlarmMinutes = null,
        )

    /**
     * Deletes an owned calendar event by [existingLink] and/or [CalendarEventPolicy.customAppUri].
     *
     * Even if the app crashed before saving `calendar_links`, looking up by `CUSTOM_APP_URI`
     * ensures skipped/deleted plan items are completely cleaned out of the dedicated calendar (X4).
     */
    fun deleteByPlanItem(
        planItemId: String,
        existingLink: CalendarLinkEntity? = null,
    ): Boolean {
        if (!store.hasWritePermission()) return false
        if (existingLink == null && !store.hasReadPermission()) return false

        var deletedOk = true
        if (existingLink != null) {
            deletedOk = store.deleteEvent(existingLink.calendarId, existingLink.eventId)
        }

        if (store.hasReadPermission()) {
            val appCalendarId = store.findAppCalendarId()
            if (appCalendarId != null) {
                val customAppUri = CalendarEventPolicy.customAppUri(planItemId)
                var remainingId = store.findEventIdByCustomAppUri(appCalendarId, customAppUri)
                var guard = 0
                while (remainingId != null && guard < MAX_URI_DELETE_SWEEPS) {
                    if (!store.deleteEvent(appCalendarId, remainingId)) {
                        deletedOk = false
                        break
                    }
                    val nextId = store.findEventIdByCustomAppUri(appCalendarId, customAppUri)
                    if (nextId == remainingId) break
                    remainingId = nextId
                    guard += 1
                }
            }
        }
        return deletedOk
    }

    /**
     * Backwards-compatible deletion entrypoint for existing reconciliation callers.
     */
    fun deleteOwnedEvent(link: CalendarLinkEntity): Boolean =
        deleteByPlanItem(planItemId = link.planItemId, existingLink = link)

    companion object {
        internal const val ACCOUNT_NAME: String = "life-health-planner-local"
        private const val MAX_URI_DELETE_SWEEPS: Int = 20
    }
}

class AndroidCalendarEventStore(private val context: Context) : CalendarEventStore {
    override fun hasReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    override fun hasWritePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    override fun findAppCalendarId(): Long? {
        if (!hasReadPermission()) return null
        val projection = arrayOf(CalendarContract.Calendars._ID)
        val selection =
            "${CalendarContract.Calendars.ACCOUNT_NAME} = ? AND ${CalendarContract.Calendars.ACCOUNT_TYPE} = ?"
        val arguments = arrayOf(CalendarManager.ACCOUNT_NAME, CalendarContract.ACCOUNT_TYPE_LOCAL)
        return try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                selection,
                arguments,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        } catch (_: SecurityException) {
            null
        }
    }

    override fun findOrCreateAppCalendarId(): Long? {
        findAppCalendarId()?.let { return it }
        if (!hasWritePermission()) return null

        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, CalendarManager.ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, "life_health_planner")
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, "人生健康规划助手")
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF176B5B.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, CalendarManager.ACCOUNT_NAME)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
        }
        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, CalendarManager.ACCOUNT_NAME)
            .appendQueryParameter(
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.ACCOUNT_TYPE_LOCAL,
            )
            .build()
        return try {
            context.contentResolver.insert(uri, values)?.let { insertedUri ->
                ContentUris.parseId(insertedUri).takeIf { it >= 0L }
            }
        } catch (_: SecurityException) {
            null
        }
    }

    override fun queryInstances(startEpochMs: Long, endEpochMs: Long): List<RawCalendarInstance> {
        if (!hasReadPermission() || endEpochMs <= startEpochMs) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, startEpochMs)
            ContentUris.appendId(it, endEpochMs)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.TITLE,
        )
        return try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            RawCalendarInstance(
                                calendarId = cursor.getLong(0),
                                beginEpochMs = cursor.getLong(1),
                                endEpochMs = cursor.getLong(2),
                                allDay = cursor.getInt(3) == 1,
                                availability = mapAvailability(cursor.getInt(4)),
                                status = mapStatus(cursor.getInt(5)),
                                title = cursor.getString(6).orEmpty(),
                            ),
                        )
                    }
                }
            } ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    override fun findEventIdByCustomAppUri(calendarId: Long, customAppUri: String): Long? {
        if (!hasReadPermission()) return null
        val projection = arrayOf(CalendarContract.Events._ID)
        val selection =
            "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
                "${CalendarContract.Events.CUSTOM_APP_URI} = ? AND " +
                "(${CalendarContract.Events.DELETED} IS NULL OR ${CalendarContract.Events.DELETED} = 0)"
        val arguments = arrayOf(calendarId.toString(), customAppUri)
        val sortOrder = "${CalendarContract.Events._ID} ASC"
        return try {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                arguments,
                sortOrder,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        } catch (_: SecurityException) {
            null
        }
    }

    override fun insertEvent(calendarId: Long, request: CalendarEventWriteRequest): Long? {
        if (!hasWritePermission()) return null
        val values = buildEventValues(calendarId, request, includeCalendarId = true)
        return try {
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)?.let { uri ->
                ContentUris.parseId(uri).takeIf { it >= 0L }
            }
        } catch (_: SecurityException) {
            null
        }
    }

    override fun updateEvent(
        calendarId: Long,
        eventId: Long,
        request: CalendarEventWriteRequest,
    ): Boolean {
        if (!hasWritePermission()) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val values = buildEventValues(calendarId, request, includeCalendarId = false)
        val selection =
            "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
                "(${CalendarContract.Events.DELETED} IS NULL OR ${CalendarContract.Events.DELETED} = 0)"
        return try {
            context.contentResolver.update(uri, values, selection, arrayOf(calendarId.toString())) > 0
        } catch (_: SecurityException) {
            false
        }
    }

    override fun deleteEvent(calendarId: Long, eventId: Long): Boolean {
        if (!hasWritePermission()) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val where = "${CalendarContract.Events.CALENDAR_ID} = ?"
        return try {
            context.contentResolver.delete(uri, where, arrayOf(calendarId.toString()))
            // A missing event is already reconciled; false is reserved for a retryable permission failure.
            true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun replaceEventAlarm(eventId: Long, reminderMinutes: Int?): Boolean {
        if (!hasWritePermission()) return false
        return try {
            context.contentResolver.delete(
                CalendarContract.Reminders.CONTENT_URI,
                "${CalendarContract.Reminders.EVENT_ID} = ?",
                arrayOf(eventId.toString()),
            )
            var alarmWritten = true
            if (reminderMinutes != null) {
                val reminderValues = ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, eventId)
                    put(CalendarContract.Reminders.MINUTES, reminderMinutes.coerceIn(0, 1_440))
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                }
                alarmWritten = context.contentResolver.insert(
                    CalendarContract.Reminders.CONTENT_URI,
                    reminderValues,
                ) != null
            }
            val eventUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val flagValues = ContentValues().apply {
                put(
                    CalendarContract.Events.HAS_ALARM,
                    if (reminderMinutes != null && alarmWritten) 1 else 0,
                )
            }
            context.contentResolver.update(eventUri, flagValues, null, null)
            alarmWritten
        } catch (_: SecurityException) {
            false
        }
    }

    private fun buildEventValues(
        calendarId: Long,
        request: CalendarEventWriteRequest,
        includeCalendarId: Boolean,
    ): ContentValues = ContentValues().apply {
        put(CalendarContract.Events.DTSTART, request.startAtEpochMs)
        put(CalendarContract.Events.DTEND, request.endAtEpochMs)
        put(CalendarContract.Events.TITLE, request.title)
        put(CalendarContract.Events.DESCRIPTION, request.description)
        if (includeCalendarId) {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
        }
        put(CalendarContract.Events.EVENT_TIMEZONE, request.timeZoneId)
        put(CalendarContract.Events.CUSTOM_APP_URI, request.customAppUri)
        put(CalendarContract.Events.CUSTOM_APP_PACKAGE, context.packageName)
        put(CalendarContract.Events.HAS_ALARM, if (request.hasAlarm) 1 else 0)
    }

    private fun mapAvailability(raw: Int): Int = when (raw) {
        CalendarContract.Events.AVAILABILITY_FREE -> CalendarAvailability.FREE
        CalendarContract.Events.AVAILABILITY_TENTATIVE -> CalendarAvailability.TENTATIVE
        else -> CalendarAvailability.BUSY
    }

    private fun mapStatus(raw: Int): Int = when (raw) {
        CalendarContract.Events.STATUS_CANCELED -> CalendarEventStatus.CANCELED
        CalendarContract.Events.STATUS_TENTATIVE -> CalendarEventStatus.TENTATIVE
        else -> CalendarEventStatus.CONFIRMED
    }
}
