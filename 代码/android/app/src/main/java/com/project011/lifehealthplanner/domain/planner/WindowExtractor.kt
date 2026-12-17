package com.project011.lifehealthplanner.domain.planner

import java.time.LocalDate

object WindowExtractor {
    const val DEFAULT_NOW_BUFFER_MINUTES: Int = 5
    const val DEFAULT_MIN_WINDOW_MINUTES: Int = 5

    internal data class MinuteInterval(
        val startMin: Int,
        val endMin: Int,
    ) {
        val duration: Int get() = (endMin - startMin).coerceAtLeast(0)
    }

    fun extract(
        logicalDate: LocalDate,
        nowMin: Int,
        horizonDays: Int = 7,
        routineBusyWindows: List<RoutineBusyWindow> = emptyList(),
        adHocBusyWindows: List<AdHocBusyWindow> = emptyList(),
        externalCalendarBusy: List<ExternalCalendarBusy> = emptyList(),
        allDayPolicy: AllDayBlockPolicy = AllDayBlockPolicy.BANNER_NON_BLOCKING,
        sleepWindow: SleepWindow = SleepWindow(),
        lockedOccupancies: List<LockedOccupancy> = emptyList(),
        nowBufferMinutes: Int = DEFAULT_NOW_BUFFER_MINUTES,
        minWindowMinutes: Int = DEFAULT_MIN_WINDOW_MINUTES,
    ): HorizonWindows {
        val safeHorizonDays = horizonDays.coerceAtLeast(1)
        val todayCutoffMin = (nowMin.coerceIn(0, MINUTES_PER_DAY) + nowBufferMinutes.coerceAtLeast(0))
            .coerceIn(0, MINUTES_PER_DAY)
        val sleepBusy = buildSleepIntervals(sleepWindow)

        var todayWindows: List<TimeWindow> = emptyList()
        var todayWakingFreeMinutes = 0
        val futureDays = LinkedHashMap<LocalDate, List<TimeWindow>>()
        val allDays = mutableListOf<TimeWindow>()
        val todayBanners = mutableListOf<String>()

        for (dayOffset in 0 until safeHorizonDays) {
            val date = logicalDate.plusDays(dayOffset.toLong())
            val rigidBusy = mutableListOf<MinuteInterval>()
            rigidBusy += sleepBusy

            // 1. Routine busy templates expanded by dayOfWeekMask
            routineBusyWindows.forEach { routine ->
                if (routine.appliesTo(date.dayOfWeek)) {
                    addClampedInterval(rigidBusy, routine.startMin, routine.endMin)
                }
            }

            // 2. Ad-hoc busy blocks matching logicalDate
            adHocBusyWindows.forEach { adHoc ->
                if (adHoc.logicalDate == date) {
                    addClampedInterval(rigidBusy, adHoc.startMin, adHoc.endMin)
                }
            }

            // 3. Optional external calendar busy blocks (all-day policy strictly respected)
            externalCalendarBusy.forEach { ext ->
                if (ext.logicalDate == date) {
                    if (ext.isAllDay) {
                        if (dayOffset == 0 && ext.label.isNotBlank()) {
                            todayBanners += ext.label
                        }
                        if (allDayPolicy == AllDayBlockPolicy.BLOCK_FULL_DAY) {
                            rigidBusy += MinuteInterval(0, MINUTES_PER_DAY)
                        }
                    } else {
                        addClampedInterval(rigidBusy, ext.startMin, ext.endMin)
                    }
                }
            }

            // 6. Today's current time cutoff (now + 5 min)
            if (dayOffset == 0 && todayCutoffMin > 0) {
                rigidBusy += MinuteInterval(0, todayCutoffMin)
            }

            // Compute today's waking free baseline before deducting locked tasks
            // (used for the mandatory >= 20% slack floor baseline).
            if (dayOffset == 0) {
                val wakingFreeIntervals = complement(mergeIntervals(rigidBusy))
                todayWakingFreeMinutes = wakingFreeIntervals.sumOf { it.duration }
            }

            // 5. Locked & completed occupancies (including recovery tail for vigorous/recovery items)
            val allBusy = ArrayList<MinuteInterval>(rigidBusy.size + lockedOccupancies.size)
            allBusy += rigidBusy
            lockedOccupancies.forEach { lock ->
                if (lock.logicalDate == date && lock.endMin > lock.startMin) {
                    val recovery = TransitionBufferPolicy.effectiveRecovery(
                        recoveryMinutes = lock.recoveryMinutes,
                        intensityLevel = lock.intensityLevel,
                    )
                    addClampedInterval(allBusy, lock.startMin, lock.endMin + recovery)
                }
            }

            val freeIntervals = complement(mergeIntervals(allBusy))
            val windowsForDay = freeIntervals
                .filter { it.duration >= minWindowMinutes.coerceAtLeast(1) }
                .map { interval ->
                    TimeWindow(
                        windowId = "d${dayOffset}_${interval.startMin}_${interval.endMin}",
                        logicalDate = date,
                        dayOffset = dayOffset,
                        startMin = interval.startMin,
                        endMin = interval.endMin,
                    )
                }

            if (dayOffset == 0) {
                todayWindows = windowsForDay
            } else {
                futureDays[date] = windowsForDay
            }
            allDays += windowsForDay
        }

        return HorizonWindows(
            today = todayWindows,
            futureDays = futureDays,
            allDays = allDays,
            todayWakingFreeMinutes = todayWakingFreeMinutes,
            allDayBanners = todayBanners.distinct(),
        )
    }

