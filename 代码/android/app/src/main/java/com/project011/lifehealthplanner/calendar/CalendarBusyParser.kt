package com.project011.lifehealthplanner.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

object CalendarBusyParser {
    private const val MINUTES_PER_DAY = 1_440
    private const val MAX_EXPANDED_DAYS = 366L
    private const val DEFAULT_ALL_DAY_TITLE = "全天日程"
    private const val DEFAULT_TIMED_LABEL = "忙碌"

    /**
     * Parses raw system calendar instances into normalized local busy blocks and all-day banners.
     *
     * Key correctness invariants:
     * 1. Excludes [appCalendarId] unconditionally to prevent self-blocking.
     * 2. Excludes FREE availability, CANCELED status, and invalid intervals (`end <= begin`).
     * 3. Fixes X3: Android stores `ALL_DAY = 1` timestamps at UTC midnight (`00:00:00Z`), so
     *    logical dates are extracted in [ZoneOffset.UTC] rather than [zoneId], preventing
     *    UTC+8 offsets from shifting holidays into `08:00–next day 08:00` 24h blocks.
     * 4. Under default [CalendarAllDayPolicy.BANNER_NON_BLOCKING], all-day items surface only as
     *    [CalendarAllDayBanner] and never enter [CalendarBusyReadResult.busyBlocks].
     */
    fun parse(
        instances: List<RawCalendarInstance>,
        appCalendarId: Long?,
        zoneId: ZoneId,
        allDayPolicy: CalendarAllDayPolicy = CalendarAllDayPolicy.BANNER_NON_BLOCKING,
        filterStart: Instant? = null,
        filterEnd: Instant? = null,
    ): CalendarBusyReadResult {
        val filterStartMs = filterStart?.toEpochMilli()
        val filterEndMs = filterEnd?.toEpochMilli()
        val filterDateRange = computeLocalDateRange(filterStart, filterEnd, zoneId)

        val busyBlocks = mutableListOf<CalendarBusyBlock>()
        val allDayBanners = mutableListOf<CalendarAllDayBanner>()

        for (instance in instances) {
            if (appCalendarId != null && instance.calendarId == appCalendarId) continue
            if (instance.availability == CalendarAvailability.FREE) continue
            if (instance.status == CalendarEventStatus.CANCELED) continue
            if (instance.endEpochMs <= instance.beginEpochMs) continue

            if (instance.allDay) {
                parseAllDayInstance(
                    instance = instance,
                    zoneId = zoneId,
                    allDayPolicy = allDayPolicy,
                    filterDateRange = filterDateRange,
                    bannersOut = allDayBanners,
                    blocksOut = busyBlocks,
                )
            } else {
                parseTimedInstance(
                    instance = instance,
                    zoneId = zoneId,
                    filterStartMs = filterStartMs,
                    filterEndMs = filterEndMs,
                    blocksOut = busyBlocks,
                )
            }
        }

        val sortedBanners = allDayBanners
            .distinct()
            .sortedWith(compareBy<CalendarAllDayBanner> { it.logicalDate }.thenBy { it.title })
        val sortedBlocks = busyBlocks
            .sortedWith(
                compareBy<CalendarBusyBlock> { it.startEpochMs }
                    .thenBy { it.endEpochMs }
                    .thenBy { it.logicalDate }
                    .thenBy { it.startMin }
                    .thenBy { it.label },
            )

        return CalendarBusyReadResult(
            status = CalendarReadStatus.VERIFIED,
            busyBlocks = sortedBlocks,
            allDayBanners = sortedBanners,
        )
    }

