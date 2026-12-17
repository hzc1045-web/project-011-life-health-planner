package com.project011.lifehealthplanner.data.command

import androidx.annotation.Keep
import androidx.room.withTransaction
import com.google.gson.Gson
import com.project011.lifehealthplanner.data.local.ActionReceiptEntity
import com.project011.lifehealthplanner.data.local.AppDatabase
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.domain.ledger.CommitmentLedgerEngine
import com.project011.lifehealthplanner.domain.ledger.LedgerActionType
import com.project011.lifehealthplanner.domain.planner.MINUTES_PER_DAY
import com.project011.lifehealthplanner.domain.planner.PlanOption
import com.project011.lifehealthplanner.domain.planner.PreReplanSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

object ReceiptStatus {
    const val APPLIED: String = "APPLIED"
    const val REJECTED_STALE: String = "REJECTED_STALE"
    const val FAILED: String = "FAILED"
}

object OutboxTargetType {
    const val CALENDAR: String = "CALENDAR"
    const val REMINDER: String = "REMINDER"
}

object OutboxDesiredAction {
    const val UPSERT: String = "UPSERT"
    const val DELETE: String = "DELETE"
}

object OutboxSyncStatus {
    const val PENDING: String = "PENDING"
    const val SYNCED: String = "SYNCED"
    const val NEEDS_PERMISSION: String = "NEEDS_PERMISSION"
    const val NEEDS_RECONCILE: String = "NEEDS_RECONCILE"
    const val FAILED: String = "FAILED"
}

object PlanItemStatus {
    const val PLANNED: String = "planned"
    const val COMPLETED: String = "completed"
    const val PARTIAL: String = "partial"
    const val SKIPPED: String = "skipped"
    const val RESCHEDULED: String = "rescheduled"
    const val DELETED: String = "deleted"
    const val SHELVED: String = "shelved"
}

object DeferralReason {
    const val INTERRUPTED: String = "interrupted"
    const val LOW_ENERGY: String = "low_energy"
    const val TOO_HARD: String = "too_hard"
    const val LOW_PRIORITY: String = "low_priority"
}

object CommandType {
    const val COMPLETE: String = "COMPLETE_PLAN_ITEM"
    const val PARTIAL: String = "PARTIAL_PLAN_ITEM"
    const val SKIP: String = "SKIP_PLAN_ITEM"
    const val POSTPONE: String = "POSTPONE_PLAN_ITEM"
    const val ATTACH_DEFERRAL_REASON: String = "ATTACH_DEFERRAL_REASON"
    const val DELETE: String = "DELETE_PLAN_ITEM"
    const val APPLY_REPLAN: String = "APPLY_REPLAN"
    const val UNDO: String = "UNDO_ACTION"
}

sealed interface MutationCommand {
    val operationId: String

    data class CompletePlanItem(
        override val operationId: String = UUID.randomUUID().toString(),
        val itemId: String,
        val expectedVersion: Int,
        val actualMinutes: Int? = null,
        val isEstimated: Boolean = false,
        val difficulty: Int? = null,
        val energy: Int? = null,
        val note: String = "",
        val effectiveDate: LocalDate? = null,
    ) : MutationCommand

    data class PartialPlanItem(
        override val operationId: String = UUID.randomUUID().toString(),
        val itemId: String,
        val expectedVersion: Int,
        val actualMinutes: Int,
        val isEstimated: Boolean = false,
        val difficulty: Int? = null,
        val energy: Int? = null,
        val note: String = "",
        val effectiveDate: LocalDate? = null,
    ) : MutationCommand

    data class SkipPlanItem(
        override val operationId: String = UUID.randomUUID().toString(),
        val itemId: String,
        val expectedVersion: Int,
        val deferralReason: String? = null,
        val note: String = "",
        val effectiveDate: LocalDate? = null,
    ) : MutationCommand

    data class PostponePlanItem(
        override val operationId: String = UUID.randomUUID().toString(),
        val itemId: String,
        val expectedVersion: Int,
        val newStartAtEpochMs: Long? = null,
        val newEndAtEpochMs: Long? = null,
        val deferralReason: String? = null,
        val note: String = "",
        val effectiveDate: LocalDate? = null,
    ) : MutationCommand

    data class AttachDeferralReason(
        override val operationId: String = UUID.randomUUID().toString(),
        val ledgerOperationId: String,
        val deferralReason: String?,
    ) : MutationCommand

    data class DeletePlanItem(
        override val operationId: String = UUID.randomUUID().toString(),
        val itemId: String,
        val expectedVersion: Int,
    ) : MutationCommand

    data class ApplyReplan(
        override val operationId: String = UUID.randomUUID().toString(),
        val planId: String,
        val logicalDate: LocalDate,
        val option: PlanOption,
        val snapshot: PreReplanSnapshot,
        val zoneId: ZoneId = ZoneId.systemDefault(),
    ) : MutationCommand

    data class UndoAction(
        override val operationId: String = UUID.randomUUID().toString(),
        val targetOperationId: String,
    ) : MutationCommand
}

sealed class CommandResult {
    abstract val operationId: String

    data class Applied(
        override val operationId: String,
        val targetId: String,
        val newVersion: Int,
        val createdOutboxCount: Int = 0,
        val affectedItemIds: List<String> = emptyList(),
        val message: String = "",
    ) : CommandResult()

    data class AlreadyApplied(
        override val operationId: String,
        val targetId: String,
        val existingStatus: String,
    ) : CommandResult()

    data class RejectedStale(
        override val operationId: String,
        val targetId: String,
        val expectedVersion: Int,
        val actualVersion: Int,
        val message: String = "计划项已被其他操作更新，请刷新后重试",
    ) : CommandResult()

    data class Failed(
        override val operationId: String,
        val message: String,
    ) : CommandResult()
}

interface CommandStorageGateway {
    suspend fun <T> runInTransaction(block: suspend () -> T): T

    suspend fun getActionReceiptByOperationId(operationId: String): ActionReceiptEntity?

    suspend fun getActionReceiptsByTargetId(targetId: String): List<ActionReceiptEntity>

    suspend fun insertActionReceipt(receipt: ActionReceiptEntity)

    suspend fun getPlanById(planId: String): PlanEntity?

    suspend fun upsertPlan(plan: PlanEntity)

    suspend fun getPlanItemById(itemId: String): PlanItemEntity?

    suspend fun upsertPlanItem(item: PlanItemEntity)

    suspend fun updatePlanItem(item: PlanItemEntity)

    suspend fun getCommitmentById(commitmentId: String): CommitmentEntity?

    suspend fun getCompletionLedgerByOperationId(operationId: String): CompletionLedgerEntity?

