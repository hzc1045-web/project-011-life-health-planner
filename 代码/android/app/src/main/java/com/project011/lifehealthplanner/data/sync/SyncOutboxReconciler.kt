package com.project011.lifehealthplanner.data.sync

import com.google.gson.Gson
import com.project011.lifehealthplanner.calendar.CalendarManager
import com.project011.lifehealthplanner.data.command.OutboxDesiredAction
import com.project011.lifehealthplanner.data.command.OutboxSyncStatus
import com.project011.lifehealthplanner.data.command.OutboxTargetType
import com.project011.lifehealthplanner.data.command.PlanItemStatus
import com.project011.lifehealthplanner.data.local.AppDao
import com.project011.lifehealthplanner.data.local.CalendarLinkEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.notifications.ExactReminderScheduler
import com.project011.lifehealthplanner.notifications.ReminderChannelStrategy
import com.project011.lifehealthplanner.notifications.ReminderDeliveryMode
import com.project011.lifehealthplanner.notifications.ReminderPolicy
import com.project011.lifehealthplanner.notifications.ReminderScheduleResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class OutboxReconcileSummary(
    val syncedCount: Int,
    val needsPermissionCount: Int,
    val failedCount: Int,
    val lastError: String? = null,
) {
    val hasIssues: Boolean
        get() = needsPermissionCount > 0 || failedCount > 0

    companion object {
        val EMPTY: OutboxReconcileSummary = OutboxReconcileSummary(
            syncedCount = 0,
            needsPermissionCount = 0,
            failedCount = 0,
            lastError = null,
        )
    }
}

interface OutboxStoragePort {
    suspend fun getPendingOutbox(): List<SyncOutboxEntity>

    suspend fun getPlanItemById(itemId: String): PlanItemEntity?

    suspend fun getCalendarLinkByPlanItemId(planItemId: String): CalendarLinkEntity?

    suspend fun saveCalendarLink(link: CalendarLinkEntity)

    suspend fun deleteCalendarLinkByPlanItemId(planItemId: String)

    suspend fun updateSyncOutboxStatus(
        outboxId: String,
        syncStatus: String,
        retryCount: Int,
        lastError: String,
        updatedAt: Long,
    )
}

interface CalendarSyncPort {
    fun hasReadPermission(): Boolean

    fun hasWritePermission(): Boolean

    fun upsertPlanItemIdempotent(
        item: PlanItemEntity,
        maskSensitive: Boolean,
        fallbackCalendarAlarmMinutes: Int?,
    ): CalendarLinkEntity?

    fun deleteByPlanItem(
        planItemId: String,
        existingLink: CalendarLinkEntity?,
    ): Boolean
}

interface ReminderSyncPort {
    fun canScheduleExactAlarms(): Boolean

    fun isCalendarFallbackPreferred(): Boolean

    fun scheduleForItem(
        item: PlanItemEntity,
        reminderMinutes: List<Int>,
        userPreferCalendarFallback: Boolean,
    ): ReminderScheduleResult

    fun cancelItem(
        itemId: String,
        knownReminderMinutes: Collection<Int>,
    ): Int
}

class RoomOutboxStoragePort(
    private val dao: AppDao,
) : OutboxStoragePort {
    override suspend fun getPendingOutbox(): List<SyncOutboxEntity> = dao.getPendingOutbox()

    override suspend fun getPlanItemById(itemId: String): PlanItemEntity? =
        dao.getPlanItemById(itemId)

    override suspend fun getCalendarLinkByPlanItemId(planItemId: String): CalendarLinkEntity? =
        dao.getCalendarLinkByPlanItemId(planItemId)

    override suspend fun saveCalendarLink(link: CalendarLinkEntity) =
        dao.saveCalendarLink(link)

    override suspend fun deleteCalendarLinkByPlanItemId(planItemId: String) =
        dao.deleteCalendarLinkByPlanItemId(planItemId)

    override suspend fun updateSyncOutboxStatus(
        outboxId: String,
        syncStatus: String,
        retryCount: Int,
        lastError: String,
        updatedAt: Long,
    ) = dao.updateSyncOutboxStatus(outboxId, syncStatus, retryCount, lastError, updatedAt)
}