    private fun parseAllDayInstance(
        instance: RawCalendarInstance,
        zoneId: ZoneId,
        allDayPolicy: CalendarAllDayPolicy,
        filterDateRange: Pair<LocalDate, LocalDate>?,
        bannersOut: MutableList<CalendarAllDayBanner>,
        blocksOut: MutableList<CalendarBusyBlock>,
    ) {
        val startUtcDate = Instant.ofEpochMilli(instance.beginEpochMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
        val endUtcDate = Instant.ofEpochMilli(instance.endEpochMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
        val rawSpanDays = maxOf(1L, ChronoUnit.DAYS.between(startUtcDate, endUtcDate))
        val lastEventDate = startUtcDate.plusDays(rawSpanDays - 1L)

        val effectiveStartDate: LocalDate
        val effectiveEndDate: LocalDate
        if (filterDateRange != null) {
            val (minDate, maxDate) = filterDateRange
            effectiveStartDate = if (startUtcDate.isAfter(minDate)) startUtcDate else minDate
            effectiveEndDate = if (lastEventDate.isBefore(maxDate)) lastEventDate else maxDate
            if (effectiveStartDate.isAfter(effectiveEndDate)) return
        } else {
            effectiveStartDate = startUtcDate
            effectiveEndDate = startUtcDate.plusDays(minOf(rawSpanDays, MAX_EXPANDED_DAYS) - 1L)
        }

        val title = instance.title.trim().ifBlank { DEFAULT_ALL_DAY_TITLE }
        val dayCount = minOf(
            ChronoUnit.DAYS.between(effectiveStartDate, effectiveEndDate) + 1L,
            MAX_EXPANDED_DAYS,
        )
        for (offset in 0L until dayCount) {
            val logicalDate = effectiveStartDate.plusDays(offset)
            bannersOut.add(CalendarAllDayBanner(logicalDate = logicalDate, title = title))
            if (allDayPolicy == CalendarAllDayPolicy.BLOCK_FULL_DAY) {
                val dayStartMs = logicalDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val dayEndMs = logicalDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                blocksOut.add(
                    CalendarBusyBlock(
                        startEpochMs = dayStartMs,
                        endEpochMs = dayEndMs,
                        logicalDate = logicalDate,
                        startMin = 0,
                        endMin = MINUTES_PER_DAY,
                        label = title,
                        isAllDay = true,
                    ),
                )
            }
        }
    }

    private fun parseTimedInstance(
        instance: RawCalendarInstance,
        zoneId: ZoneId,
        filterStartMs: Long?,
        filterEndMs: Long?,
        blocksOut: MutableList<CalendarBusyBlock>,
    ) {
        if (filterStartMs != null && filterEndMs != null) {
            if (instance.endEpochMs <= filterStartMs || instance.beginEpochMs >= filterEndMs) {
                return
            }
        }

        val effectiveBeginMs = if (filterStartMs != null) {
            maxOf(instance.beginEpochMs, filterStartMs)
        } else {
            instance.beginEpochMs
        }
        val effectiveEndMs = if (filterEndMs != null) {
            minOf(instance.endEpochMs, filterEndMs)
        } else {
            instance.endEpochMs
        }
        if (effectiveEndMs <= effectiveBeginMs) return

        val startZdt = Instant.ofEpochMilli(effectiveBeginMs).atZone(zoneId)
        val endZdt = Instant.ofEpochMilli(effectiveEndMs).atZone(zoneId)
        val label = instance.title.trim().ifBlank { DEFAULT_TIMED_LABEL }

        var currentDate = startZdt.toLocalDate()
        val endDate = endZdt.toLocalDate()
        var safetyCounter = 0L
        while (!currentDate.isAfter(endDate) && safetyCounter < MAX_EXPANDED_DAYS) {
            val dayStartMs = currentDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val nextDayStartMs = currentDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val segmentStartMs = maxOf(effectiveBeginMs, dayStartMs)
            val segmentEndMs = minOf(effectiveEndMs, nextDayStartMs)
            if (segmentEndMs > segmentStartMs) {
                val segStartZdt = Instant.ofEpochMilli(segmentStartMs).atZone(zoneId)
                val startMin = (segStartZdt.hour * 60 + segStartZdt.minute).coerceIn(0, MINUTES_PER_DAY - 1)
                val endMin = if (segmentEndMs == nextDayStartMs) {
                    MINUTES_PER_DAY
                } else {
                    val segEndZdt = Instant.ofEpochMilli(segmentEndMs).atZone(zoneId)
                    val ceilMinute = segEndZdt.hour * 60 + segEndZdt.minute +
                        if (segEndZdt.second > 0 || segEndZdt.nano > 0) 1 else 0
                    ceilMinute.coerceIn(startMin + 1, MINUTES_PER_DAY)
                }
                blocksOut.add(
                    CalendarBusyBlock(
                        startEpochMs = segmentStartMs,
                        endEpochMs = segmentEndMs,
                        logicalDate = currentDate,
                        startMin = startMin,
                        endMin = endMin,
                        label = label,
                        isAllDay = false,
                    ),
                )
            }
            currentDate = currentDate.plusDays(1)
            safetyCounter += 1L
        }
    }

    private fun computeLocalDateRange(
        filterStart: Instant?,
        filterEnd: Instant?,
        zoneId: ZoneId,
    ): Pair<LocalDate, LocalDate>? {
        if (filterStart == null || filterEnd == null || !filterEnd.isAfter(filterStart)) {
            return null
        }
        val startDate = filterStart.atZone(zoneId).toLocalDate()
        val endDate = filterEnd.minusNanos(1).atZone(zoneId).toLocalDate()
        return startDate to if (endDate.isBefore(startDate)) startDate else endDate
    }
}