    internal fun buildSleepIntervals(sleepWindow: SleepWindow): List<MinuteInterval> {
        val start = sleepWindow.sleepStartMin
        val end = sleepWindow.wakeEndMin
        if (start == end) return emptyList()
        return if (start > end) {
            // Cross-midnight protection, e.g. 23:00-07:00 => [0, 420) and [1380, 1440)
            buildList {
                if (end > 0) add(MinuteInterval(0, end))
                if (start < MINUTES_PER_DAY) add(MinuteInterval(start, MINUTES_PER_DAY))
            }
        } else {
            listOf(MinuteInterval(start, end))
        }
    }

    private fun addClampedInterval(
        target: MutableList<MinuteInterval>,
        rawStart: Int,
        rawEnd: Int,
    ) {
        val start = rawStart.coerceIn(0, MINUTES_PER_DAY)
        val end = rawEnd.coerceIn(0, MINUTES_PER_DAY)
        if (end > start) {
            target += MinuteInterval(start, end)
        }
    }

    internal fun mergeIntervals(intervals: List<MinuteInterval>): List<MinuteInterval> {
        if (intervals.isEmpty()) return emptyList()
        val sorted = intervals
            .filter { it.endMin > it.startMin }
            .sortedWith(compareBy<MinuteInterval> { it.startMin }.thenBy { it.endMin })
        if (sorted.isEmpty()) return emptyList()

        val merged = ArrayList<MinuteInterval>(sorted.size)
        var current = sorted[0]
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.startMin <= current.endMin) {
                if (next.endMin > current.endMin) {
                    current = MinuteInterval(current.startMin, next.endMin)
                }
            } else {
                merged += current
                current = next
            }
        }
        merged += current
        return merged
    }

    internal fun complement(mergedBusy: List<MinuteInterval>): List<MinuteInterval> {
        val free = mutableListOf<MinuteInterval>()
        var cursor = 0
        for (busy in mergedBusy) {
            if (busy.startMin > cursor) {
                free += MinuteInterval(cursor, busy.startMin)
            }
            if (busy.endMin > cursor) {
                cursor = busy.endMin
            }
        }
        if (cursor < MINUTES_PER_DAY) {
            free += MinuteInterval(cursor, MINUTES_PER_DAY)
        }
        return free
    }
}