    suspend fun getCompletionLedgerByPlanItemId(planItemId: String): List<CompletionLedgerEntity>

    suspend fun insertCompletionLedgerEntry(entry: CompletionLedgerEntity)

    suspend fun markLedgerRevoked(targetOperationId: String, revokedByOperationId: String): Int

    suspend fun updateLedgerDeferralReason(operationId: String, deferralReason: String?): Int

    suspend fun upsertSyncOutboxEntries(entries: List<SyncOutboxEntity>)
}

class RoomCommandStorageGateway(
    private val database: AppDatabase,
) : CommandStorageGateway {
    private val dao = database.dao()

    override suspend fun <T> runInTransaction(block: suspend () -> T): T =
        database.withTransaction { block() }

    override suspend fun getActionReceiptByOperationId(operationId: String): ActionReceiptEntity? =
        dao.getActionReceiptByOperationId(operationId)

    override suspend fun getActionReceiptsByTargetId(targetId: String): List<ActionReceiptEntity> =
        dao.getActionReceiptsByTargetId(targetId)

    override suspend fun insertActionReceipt(receipt: ActionReceiptEntity) =
        dao.insertActionReceipt(receipt)

    override suspend fun getPlanById(planId: String): PlanEntity? =
        dao.getPlanById(planId)

    override suspend fun upsertPlan(plan: PlanEntity) =
        dao.savePlan(plan)

    override suspend fun getPlanItemById(itemId: String): PlanItemEntity? =
        dao.getPlanItemById(itemId)

    override suspend fun upsertPlanItem(item: PlanItemEntity) =
        dao.upsertPlanItem(item)

    override suspend fun updatePlanItem(item: PlanItemEntity) =
        dao.updatePlanItem(item)

    override suspend fun getCommitmentById(commitmentId: String): CommitmentEntity? =
        dao.getCommitmentById(commitmentId)

    override suspend fun getCompletionLedgerByOperationId(operationId: String): CompletionLedgerEntity? =
        dao.getCompletionLedgerByOperationId(operationId)

    override suspend fun getCompletionLedgerByPlanItemId(planItemId: String): List<CompletionLedgerEntity> =
        dao.getCompletionLedgerByPlanItemId(planItemId)

    override suspend fun insertCompletionLedgerEntry(entry: CompletionLedgerEntity) =
        dao.insertCompletionLedgerEntry(entry)

    override suspend fun markLedgerRevoked(
        targetOperationId: String,
        revokedByOperationId: String,
    ): Int = dao.markLedgerRevoked(targetOperationId, revokedByOperationId)

    override suspend fun updateLedgerDeferralReason(
        operationId: String,
        deferralReason: String?,
    ): Int = dao.updateLedgerDeferralReason(operationId, deferralReason)

    override suspend fun upsertSyncOutboxEntries(entries: List<SyncOutboxEntity>) {
        if (entries.isNotEmpty()) {
            dao.upsertSyncOutboxEntries(entries)
        }
    }
}

@Keep
internal data class CommandReverseEnvelope(
    val kind: String = "",
    val singleItem: SingleItemReversePayload? = null,
    val replan: ReplanReversePayload? = null,
)

@Keep
internal data class SingleItemReversePayload(
    val itemId: String = "",
    val previousStatus: String = PlanItemStatus.PLANNED,
    val previousStartAt: Long = 0L,
    val previousEndAt: Long = 0L,
    val previousPostponeCount: Int = 0,
    val previousEstimatedMinutes: Int = 30,
    val previousVersion: Int = 1,
    val postCommandVersion: Int = 2,
    val hadLedgerEntry: Boolean = false,
    val calendarTouched: Boolean = false,
)

@Keep
internal data class ReplanItemUndoState(
    val itemId: String = "",
    val previousStatus: String = PlanItemStatus.PLANNED,
    val previousStartAt: Long = 0L,
    val previousEndAt: Long = 0L,
    val previousEstimatedMinutes: Int = 30,
    val previousPostponeCount: Int = 0,
    val previousVersion: Int = 1,
    val postReplanVersion: Int = 2,
)

@Keep
internal data class ReplanSnapshotRecord(
    val taskId: String = "",
    val startAtEpochMs: Long = 0L,
    val endAtEpochMs: Long = 0L,
    val status: String = PlanItemStatus.PLANNED,
    val version: Int = 1,
)

@Keep
internal data class ReplanReversePayload(
    val snapshotId: String = "",
    val logicalDateIso: String = "",
    val snapshotCreatedAtEpochMs: Long = 0L,
    val snapshotItems: List<ReplanSnapshotRecord> = emptyList(),
    val modifiedItems: List<ReplanItemUndoState> = emptyList(),
    val createdItemIds: List<String> = emptyList(),
)

/**
 * Single-entry transactional command bus enforcing:
 * 1. Coroutine serialization via internal [Mutex]
 * 2. Operation-ID idempotency via `action_receipts` primary key inside transaction
 * 3. Optimistic locking via `plan_items.version` (`REJECTED_STALE` on mismatch)
 * 4. Strictly nullable `difficulty` / `energy` (T7 invariant — zero `coerceIn(1, 5)`)
 * 5. Transactional `sync_outbox` writes (X4 calendar/reminder cleanup on Skip/Delete/Replan/Undo)
 * 6. Reversible `action_receipts.reversePayloadJson` for 1-click Undo including `PreReplanSnapshot`
 */
