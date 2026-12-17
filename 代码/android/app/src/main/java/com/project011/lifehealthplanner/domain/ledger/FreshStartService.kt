package com.project011.lifehealthplanner.domain.ledger

import com.project011.lifehealthplanner.data.local.PlanItemEntity
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class FreshStartAssessment(
    val triggered: Boolean,
    val inactiveDays: Long,
    val itemsToShelve: List<PlanItemEntity>,
    val shelvedItems: List<PlanItemEntity>,
    val bannerMessage: String?,
)

/**
 * Pure Kotlin "Fresh Start" evaluator (F7 mitigation: zero guilt / zero red backlog after gaps).
 *
 * When the user returns after >= 3 inactive days, overdue `planned` items before today 00:00 are
 * quietly moved to `status = "shelved"` without marking them failed or writing penalty ledger rows.
 */
object FreshStartService {
    const val INACTIVE_DAYS_THRESHOLD: Long = 3L
    const val STATUS_PLANNED: String = "planned"
    const val STATUS_SHELVED: String = "shelved"

    fun evaluate(
        lastActiveDate: LocalDate?,
        today: LocalDate,
        planItems: List<PlanItemEntity>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowEpochMs: Long = today.atStartOfDay(zoneId).toInstant().toEpochMilli(),
    ): FreshStartAssessment {
        val rawGap = if (lastActiveDate != null) {
            ChronoUnit.DAYS.between(lastActiveDate, today)
        } else {
            0L
        }
        val inactiveDays = rawGap.coerceAtLeast(0L)
        val triggered = lastActiveDate != null && rawGap >= INACTIVE_DAYS_THRESHOLD
        val existingShelved = planItems.filter { it.status == STATUS_SHELVED }

        if (!triggered) {
            return FreshStartAssessment(
                triggered = false,
                inactiveDays = inactiveDays,
                itemsToShelve = emptyList(),
                shelvedItems = existingShelved.sortedByDescending { it.startAt },
                bannerMessage = null,
            )
        }

        val todayStartEpochMs = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val itemsToShelve = planItems
            .filter { item ->
                item.status == STATUS_PLANNED && isExpiredBeforeToday(item, todayStartEpochMs)
            }
            .sortedBy { it.startAt }
            .map { item ->
                item.copy(
                    status = STATUS_SHELVED,
                    version = item.version + 1,
                    updatedAt = nowEpochMs,
                )
            }

        val allShelved = (existingShelved + itemsToShelve)
            .associateBy { it.id }
            .values
            .sortedByDescending { it.startAt }

        val message = if (itemsToShelve.isNotEmpty()) {
            "欢迎回来，已将 ${itemsToShelve.size} 项过期安排安静收进搁置盒，今天轻装开始"
        } else {
            "欢迎回来，今天只选 1–2 件重要的事轻装开始"
        }

        return FreshStartAssessment(
            triggered = true,
            inactiveDays = inactiveDays,
            itemsToShelve = itemsToShelve,
            shelvedItems = allShelved,
            bannerMessage = message,
        )
    }

    private fun isExpiredBeforeToday(item: PlanItemEntity, todayStartEpochMs: Long): Boolean {
        val effectiveEnd = if (item.endAt > item.startAt) item.endAt else item.startAt
        return effectiveEnd <= todayStartEpochMs
    }
}
