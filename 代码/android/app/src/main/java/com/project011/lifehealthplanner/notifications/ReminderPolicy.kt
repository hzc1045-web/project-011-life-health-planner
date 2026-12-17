package com.project011.lifehealthplanner.notifications

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

object ReminderPolicy {
    private val TERMINAL_STATUSES = setOf(
        "completed",
        "partial",
        "skipped",
        "deleted",
        "shelved",
    )

    fun parseMinutes(json: String, gson: Gson = Gson()): List<Int> = runCatching {
        gson.fromJson<List<Int>>(json, object : TypeToken<List<Int>>() {}.type)
            .filter { it in 0..1_440 }
            .distinct()
    }.getOrDefault(emptyList())

    fun shouldCancel(status: String): Boolean = status in TERMINAL_STATUSES

    fun itemTag(itemId: String): String = "plan-item-$itemId"

    fun workName(itemId: String, reminderMinutes: Int): String =
        "plan-reminder-$itemId-$reminderMinutes"

    fun alarmRequestCode(itemId: String, reminderMinutes: Int): Int =
        "plan-alarm|$itemId|$reminderMinutes".hashCode()
}
