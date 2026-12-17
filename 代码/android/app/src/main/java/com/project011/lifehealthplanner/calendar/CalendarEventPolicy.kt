package com.project011.lifehealthplanner.calendar

import com.project011.lifehealthplanner.data.local.PlanItemEntity
import java.util.Locale

data class SanitizedCalendarContent(
    val title: String,
    val description: String,
    val isMasked: Boolean = false,
)

data class CalendarEventWriteRequest(
    val startAtEpochMs: Long,
    val endAtEpochMs: Long,
    val title: String,
    val description: String,
    val timeZoneId: String,
    val customAppUri: String,
    val hasAlarm: Boolean,
)

/**
 * Abstract gateway over Android CalendarProvider so T11/T12 reconciliation and idempotency
 * can be deterministically verified on plain JVM without Robolectric or device IPC.
 */
interface CalendarEventStore {
    fun hasReadPermission(): Boolean

    fun hasWritePermission(): Boolean

    fun findAppCalendarId(): Long?

    fun findOrCreateAppCalendarId(): Long?

    fun queryInstances(startEpochMs: Long, endEpochMs: Long): List<RawCalendarInstance>

    fun findEventIdByCustomAppUri(calendarId: Long, customAppUri: String): Long?

    fun insertEvent(calendarId: Long, request: CalendarEventWriteRequest): Long?

    fun updateEvent(calendarId: Long, eventId: Long, request: CalendarEventWriteRequest): Boolean

    fun deleteEvent(calendarId: Long, eventId: Long): Boolean

    fun replaceEventAlarm(eventId: Long, reminderMinutes: Int?): Boolean
}

object CalendarEventPolicy {
    const val CUSTOM_APP_URI_PREFIX: String = "lifehealth://plan-item/"
    const val MASKED_TITLE: String = "个人安排"
    const val MASKED_DESCRIPTION: String = ""

    private val SENSITIVE_DOMAINS = setOf("health", "medical", "medication")

    private val SENSITIVE_KEYWORDS_ZH = listOf(
        "药",
        "降压",
        "降糖",
        "胰岛素",
        "血压",
        "血糖",
        "血脂",
        "尿酸",
        "体检",
        "就医",
        "挂号",
        "门诊",
        "医院",
        "复查",
        "复诊",
        "随访",
        "化验",
        "抽血",
        "心率",
        "心电",
        "血氧",
        "失眠",
        "抑郁",
        "焦虑",
        "心理",
        "精神",
        "疼痛",
        "头痛",
        "胸痛",
        "腹痛",
        "发烧",
        "感冒",
        "过敏",
        "疫苗",
        "手术",
        "理疗",
        "康复",
        "病",
        "症状",
        "诊断",
        "处方",
        "剂量",
        "经期",
        "痛经",
    )

    private val SENSITIVE_KEYWORDS_EN = listOf(
        "medication",
        "medicine",
        "pill",
        "drug",
        "blood pressure",
        "glucose",
        "insulin",
        "clinic",
        "hospital",
        "doctor",
        "checkup",
        "heart rate",
        "insomnia",
        "depression",
        "anxiety",
        "therapy",
        "pain",
        "symptom",
    )

    fun customAppUri(planItemId: String): String = "$CUSTOM_APP_URI_PREFIX$planItemId"

    fun isSensitive(item: PlanItemEntity): Boolean {
        if (item.domain.trim().lowercase(Locale.ROOT) in SENSITIVE_DOMAINS) {
            return true
        }
        val combined = "${item.title}\n${item.description}"
        if (SENSITIVE_KEYWORDS_ZH.any { keyword -> combined.contains(keyword) }) {
            return true
        }
        val lowerCombined = combined.lowercase(Locale.ROOT)
        return SENSITIVE_KEYWORDS_EN.any { keyword -> lowerCombined.contains(keyword) }
    }

    /**
     * System calendar escapes the app's SQLCipher encryption boundary.
     * When [maskSensitive] is enabled (default), health-domain items and any item containing
     * health/medical/medication sensitive terms are masked to a neutral title and empty description.
     */
    fun sanitizeForCalendar(
        item: PlanItemEntity,
        maskSensitive: Boolean = true,
    ): SanitizedCalendarContent {
        if (maskSensitive && isSensitive(item)) {
            return SanitizedCalendarContent(
                title = MASKED_TITLE,
                description = MASKED_DESCRIPTION,
                isMasked = true,
            )
        }
        return SanitizedCalendarContent(
            title = item.title,
            description = item.description,
            isMasked = false,
        )
    }
}