class CalendarManagerSyncPort(
    private val calendar: CalendarManager,
    private val maskSensitiveProvider: () -> Boolean = { true },
) : CalendarSyncPort {
    override fun hasReadPermission(): Boolean = calendar.hasReadPermission()

    override fun hasWritePermission(): Boolean = calendar.hasWritePermission()

    override fun upsertPlanItemIdempotent(
        item: PlanItemEntity,
        maskSensitive: Boolean,
        fallbackCalendarAlarmMinutes: Int?,
    ): CalendarLinkEntity? = calendar.upsertPlanItemIdempotent(
        item = item,
        maskSensitive = maskSensitive && maskSensitiveProvider(),
        fallbackCalendarAlarmMinutes = fallbackCalendarAlarmMinutes,
    )

    override fun deleteByPlanItem(
        planItemId: String,
        existingLink: CalendarLinkEntity?,
    ): Boolean = calendar.deleteByPlanItem(
        planItemId = planItemId,
        existingLink = existingLink,
    )
}

class ExactReminderSyncPort(
    private val scheduler: ExactReminderScheduler,
    private val calendarFallbackPreferredProvider: () -> Boolean,
    private val extraLegacyCanceller: (String) -> Unit = {},
) : ReminderSyncPort {
    override fun canScheduleExactAlarms(): Boolean = scheduler.canScheduleExactAlarms()

    override fun isCalendarFallbackPreferred(): Boolean = calendarFallbackPreferredProvider()

    override fun scheduleForItem(
        item: PlanItemEntity,
        reminderMinutes: List<Int>,
        userPreferCalendarFallback: Boolean,
    ): ReminderScheduleResult = scheduler.scheduleForItem(
        item = item,
        reminderMinutes = reminderMinutes,
        userPreferCalendarFallback = userPreferCalendarFallback,
    )

    override fun cancelItem(
        itemId: String,
        knownReminderMinutes: Collection<Int>,
    ): Int {
        runCatching { extraLegacyCanceller(itemId) }
        return scheduler.cancelItem(itemId, knownReminderMinutes)
    }
}

/**
 * Idempotent Transactional Outbox reconciler for CalendarProvider (X4/T12) and AlarmManager
 * (OriginOS mutually-exclusive dual insurance, zero double-ring).
 */