class MutationCommandExecutor(
    private val storage: CommandStorageGateway,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val zoneId: () -> ZoneId = ZoneId::systemDefault,
    private val gson: Gson = Gson(),
    private val onCommitted: (suspend (CommandResult.Applied) -> Unit)? = null,
) {
    private val executionMutex = Mutex()

    suspend fun execute(command: MutationCommand): CommandResult {
        require(command.operationId.isNotBlank()) { "operationId must not be blank" }
        val result = executionMutex.withLock {
            storage.runInTransaction {
                val existingReceipt = storage.getActionReceiptByOperationId(command.operationId)
                if (existingReceipt != null) {
                    return@runInTransaction receiptToReplayResult(existingReceipt)
                }
                when (command) {
                    is MutationCommand.CompletePlanItem -> handleCompleteOrPartial(
                        operationId = command.operationId,
                        commandType = CommandType.COMPLETE,
                        actionType = LedgerActionType.COMPLETE,
                        targetStatus = PlanItemStatus.COMPLETED,
                        itemId = command.itemId,
                        expectedVersion = command.expectedVersion,
                        actualMinutesOverride = command.actualMinutes,
                        isEstimatedOverride = command.isEstimated,
                        difficulty = command.difficulty,
                        energy = command.energy,
                        note = command.note,
                        effectiveDateOverride = command.effectiveDate,
                    )
                    is MutationCommand.PartialPlanItem -> handleCompleteOrPartial(
                        operationId = command.operationId,
                        commandType = CommandType.PARTIAL,
                        actionType = LedgerActionType.PARTIAL,
                        targetStatus = PlanItemStatus.PARTIAL,
                        itemId = command.itemId,
                        expectedVersion = command.expectedVersion,
                        actualMinutesOverride = command.actualMinutes,
                        isEstimatedOverride = command.isEstimated,
                        difficulty = command.difficulty,
                        energy = command.energy,
                        note = command.note,
                        effectiveDateOverride = command.effectiveDate,
                    )
                    is MutationCommand.SkipPlanItem -> handleSkip(command)
                    is MutationCommand.PostponePlanItem -> handlePostpone(command)
                    is MutationCommand.AttachDeferralReason -> handleAttachDeferralReason(command)
                    is MutationCommand.DeletePlanItem -> handleDelete(command)
                    is MutationCommand.ApplyReplan -> handleApplyReplan(command)
                    is MutationCommand.UndoAction -> handleUndo(command)
                }
            }
        }

        if (result is CommandResult.Applied && onCommitted != null) {
            try {
                onCommitted.invoke(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // External outbox reconciliation failures never rollback or hide local DB commit.
            }
        }
        return result
    }

    private fun receiptToReplayResult(receipt: ActionReceiptEntity): CommandResult = when (receipt.status) {
        ReceiptStatus.APPLIED -> CommandResult.AlreadyApplied(
            operationId = receipt.operationId,
            targetId = receipt.targetId,
            existingStatus = receipt.status,
        )
        ReceiptStatus.REJECTED_STALE -> CommandResult.RejectedStale(
            operationId = receipt.operationId,
            targetId = receipt.targetId,
            expectedVersion = receipt.expectedVersion,
            actualVersion = receipt.expectedVersion,
            message = "该操作此前因版本过期被拒绝",
        )
        else -> CommandResult.AlreadyApplied(
            operationId = receipt.operationId,
            targetId = receipt.targetId,
            existingStatus = receipt.status,
        )
    }

    private suspend fun handleCompleteOrPartial(
        operationId: String,
        commandType: String,
        actionType: String,
        targetStatus: String,
        itemId: String,
        expectedVersion: Int,
        actualMinutesOverride: Int?,
        isEstimatedOverride: Boolean,
        difficulty: Int?,
        energy: Int?,
        note: String,
        effectiveDateOverride: LocalDate?,
    ): CommandResult {
        val nowMs = nowEpochMs()
        if (actionType == LedgerActionType.PARTIAL && (actualMinutesOverride == null || actualMinutesOverride <= 0)) {
            return recordFailed(operationId, commandType, itemId, expectedVersion, nowMs, "部分完成必须填写大于 0 的实际分钟数")
        }
        val item = storage.getPlanItemById(itemId)
            ?: return recordFailed(operationId, commandType, itemId, expectedVersion, nowMs, "未找到对应的计划项")

        if (item.version != expectedVersion) {
            return recordStale(operationId, commandType, itemId, expectedVersion, item.version, nowMs)
        }

        val zone = zoneId()
        val commitment = item.commitmentId?.let { storage.getCommitmentById(it) }
        val resolvedMinutes = resolveActualMinutes(item, actualMinutesOverride)
        val resolvedIsEstimated = actualMinutesOverride == null || isEstimatedOverride
        val minSessionMinutes = commitment?.minSessionMinutes?.coerceAtLeast(1) ?: DEFAULT_MIN_SESSION_MINUTES
        val countsAsSession = when (actionType) {
            LedgerActionType.COMPLETE -> commitment == null || resolvedMinutes >= minSessionMinutes
            LedgerActionType.PARTIAL -> commitment != null && resolvedMinutes >= minSessionMinutes
            else -> false
        }

        val effectiveDate = effectiveDateOverride
            ?: Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val effectiveWeek = CommitmentLedgerEngine.weekKeyOf(effectiveDate)
        val originalCommitmentWeek = resolveOriginalCommitmentWeek(item, commitment, zone)

        // T7 critical invariant: strictly nullable Int? — never coerceIn(1, 5)!
        val safeDifficulty: Int? = difficulty?.takeIf { it in 1..5 }
        val safeEnergy: Int? = energy?.takeIf { it in 1..5 }

        val updatedItem = item.copy(
            status = targetStatus,
            version = item.version + 1,
            updatedAt = nowMs,
        )
        storage.updatePlanItem(updatedItem)

        storage.insertCompletionLedgerEntry(
            CompletionLedgerEntity(
                operationId = operationId,
                planItemId = item.id,
                commitmentId = item.commitmentId,
                actionType = actionType,
                actualMinutes = resolvedMinutes,
                isEstimated = resolvedIsEstimated,
                countsAsSession = countsAsSession,
                effectiveDate = effectiveDate.toString(),
                effectiveWeek = effectiveWeek,
                originalCommitmentWeek = originalCommitmentWeek,
                deferralReason = null,
                difficulty = safeDifficulty,
                energy = safeEnergy,
                revokedByOperationId = null,
                note = note,
                createdAt = nowMs,
            ),
        )

        val outboxEntries = listOf(
            newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            ),
        )
        storage.upsertSyncOutboxEntries(outboxEntries)

        val reverseJson = gson.toJson(
            CommandReverseEnvelope(
                kind = REVERSE_KIND_SINGLE,
                singleItem = SingleItemReversePayload(
                    itemId = item.id,
                    previousStatus = item.status,
                    previousStartAt = item.startAt,
                    previousEndAt = item.endAt,
                    previousPostponeCount = item.postponeCount,
                    previousEstimatedMinutes = item.estimatedMinutes,
                    previousVersion = item.version,
                    postCommandVersion = updatedItem.version,
                    hadLedgerEntry = true,
                    calendarTouched = false,
                ),
            ),
        )
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = operationId,
                commandType = commandType,
                targetId = item.id,
                expectedVersion = expectedVersion,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = reverseJson,
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = operationId,
            targetId = item.id,
            newVersion = updatedItem.version,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = listOf(item.id),
            message = if (actionType == LedgerActionType.PARTIAL) "已记录部分完成" else "已完成",
        )
    }

    private suspend fun handleSkip(command: MutationCommand.SkipPlanItem): CommandResult {
        val nowMs = nowEpochMs()
        val item = storage.getPlanItemById(command.itemId)
            ?: return recordFailed(
                command.operationId,
                CommandType.SKIP,
                command.itemId,
                command.expectedVersion,
                nowMs,
                "未找到对应的计划项",
            )

        if (item.version != command.expectedVersion) {
            return recordStale(
                command.operationId,
                CommandType.SKIP,
                command.itemId,
                command.expectedVersion,
                item.version,
                nowMs,
            )
        }

        val zone = zoneId()
        val commitment = item.commitmentId?.let { storage.getCommitmentById(it) }
        val effectiveDate = command.effectiveDate
            ?: Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val effectiveWeek = CommitmentLedgerEngine.weekKeyOf(effectiveDate)
        val originalCommitmentWeek = resolveOriginalCommitmentWeek(item, commitment, zone)

        val updatedItem = item.copy(
            status = PlanItemStatus.SKIPPED,
            version = item.version + 1,
            updatedAt = nowMs,
        )
        storage.updatePlanItem(updatedItem)

        storage.insertCompletionLedgerEntry(
            CompletionLedgerEntity(
                operationId = command.operationId,
                planItemId = item.id,
                commitmentId = item.commitmentId,
                actionType = LedgerActionType.SKIP,
                actualMinutes = null,
                isEstimated = false,
                countsAsSession = false,
                effectiveDate = effectiveDate.toString(),
                effectiveWeek = effectiveWeek,
                originalCommitmentWeek = originalCommitmentWeek,
                deferralReason = command.deferralReason?.takeIf { it.isNotBlank() },
                difficulty = null,
                energy = null,
                revokedByOperationId = null,
                note = command.note,
                createdAt = nowMs,
            ),
        )

        // X4 root fix: skipping ALWAYS writes both CALENDAR DELETE and REMINDER DELETE into Outbox.
        val outboxEntries = listOf(
            newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            ),
            newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            ),
        )
        storage.upsertSyncOutboxEntries(outboxEntries)

        val reverseJson = gson.toJson(
            CommandReverseEnvelope(
                kind = REVERSE_KIND_SINGLE,
                singleItem = SingleItemReversePayload(
                    itemId = item.id,
                    previousStatus = item.status,
                    previousStartAt = item.startAt,
                    previousEndAt = item.endAt,
                    previousPostponeCount = item.postponeCount,
                    previousEstimatedMinutes = item.estimatedMinutes,
                    previousVersion = item.version,
                    postCommandVersion = updatedItem.version,
                    hadLedgerEntry = true,
                    calendarTouched = true,
                ),
            ),
        )
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.SKIP,
                targetId = item.id,
                expectedVersion = command.expectedVersion,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = reverseJson,
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = item.id,
            newVersion = updatedItem.version,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = listOf(item.id),
            message = "已跳过并安排清理外部日程",
        )
    }

    private suspend fun handlePostpone(command: MutationCommand.PostponePlanItem): CommandResult {
        val nowMs = nowEpochMs()
        val item = storage.getPlanItemById(command.itemId)
            ?: return recordFailed(
                command.operationId,
                CommandType.POSTPONE,
                command.itemId,
                command.expectedVersion,
                nowMs,
                "未找到对应的计划项",
            )

        if (item.version != command.expectedVersion) {
            return recordStale(
                command.operationId,
                CommandType.POSTPONE,
                command.itemId,
                command.expectedVersion,
                item.version,
                nowMs,
            )
        }

        val hasNewSlot = command.newStartAtEpochMs != null &&
            command.newEndAtEpochMs != null &&
            command.newEndAtEpochMs > command.newStartAtEpochMs
        val zone = zoneId()
        val commitment = item.commitmentId?.let { storage.getCommitmentById(it) }
        val effectiveDate = command.effectiveDate
            ?: Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val effectiveWeek = CommitmentLedgerEngine.weekKeyOf(effectiveDate)
        val originalCommitmentWeek = resolveOriginalCommitmentWeek(item, commitment, zone)

        val updatedItem = if (hasNewSlot) {
            item.copy(
                startAt = command.newStartAtEpochMs!!,
                endAt = command.newEndAtEpochMs!!,
                status = PlanItemStatus.PLANNED,
                postponeCount = item.postponeCount + 1,
                version = item.version + 1,
                updatedAt = nowMs,
            )
        } else {
            item.copy(
                status = PlanItemStatus.RESCHEDULED,
                postponeCount = item.postponeCount + 1,
                version = item.version + 1,
                updatedAt = nowMs,
            )
        }
        storage.updatePlanItem(updatedItem)

        storage.insertCompletionLedgerEntry(
            CompletionLedgerEntity(
                operationId = command.operationId,
                planItemId = item.id,
                commitmentId = item.commitmentId,
                actionType = LedgerActionType.POSTPONE,
                actualMinutes = null,
                isEstimated = false,
                countsAsSession = false,
                effectiveDate = effectiveDate.toString(),
                effectiveWeek = effectiveWeek,
                originalCommitmentWeek = originalCommitmentWeek,
                deferralReason = command.deferralReason?.takeIf { it.isNotBlank() },
                difficulty = null,
                energy = null,
                revokedByOperationId = null,
                note = command.note,
                createdAt = nowMs,
            ),
        )

        val outboxAction = if (hasNewSlot) OutboxDesiredAction.UPSERT else OutboxDesiredAction.DELETE
        val outboxEntries = listOf(
            newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = outboxAction,
                nowMs = nowMs,
            ),
            newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = outboxAction,
                nowMs = nowMs,
            ),
        )
        storage.upsertSyncOutboxEntries(outboxEntries)

        val reverseJson = gson.toJson(
            CommandReverseEnvelope(
                kind = REVERSE_KIND_SINGLE,
                singleItem = SingleItemReversePayload(
                    itemId = item.id,
                    previousStatus = item.status,
                    previousStartAt = item.startAt,
                    previousEndAt = item.endAt,
                    previousPostponeCount = item.postponeCount,
                    previousEstimatedMinutes = item.estimatedMinutes,
                    previousVersion = item.version,
                    postCommandVersion = updatedItem.version,
                    hadLedgerEntry = true,
                    calendarTouched = true,
                ),
            ),
        )
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.POSTPONE,
                targetId = item.id,
                expectedVersion = command.expectedVersion,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = reverseJson,
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = item.id,
            newVersion = updatedItem.version,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = listOf(item.id),
            message = "已顺延",
        )
    }

    private suspend fun handleAttachDeferralReason(
        command: MutationCommand.AttachDeferralReason,
    ): CommandResult {
        val nowMs = nowEpochMs()
        val ledger = storage.getCompletionLedgerByOperationId(command.ledgerOperationId)
        if (ledger == null || ledger.revokedByOperationId != null) {
            return recordFailed(
                command.operationId,
                CommandType.ATTACH_DEFERRAL_REASON,
                command.ledgerOperationId,
                0,
                nowMs,
                "未找到可补充归因的账本记录",
            )
        }
        val normalizedReason = command.deferralReason?.trim()?.takeIf { it.isNotEmpty() }
        storage.updateLedgerDeferralReason(command.ledgerOperationId, normalizedReason)
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.ATTACH_DEFERRAL_REASON,
                targetId = command.ledgerOperationId,
                expectedVersion = 0,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = "",
                createdAt = nowMs,
            ),
        )
        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = command.ledgerOperationId,
            newVersion = 0,
            createdOutboxCount = 0,
            affectedItemIds = listOf(ledger.planItemId),
            message = "已记录归因",
        )
    }

    private suspend fun handleDelete(command: MutationCommand.DeletePlanItem): CommandResult {
        val nowMs = nowEpochMs()
        val item = storage.getPlanItemById(command.itemId)
            ?: return recordFailed(
                command.operationId,
                CommandType.DELETE,
                command.itemId,
                command.expectedVersion,
                nowMs,
                "未找到对应的计划项",
            )

        if (item.version != command.expectedVersion) {
            return recordStale(
                command.operationId,
                CommandType.DELETE,
                command.itemId,
                command.expectedVersion,
                item.version,
                nowMs,
            )
        }

        val updatedItem = item.copy(
            status = PlanItemStatus.DELETED,
            version = item.version + 1,
            updatedAt = nowMs,
        )
        storage.updatePlanItem(updatedItem)

        val outboxEntries = listOf(
            newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            ),
            newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = item.id,
                itemVersion = updatedItem.version,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            ),
        )
        storage.upsertSyncOutboxEntries(outboxEntries)

        val reverseJson = gson.toJson(
            CommandReverseEnvelope(
                kind = REVERSE_KIND_SINGLE,
                singleItem = SingleItemReversePayload(
                    itemId = item.id,
                    previousStatus = item.status,
                    previousStartAt = item.startAt,
                    previousEndAt = item.endAt,
                    previousPostponeCount = item.postponeCount,
                    previousEstimatedMinutes = item.estimatedMinutes,
                    previousVersion = item.version,
                    postCommandVersion = updatedItem.version,
                    hadLedgerEntry = false,
                    calendarTouched = true,
                ),
            ),
        )
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.DELETE,
                targetId = item.id,
                expectedVersion = command.expectedVersion,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = reverseJson,
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = item.id,
            newVersion = updatedItem.version,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = listOf(item.id),
            message = "已删除",
        )
    }

    private suspend fun handleApplyReplan(command: MutationCommand.ApplyReplan): CommandResult {
        val nowMs = nowEpochMs()
        // 1. Validate optimistic lock on every item captured in PreReplanSnapshot before mutating.
        for (snapItem in command.snapshot.previousItems) {
            val current = storage.getPlanItemById(snapItem.taskId)
            if (current == null || current.version != snapItem.version) {
                return recordStale(
                    operationId = command.operationId,
                    commandType = CommandType.APPLY_REPLAN,
                    targetId = snapItem.taskId,
                    expectedVersion = snapItem.version,
                    actualVersion = current?.version ?: -1,
                    nowMs = nowMs,
                )
            }
        }

        // 2. Ensure parent PlanEntity exists for any newly instantiated/split PlanItemEntity rows.
        ensureParentPlanExists(command.planId, command.logicalDate, command.zoneId, nowMs)

        val blocksByTask = command.option.blocks
            .groupBy { it.taskId }
            .mapValues { (_, list) -> list.sortedWith(compareBy({ it.chunkIndex }, { it.startMin })) }

        val modifiedItems = mutableListOf<ReplanItemUndoState>()
        val createdItemIds = mutableListOf<String>()
        val outboxEntries = mutableListOf<SyncOutboxEntity>()
        val affectedIds = linkedSetOf<String>()
        val opTag = command.operationId.take(8)

        // 3. Apply kept, moved, split, and newly instantiated blocks.
        for ((taskId, taskBlocks) in blocksByTask) {
            val existing = storage.getPlanItemById(taskId)
            val firstBlock = taskBlocks.first()
            val firstStartMs = toEpochMillis(firstBlock.logicalDate, firstBlock.startMin, command.zoneId)
            val firstEndMs = toEpochMillis(firstBlock.logicalDate, firstBlock.endMin, command.zoneId)

            if (existing != null) {
                val changed = existing.startAt != firstStartMs ||
                    existing.endAt != firstEndMs ||
                    existing.status != PlanItemStatus.PLANNED ||
                    taskBlocks.size > 1
                if (changed) {
                    val newVersion = existing.version + 1
                    val updatedPrimary = existing.copy(
                        startAt = firstStartMs,
                        endAt = firstEndMs,
                        status = PlanItemStatus.PLANNED,
                        estimatedMinutes = if (taskBlocks.size > 1) {
                            firstBlock.durationMinutes.coerceAtLeast(1)
                        } else {
                            existing.estimatedMinutes
                        },
                        version = newVersion,
                        updatedAt = nowMs,
                    )
                    storage.updatePlanItem(updatedPrimary)
                    modifiedItems += ReplanItemUndoState(
                        itemId = existing.id,
                        previousStatus = existing.status,
                        previousStartAt = existing.startAt,
                        previousEndAt = existing.endAt,
                        previousEstimatedMinutes = existing.estimatedMinutes,
                        previousPostponeCount = existing.postponeCount,
                        previousVersion = existing.version,
                        postReplanVersion = newVersion,
                    )
                    affectedIds += existing.id
                    outboxEntries += newOutboxEntry(
                        targetType = OutboxTargetType.CALENDAR,
                        planItemId = existing.id,
                        itemVersion = newVersion,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    )
                    outboxEntries += newOutboxEntry(
                        targetType = OutboxTargetType.REMINDER,
                        planItemId = existing.id,
                        itemVersion = newVersion,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    )
                }

                // Create new PlanItemEntity rows for additional split chunks.
                for (extraBlock in taskBlocks.drop(1)) {
                    val chunkStartMs = toEpochMillis(extraBlock.logicalDate, extraBlock.startMin, command.zoneId)
                    val chunkEndMs = toEpochMillis(extraBlock.logicalDate, extraBlock.endMin, command.zoneId)
                    val chunkId = "${existing.id}#chunk${extraBlock.chunkIndex}:$opTag"
                    val chunkItem = PlanItemEntity(
                        id = chunkId,
                        planId = existing.planId,
                        domain = existing.domain,
                        title = "${existing.title}（第 ${extraBlock.chunkIndex}/${extraBlock.totalChunks} 段）",
                        description = existing.description,
                        startAt = chunkStartMs,
                        endAt = chunkEndMs,
                        priority = existing.priority,
                        energy = existing.energy,
                        estimatedCost = 0.0,
                        goalIdsJson = existing.goalIdsJson,
                        reminderMinutesJson = existing.reminderMinutesJson,
                        safetyTagsJson = existing.safetyTagsJson,
                        status = PlanItemStatus.PLANNED,
                        commitmentId = existing.commitmentId,
                        estimatedMinutes = extraBlock.durationMinutes.coerceAtLeast(1),
                        intensityLevel = existing.intensityLevel,
                        splittable = false,
                        minChunkMinutes = existing.minChunkMinutes,
                        setupCommuteMinutes = existing.setupCommuteMinutes,
                        recoveryMinutes = existing.recoveryMinutes,
                        isLocked = false,
                        postponeCount = existing.postponeCount,
                        dependsOnJson = "[]",
                        version = 1,
                        updatedAt = nowMs,
                    )
                    storage.upsertPlanItem(chunkItem)
                    createdItemIds += chunkId
                    affectedIds += chunkId
                    outboxEntries += newOutboxEntry(
                        targetType = OutboxTargetType.CALENDAR,
                        planItemId = chunkId,
                        itemVersion = 1,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    )
                    outboxEntries += newOutboxEntry(
                        targetType = OutboxTargetType.REMINDER,
                        planItemId = chunkId,
                        itemVersion = 1,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    )
                }
            } else {
                // Brand-new PlanItem(s) instantiated from a Commitment or fresh candidate.
                val commitment = firstBlock.commitmentId?.let { storage.getCommitmentById(it) }
                for (blk in taskBlocks) {
                    val blkStartMs = toEpochMillis(blk.logicalDate, blk.startMin, command.zoneId)
                    val blkEndMs = toEpochMillis(blk.logicalDate, blk.endMin, command.zoneId)
                    val newId = if (taskBlocks.size == 1) {
                        "$taskId:$opTag"
                    } else {
                        "$taskId#chunk${blk.chunkIndex}:$opTag"
                    }
                    val newTitle = if (taskBlocks.size > 1) {
                        "${blk.title}（第 ${blk.chunkIndex}/${blk.totalChunks} 段）"
                    } else {
                        blk.title
                    }
                    val newItem = PlanItemEntity(
                        id = newId,
                        planId = command.planId,
                        domain = blk.domain,
                        title = newTitle,
                        description = "",
                        startAt = blkStartMs,
                        endAt = blkEndMs,
                        priority = commitment?.priority?.coerceIn(1, 5) ?: 3,
                        energy = commitment?.energyDemand ?: "medium",
                        estimatedCost = 0.0,
                        goalIdsJson = commitment?.goalId?.let { gson.toJson(listOf(it)) } ?: "[]",
                        reminderMinutesJson = DEFAULT_REMINDER_JSON,
                        safetyTagsJson = "[]",
                        status = PlanItemStatus.PLANNED,
                        commitmentId = blk.commitmentId,
                        estimatedMinutes = blk.durationMinutes.coerceAtLeast(1),
                        intensityLevel = commitment?.intensityLevel ?: "light",
                        splittable = commitment?.splittable ?: false,
                        minChunkMinutes = commitment?.minChunkMinutes ?: 25,
                        setupCommuteMinutes = 0,
                        recoveryMinutes = 0,
                        isLocked = false,
                        postponeCount = 0,
                        dependsOnJson = "[]",
                        version = 1,
                        updatedAt = nowMs,
                    )
                    storage.upsertPlanItem(newItem)
                    createdItemIds += newId
                    affectedIds += newId
                    outboxEntries += newOutboxEntry(
                        targetType = OutboxTargetType.CALENDAR,
                        planItemId = newId,
                        itemVersion = 1,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    )
                    outboxEntries += newOutboxEntry(
                        targetType = OutboxTargetType.REMINDER,
                        planItemId = newId,
                        itemVersion = 1,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    )
                }
            }
        }

        // 4. Mark dropped / unscheduled previously-planned items as rescheduled + enqueue DELETE Outbox.
        val scheduledTaskIds = blocksByTask.keys
        val droppedCandidateIds = linkedSetOf<String>().apply {
            addAll(command.option.unscheduledTaskIds)
            command.snapshot.previousItems
                .filter { it.status == PlanItemStatus.PLANNED && it.taskId !in scheduledTaskIds }
                .forEach { add(it.taskId) }
        }

        for (droppedId in droppedCandidateIds) {
            if (droppedId in scheduledTaskIds) continue
            val existing = storage.getPlanItemById(droppedId) ?: continue
            if (existing.status != PlanItemStatus.PLANNED || existing.isLocked) continue
            val newVersion = existing.version + 1
            storage.updatePlanItem(
                existing.copy(
                    status = PlanItemStatus.RESCHEDULED,
                    version = newVersion,
                    updatedAt = nowMs,
                ),
            )
            modifiedItems += ReplanItemUndoState(
                itemId = existing.id,
                previousStatus = existing.status,
                previousStartAt = existing.startAt,
                previousEndAt = existing.endAt,
                previousEstimatedMinutes = existing.estimatedMinutes,
                previousPostponeCount = existing.postponeCount,
                previousVersion = existing.version,
                postReplanVersion = newVersion,
            )
            affectedIds += existing.id
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = existing.id,
                itemVersion = newVersion,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            )
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = existing.id,
                itemVersion = newVersion,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            )
        }

        storage.upsertSyncOutboxEntries(outboxEntries)

        val reversePayload = ReplanReversePayload(
            snapshotId = command.snapshot.snapshotId,
            logicalDateIso = command.snapshot.logicalDate.toString(),
            snapshotCreatedAtEpochMs = command.snapshot.createdAtEpochMs,
            snapshotItems = command.snapshot.previousItems.map { snap ->
                ReplanSnapshotRecord(
                    taskId = snap.taskId,
                    startAtEpochMs = snap.startAtEpochMs,
                    endAtEpochMs = snap.endAtEpochMs,
                    status = snap.status,
                    version = snap.version,
                )
            },
            modifiedItems = modifiedItems,
            createdItemIds = createdItemIds,
        )
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.APPLY_REPLAN,
                targetId = command.snapshot.snapshotId,
                expectedVersion = 0,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = gson.toJson(
                    CommandReverseEnvelope(
                        kind = REVERSE_KIND_REPLAN,
                        replan = reversePayload,
                    ),
                ),
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = command.snapshot.snapshotId,
            newVersion = 0,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = affectedIds.toList(),
            message = "已应用局部重排方案（${command.option.label}）",
        )
    }

    private suspend fun handleUndo(command: MutationCommand.UndoAction): CommandResult {
        val nowMs = nowEpochMs()
        val original = storage.getActionReceiptByOperationId(command.targetOperationId)
            ?: return recordFailed(
                command.operationId,
                CommandType.UNDO,
                command.targetOperationId,
                0,
                nowMs,
                "未找到可撤销的历史操作",
            )

        if (original.status != ReceiptStatus.APPLIED || original.reversePayloadJson.isBlank()) {
            return recordFailed(
                command.operationId,
                CommandType.UNDO,
                command.targetOperationId,
                original.expectedVersion,
                nowMs,
                "该操作不支持撤销",
            )
        }

        val alreadyUndone = storage.getActionReceiptsByTargetId(command.targetOperationId)
            .any { it.commandType == CommandType.UNDO && it.status == ReceiptStatus.APPLIED }
        if (alreadyUndone) {
            return recordFailed(
                command.operationId,
                CommandType.UNDO,
                command.targetOperationId,
                original.expectedVersion,
                nowMs,
                "该操作已撤销",
            )
        }

        val envelope = runCatching {
            gson.fromJson(original.reversePayloadJson, CommandReverseEnvelope::class.java)
        }.getOrNull() ?: return recordFailed(
            command.operationId,
            CommandType.UNDO,
            command.targetOperationId,
            original.expectedVersion,
            nowMs,
            "撤销快照解析失败",
        )

        return when (envelope.kind) {
            REVERSE_KIND_SINGLE -> {
                val payload = envelope.singleItem ?: return recordFailed(
                    command.operationId,
                    CommandType.UNDO,
                    command.targetOperationId,
                    original.expectedVersion,
                    nowMs,
                    "缺少单项撤销快照",
                )
                undoSingleItem(command, payload, nowMs)
            }
            REVERSE_KIND_REPLAN -> {
                val payload = envelope.replan ?: return recordFailed(
                    command.operationId,
                    CommandType.UNDO,
                    command.targetOperationId,
                    original.expectedVersion,
                    nowMs,
                    "缺少重排撤销快照",
                )
                undoReplan(command, payload, nowMs)
            }
            else -> recordFailed(
                command.operationId,
                CommandType.UNDO,
                command.targetOperationId,
                original.expectedVersion,
                nowMs,
                "未知的撤销类型：${envelope.kind}",
            )
        }
    }

    private suspend fun undoSingleItem(
        command: MutationCommand.UndoAction,
        payload: SingleItemReversePayload,
        nowMs: Long,
    ): CommandResult {
        val current = storage.getPlanItemById(payload.itemId)
            ?: return recordFailed(
                command.operationId,
                CommandType.UNDO,
                payload.itemId,
                payload.postCommandVersion,
                nowMs,
                "目标计划项已不存在，无法撤销",
            )

        if (current.version != payload.postCommandVersion) {
            return recordStale(
                operationId = command.operationId,
                commandType = CommandType.UNDO,
                targetId = payload.itemId,
                expectedVersion = payload.postCommandVersion,
                actualVersion = current.version,
                nowMs = nowMs,
            )
        }

        if (payload.hadLedgerEntry) {
            storage.markLedgerRevoked(
                targetOperationId = command.targetOperationId,
                revokedByOperationId = command.operationId,
            )
        }

        val restored = current.copy(
            status = payload.previousStatus,
            startAt = payload.previousStartAt,
            endAt = payload.previousEndAt,
            postponeCount = payload.previousPostponeCount,
            estimatedMinutes = payload.previousEstimatedMinutes,
            version = current.version + 1,
            updatedAt = nowMs,
        )
        storage.updatePlanItem(restored)

        val outboxEntries = mutableListOf<SyncOutboxEntity>()
        val isRestoredPlanned = restored.status == PlanItemStatus.PLANNED
        if (payload.calendarTouched) {
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = restored.id,
                itemVersion = restored.version,
                desiredAction = if (isRestoredPlanned) OutboxDesiredAction.UPSERT else OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            )
        }
        outboxEntries += newOutboxEntry(
            targetType = OutboxTargetType.REMINDER,
            planItemId = restored.id,
            itemVersion = restored.version,
            desiredAction = if (isRestoredPlanned) OutboxDesiredAction.UPSERT else OutboxDesiredAction.DELETE,
            nowMs = nowMs,
        )
        storage.upsertSyncOutboxEntries(outboxEntries)

        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.UNDO,
                targetId = command.targetOperationId,
                expectedVersion = payload.postCommandVersion,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = "",
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = restored.id,
            newVersion = restored.version,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = listOf(restored.id),
            message = "已撤销",
        )
    }

    private suspend fun undoReplan(
        command: MutationCommand.UndoAction,
        payload: ReplanReversePayload,
        nowMs: Long,
    ): CommandResult {
        // 1. Verify none of the replan-touched or newly-created items were modified since ApplyReplan.
        for (modified in payload.modifiedItems) {
            val current = storage.getPlanItemById(modified.itemId)
            if (current == null || current.version != modified.postReplanVersion) {
                return recordStale(
                    operationId = command.operationId,
                    commandType = CommandType.UNDO,
                    targetId = modified.itemId,
                    expectedVersion = modified.postReplanVersion,
                    actualVersion = current?.version ?: -1,
                    nowMs = nowMs,
                )
            }
        }
        for (createdId in payload.createdItemIds) {
            val current = storage.getPlanItemById(createdId)
            if (current != null && current.version != 1) {
                return recordStale(
                    operationId = command.operationId,
                    commandType = CommandType.UNDO,
                    targetId = createdId,
                    expectedVersion = 1,
                    actualVersion = current.version,
                    nowMs = nowMs,
                )
            }
        }

        val outboxEntries = mutableListOf<SyncOutboxEntity>()
        val affectedIds = linkedSetOf<String>()

        // 2. Restore every modified item to its PreReplanSnapshot state.
        for (modified in payload.modifiedItems) {
            val current = storage.getPlanItemById(modified.itemId) ?: continue
            val newVersion = current.version + 1
            val restored = current.copy(
                status = modified.previousStatus,
                startAt = modified.previousStartAt,
                endAt = modified.previousEndAt,
                estimatedMinutes = modified.previousEstimatedMinutes,
                postponeCount = modified.previousPostponeCount,
                version = newVersion,
                updatedAt = nowMs,
            )
            storage.updatePlanItem(restored)
            affectedIds += restored.id
            val desired = if (restored.status == PlanItemStatus.PLANNED) {
                OutboxDesiredAction.UPSERT
            } else {
                OutboxDesiredAction.DELETE
            }
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = restored.id,
                itemVersion = newVersion,
                desiredAction = desired,
                nowMs = nowMs,
            )
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = restored.id,
                itemVersion = newVersion,
                desiredAction = desired,
                nowMs = nowMs,
            )
        }

        // 3. Soft-delete newly created split/instantiated chunks so FK-bound Outbox DELETE rows survive
        //    until SyncOutboxReconciler cleans external calendar events and exact alarms.
        for (createdId in payload.createdItemIds) {
            val current = storage.getPlanItemById(createdId) ?: continue
            val newVersion = current.version + 1
            storage.updatePlanItem(
                current.copy(
                    status = PlanItemStatus.DELETED,
                    version = newVersion,
                    updatedAt = nowMs,
                ),
            )
            affectedIds += createdId
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.CALENDAR,
                planItemId = createdId,
                itemVersion = newVersion,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            )
            outboxEntries += newOutboxEntry(
                targetType = OutboxTargetType.REMINDER,
                planItemId = createdId,
                itemVersion = newVersion,
                desiredAction = OutboxDesiredAction.DELETE,
                nowMs = nowMs,
            )
        }

        storage.upsertSyncOutboxEntries(outboxEntries)
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = command.operationId,
                commandType = CommandType.UNDO,
                targetId = command.targetOperationId,
                expectedVersion = 0,
                status = ReceiptStatus.APPLIED,
                reversePayloadJson = "",
                createdAt = nowMs,
            ),
        )

        return CommandResult.Applied(
            operationId = command.operationId,
            targetId = payload.snapshotId,
            newVersion = 0,
            createdOutboxCount = outboxEntries.size,
            affectedItemIds = affectedIds.toList(),
            message = "已撤回本次重排，恢复原日程",
        )
    }

    private suspend fun ensureParentPlanExists(
        planId: String,
        logicalDate: LocalDate,
        zoneId: ZoneId,
        nowMs: Long,
    ) {
        if (storage.getPlanById(planId) != null) return
        val periodStart = logicalDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val periodEnd = logicalDate.plusDays(7).atStartOfDay(zoneId).toInstant().toEpochMilli()
        storage.upsertPlan(
            PlanEntity(
                id = planId,
                title = "本地动态日程",
                periodStart = periodStart,
                periodEnd = periodEnd,
                status = "confirmed",
                riskLevel = "normal",
                riskMessage = "",
                summary = "由本地 RH-CLPS 规划与局部重排引擎维护",
                rationaleJson = "[]",
                reviewQuestionsJson = "[]",
                createdAt = nowMs,
            ),
        )
    }

    private suspend fun resolveOriginalCommitmentWeek(
        item: PlanItemEntity,
        commitment: CommitmentEntity?,
        zone: ZoneId,
    ): String {
        val commitmentWeek = commitment?.periodKey?.takeIf { CommitmentLedgerEngine.isIsoWeekKey(it) }
        if (commitmentWeek != null) return commitmentWeek

        val priorLedger = storage.getCompletionLedgerByPlanItemId(item.id)
            .filter { it.revokedByOperationId == null && CommitmentLedgerEngine.isIsoWeekKey(it.originalCommitmentWeek) }
            .minByOrNull { it.createdAt }
        if (priorLedger != null) return priorLedger.originalCommitmentWeek

        val scheduledDate = Instant.ofEpochMilli(item.startAt).atZone(zone).toLocalDate()
        return CommitmentLedgerEngine.weekKeyOf(scheduledDate)
    }

    private fun resolveActualMinutes(item: PlanItemEntity, overrideMinutes: Int?): Int {
        if (overrideMinutes != null && overrideMinutes > 0) return overrideMinutes
        if (item.estimatedMinutes > 0) return item.estimatedMinutes
        val spanMinutes = ((item.endAt - item.startAt) / 60_000L).toInt()
        return if (spanMinutes > 0) spanMinutes else DEFAULT_FALLBACK_MINUTES
    }

    private suspend fun recordStale(
        operationId: String,
        commandType: String,
        targetId: String,
        expectedVersion: Int,
        actualVersion: Int,
        nowMs: Long,
    ): CommandResult.RejectedStale {
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = operationId,
                commandType = commandType,
                targetId = targetId,
                expectedVersion = expectedVersion,
                status = ReceiptStatus.REJECTED_STALE,
                reversePayloadJson = "",
                createdAt = nowMs,
            ),
        )
        return CommandResult.RejectedStale(
            operationId = operationId,
            targetId = targetId,
            expectedVersion = expectedVersion,
            actualVersion = actualVersion,
        )
    }

    private suspend fun recordFailed(
        operationId: String,
        commandType: String,
        targetId: String,
        expectedVersion: Int,
        nowMs: Long,
        message: String,
    ): CommandResult.Failed {
        storage.insertActionReceipt(
            ActionReceiptEntity(
                operationId = operationId,
                commandType = commandType,
                targetId = targetId,
                expectedVersion = expectedVersion,
                status = ReceiptStatus.FAILED,
                reversePayloadJson = "",
                createdAt = nowMs,
            ),
        )
        return CommandResult.Failed(operationId = operationId, message = message)
    }

    private fun toEpochMillis(date: LocalDate, minuteOfDay: Int, zoneId: ZoneId): Long {
        val clamped = minuteOfDay.coerceIn(0, MINUTES_PER_DAY)
        val zdt = if (clamped == MINUTES_PER_DAY) {
            date.plusDays(1).atStartOfDay(zoneId)
        } else {
            date.atTime(clamped / 60, clamped % 60).atZone(zoneId)
        }
        return zdt.toInstant().toEpochMilli()
    }

    companion object {
        private const val REVERSE_KIND_SINGLE: String = "SINGLE_ITEM"
        private const val REVERSE_KIND_REPLAN: String = "REPLAN"
        private const val DEFAULT_MIN_SESSION_MINUTES: Int = 15
        private const val DEFAULT_FALLBACK_MINUTES: Int = 30
        private const val DEFAULT_REMINDER_JSON: String = "[15]"

        fun newOutboxEntry(
            targetType: String,
            planItemId: String,
            itemVersion: Int,
            desiredAction: String,
            nowMs: Long,
            syncStatus: String = OutboxSyncStatus.PENDING,
        ): SyncOutboxEntity = SyncOutboxEntity(
            outboxId = "$targetType:$planItemId:v$itemVersion:$desiredAction",
            targetType = targetType,
            planItemId = planItemId,
            itemVersion = itemVersion,
            desiredAction = desiredAction,
            syncStatus = syncStatus,
            retryCount = 0,
            lastError = "",
            updatedAt = nowMs,
        )
    }
}
