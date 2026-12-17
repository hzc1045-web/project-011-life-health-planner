package com.project011.lifehealthplanner.calendar

import java.time.LocalDate

enum class CalendarReadStatus {
    VERIFIED,
    UNVERIFIED_NO_PERMISSION,
}

enum class CalendarAllDayPolicy {
    BANNER_NON_BLOCKING,
    BLOCK_FULL_DAY,
}

/**
 * Pure Kotlin equivalents of [android.provider.CalendarContract.Events] availability constants
 * so calendar parsing stays 100% deterministic and testable on plain JVM without Android stubs.
 */
object CalendarAvailability {
    const val BUSY: Int = 0
    const val FREE: Int = 1
    const val TENTATIVE: Int = 2
}

/**
 * Pure Kotlin equivalents of [android.provider.CalendarContract.Events] status constants.
 */
object CalendarEventStatus {
    const val TENTATIVE: Int = 0
    const val CONFIRMED: Int = 1
    const val CANCELED: Int = 2
}

data class RawCalendarInstance(
    val calendarId: Long,
    val beginEpochMs: Long,
    val endEpochMs: Long,
    val allDay: Boolean,
    val availability: Int = CalendarAvailability.BUSY,
    val status: Int = CalendarEventStatus.CONFIRMED,
    val title: String = "",
)

data class CalendarAllDayBanner(
    val logicalDate: LocalDate,
    val title: String,
)

data class CalendarBusyBlock(
    val startEpochMs: Long,
    val endEpochMs: Long,
    val logicalDate: LocalDate,
    val startMin: Int,
    val endMin: Int,
    val label: String,
    val isAllDay: Boolean,
)

data class CalendarBusyReadResult(
    val status: CalendarReadStatus,
    val busyBlocks: List<CalendarBusyBlock>,
    val allDayBanners: List<CalendarAllDayBanner>,
)