class SyncOutboxReconciler(
    private val storage: OutboxStoragePort,
    private val calendar: CalendarSyncPort,
    private val reminder: ReminderSyncPort,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val gson: Gson = Gson(),
) {
    private val reconcileMutex = Mutex()

    suspend fun reconcilePending(
        includePermissionRetries: Boolean = true,
        maskSensitiveCalendar: Boolean = true,
    ): OutboxReconcileSummary = reconcileMutex.withLock {
        val eligibleStatuses = if (includePermissionRetries) {
            RETRYABLE_WITH_PERMISSION_STATUSES
        } else {
            RETRYABLE_WITHOUT_PERMISSION_STATUSES
        }
        val rawPending = storage.getPendingOutbox()
            .filter { it.syncStatus in eligibleStatuses }
        if (rawPending.isEmpty()) return@withLock OutboxReconcileSummary.EMPTY

        val grouped = rawPending.groupBy { it.planItemId to it.targetType }
        var syncedCount = 0
        var needsPermissionCount = 0
        var failedCount = 0
        var lastError: String? = null

        for ((_, entries) in grouped) {
            val sorted = entries.sortedWith(
                compareBy<SyncOutboxEntity> { it.itemVersion }
                    .thenBy { it.updatedAt }
                    .thenBy { it.outboxId },
            )
            val latest = sorted.last()
            val nowMs = nowEpochMs()

            // Retire superseded older versions for the same (planItemId, targetType).
            for (older in sorted.dropLast(1)) {
                storage.updateSyncOutboxStatus(
                    outboxId = older.outboxId,
                    syncStatus = OutboxSyncStatus.SYNCED,
                    retryCount = older.retryCount,
                    lastError = "",
                    updatedAt = nowMs,
                )
            }

            val outcome = when (latest.targetType) {
                OutboxTargetType.CALENDAR -> reconcileCalendar(
                    entry = latest,
                    maskSensitiveCalendar = maskSensitiveCalendar,
                    nowMs = nowMs,
                )
                OutboxTargetType.REMINDER -> reconcileReminder(
                    entry = latest,
                    nowMs = nowMs,
                )
                else -> EntryOutcome(
                    status = OutboxSyncStatus.FAILED,
                    error = "未知同步目标类型：${latest.targetType}",
                )
            }

            when (outcome.status) {
                OutboxSyncStatus.SYNCED -> {
                    storage.updateSyncOutboxStatus(
                        outboxId = latest.outboxId,
                        syncStatus = OutboxSyncStatus.SYNCED,
                        retryCount = latest.retryCount,
                        lastError = "",
                        updatedAt = nowMs,
                    )
                    syncedCount += 1
                }
                OutboxSyncStatus.NEEDS_PERMISSION -> {
                    val err = outcome.error.orEmpty()
                    storage.updateSyncOutboxStatus(
                        outboxId = latest.outboxId,
                        syncStatus = OutboxSyncStatus.NEEDS_PERMISSION,
                        retryCount = latest.retryCount,
                        lastError = err,
                        updatedAt = nowMs,
                    )
                    needsPermissionCount += 1
                    if (err.isNotBlank()) lastError = err
                }
                else -> {
                    val err = outcome.error.orEmpty()
                    storage.updateSyncOutboxStatus(
                        outboxId = latest.outboxId,
                        syncStatus = OutboxSyncStatus.FAILED,
                        retryCount = latest.retryCount + 1,
                        lastError = err,
                        updatedAt = nowMs,
                    )
                    failedCount += 1
                    if (err.isNotBlank()) lastError = err
                }
            }
        }

        OutboxReconcileSummary(
            syncedCount = syncedCount,
            needsPermissionCount = needsPermissionCount,
            failedCount = failedCount,
            lastError = lastError,
        )
    }

    private suspend fun reconcileCalendar(
        entry: SyncOutboxEntity,
        maskSensitiveCalendar: Boolean,
        nowMs: Long,
    ): EntryOutcome {
        return try {
            when (entry.desiredAction) {
                OutboxDesiredAction.UPSERT -> {
                    val item = storage.getPlanItemById(entry.planItemId)
                    if (
                        item == null ||
                        item.status == PlanItemStatus.SKIPPED ||
                        item.status == PlanItemStatus.DELETED ||
                        item.status == PlanItemStatus.SHELVED ||
                        item.status == PlanItemStatus.RESCHEDULED ||
                        item.endAt <= item.startAt
                    ) {
                        return deleteCalendarEventAndLink(entry.planItemId)
                    }
                    if (!calendar.hasReadPermission() || !calendar.hasWritePermission()) {
                        return EntryOutcome(
                            status = OutboxSyncStatus.NEEDS_PERMISSION,
                            error = "缺少系统日历读写权限",
                        )
                    }
                    val reminderMinutes = ReminderPolicy.parseMinutes(item.reminderMinutesJson, gson)
                    val channelPlan = ReminderChannelStrategy.resolveChannelPlan(
                        canScheduleExactAlarms = reminder.canScheduleExactAlarms(),
                        userPreferCalendarFallback = reminder.isCalendarFallbackPreferred(),
                        reminderMinutes = reminderMinutes,
                    )
                    // Only attach native calendar fallback reminder for future planned items;
                    // in default EXACT_ALARM mode calendarFallbackAlarmMinutes is null (HAS_ALARM = 0).
                    val effectiveFallbackMinutes = if (
                        item.status == PlanItemStatus.PLANNED && item.startAt > nowMs
                    ) {
                        channelPlan.calendarFallbackAlarmMinutes
                    } else {
                        null
                    }
                    val link = calendar.upsertPlanItemIdempotent(
                        item = item,
                        maskSensitive = maskSensitiveCalendar,
                        fallbackCalendarAlarmMinutes = effectiveFallbackMinutes,
                    )
                    if (link != null) {
                        storage.saveCalendarLink(link)
                        EntryOutcome(status = OutboxSyncStatus.SYNCED)
                    } else if (!calendar.hasReadPermission() || !calendar.hasWritePermission()) {
                        EntryOutcome(
                            status = OutboxSyncStatus.NEEDS_PERMISSION,
                            error = "缺少系统日历读写权限",
                        )
                    } else {
                        EntryOutcome(
                            status = OutboxSyncStatus.FAILED,
                            error = "写入专属日历失败",
                        )
                    }
                }
                OutboxDesiredAction.DELETE -> deleteCalendarEventAndLink(entry.planItemId)
                else -> EntryOutcome(
                    status = OutboxSyncStatus.FAILED,
                    error = "未知日历对账动作：${entry.desiredAction}",
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            EntryOutcome(
                status = OutboxSyncStatus.FAILED,
                error = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName,
            )
        }
    }

    private suspend fun deleteCalendarEventAndLink(planItemId: String): EntryOutcome {
        val existingLink = storage.getCalendarLinkByPlanItemId(planItemId)
        if (!calendar.hasWritePermission() || (existingLink == null && !calendar.hasReadPermission())) {
            return EntryOutcome(
                status = OutboxSyncStatus.NEEDS_PERMISSION,
                error = "缺少系统日历权限，无法删除已取消事件",
            )
        }
        val deleted = calendar.deleteByPlanItem(
            planItemId = planItemId,
            existingLink = existingLink,
        )
        return if (deleted) {
            storage.deleteCalendarLinkByPlanItemId(planItemId)
            EntryOutcome(status = OutboxSyncStatus.SYNCED)
        } else {
            EntryOutcome(
                status = OutboxSyncStatus.FAILED,
                error = "删除专属日历事件失败",
            )
        }
    }

    private suspend fun reconcileReminder(
        entry: SyncOutboxEntity,
        nowMs: Long,
    ): EntryOutcome {
        return try {
            val item = storage.getPlanItemById(entry.planItemId)
            val knownMinutes = item?.let { ReminderPolicy.parseMinutes(it.reminderMinutesJson, gson) }
                .orEmpty()
            when (entry.desiredAction) {
                OutboxDesiredAction.DELETE -> {
                    reminder.cancelItem(entry.planItemId, knownMinutes)
                    EntryOutcome(status = OutboxSyncStatus.SYNCED)
                }
                OutboxDesiredAction.UPSERT -> {
                    if (
                        item == null ||
                        ReminderPolicy.shouldCancel(item.status) ||
                        item.status == PlanItemStatus.RESCHEDULED ||
                        item.startAt <= nowMs
                    ) {
                        reminder.cancelItem(entry.planItemId, knownMinutes)
                        return EntryOutcome(status = OutboxSyncStatus.SYNCED)
                    }
                    val preferCalendarFallback = reminder.isCalendarFallbackPreferred()
                    val scheduleResult = reminder.scheduleForItem(
                        item = item,
                        reminderMinutes = knownMinutes,
                        userPreferCalendarFallback = preferCalendarFallback,
                    )
                    when (scheduleResult.mode) {
                        ReminderDeliveryMode.EXACT_ALARM ->
                            EntryOutcome(status = OutboxSyncStatus.SYNCED)
                        ReminderDeliveryMode.CALENDAR_FALLBACK ->
                            // scheduleForItem has already cancelled local exact alarms (zero double-ring).
                            EntryOutcome(status = OutboxSyncStatus.SYNCED)
                        ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE ->
                            EntryOutcome(
                                status = OutboxSyncStatus.NEEDS_PERMISSION,
                                error = "未授予精确闹钟权限（SCHEDULE_EXACT_ALARM）",
                            )
                    }
                }
                else -> EntryOutcome(
                    status = OutboxSyncStatus.FAILED,
                    error = "未知提醒对账动作：${entry.desiredAction}",
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            EntryOutcome(
                status = OutboxSyncStatus.FAILED,
                error = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName,
            )
        }
    }

    private data class EntryOutcome(
        val status: String,
        val error: String? = null,
    )

    companion object {
        private val RETRYABLE_WITHOUT_PERMISSION_STATUSES: Set<String> = setOf(
            OutboxSyncStatus.PENDING,
            OutboxSyncStatus.NEEDS_RECONCILE,
            OutboxSyncStatus.FAILED,
        )
        private val RETRYABLE_WITH_PERMISSION_STATUSES: Set<String> =
            RETRYABLE_WITHOUT_PERMISSION_STATUSES + OutboxSyncStatus.NEEDS_PERMISSION
    }
}
