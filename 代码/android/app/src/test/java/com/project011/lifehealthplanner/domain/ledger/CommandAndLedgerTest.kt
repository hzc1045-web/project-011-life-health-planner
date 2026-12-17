package com.project011.lifehealthplanner.domain.ledger

import com.project011.lifehealthplanner.calendar.CalendarEventPolicy
import com.project011.lifehealthplanner.calendar.CalendarEventStore
import com.project011.lifehealthplanner.calendar.CalendarEventWriteRequest
import com.project011.lifehealthplanner.calendar.CalendarManager
import com.project011.lifehealthplanner.calendar.RawCalendarInstance
import com.project011.lifehealthplanner.data.command.CommandResult
import com.project011.lifehealthplanner.data.command.CommandStorageGateway
import com.project011.lifehealthplanner.data.command.DeferralReason
import com.project011.lifehealthplanner.data.command.MutationCommand
import com.project011.lifehealthplanner.data.command.MutationCommandExecutor
import com.project011.lifehealthplanner.data.command.OutboxDesiredAction
import com.project011.lifehealthplanner.data.command.OutboxSyncStatus
import com.project011.lifehealthplanner.data.command.OutboxTargetType
import com.project011.lifehealthplanner.data.command.PlanItemStatus
import com.project011.lifehealthplanner.data.command.ReceiptStatus
import com.project011.lifehealthplanner.data.local.ActionReceiptEntity
import com.project011.lifehealthplanner.data.local.CalendarLinkEntity
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.data.sync.CalendarManagerSyncPort
import com.project011.lifehealthplanner.data.sync.ExactReminderSyncPort
import com.project011.lifehealthplanner.data.sync.OutboxStoragePort
import com.project011.lifehealthplanner.data.sync.SyncOutboxReconciler
import com.project011.lifehealthplanner.domain.planner.HorizonWindows
import com.project011.lifehealthplanner.domain.planner.LexicographicScore
import com.project011.lifehealthplanner.domain.planner.PlanExplanation
import com.project011.lifehealthplanner.domain.planner.PlanOption
import com.project011.lifehealthplanner.domain.planner.PreReplanSnapshot
import com.project011.lifehealthplanner.domain.planner.ScheduledBlock
import com.project011.lifehealthplanner.domain.planner.SnapshotItem
import com.project011.lifehealthplanner.domain.planner.SolveStatus
import com.project011.lifehealthplanner.domain.planner.TimeWindow
import com.project011.lifehealthplanner.domain.planner.WeekCapacityAnalyzer
import com.project011.lifehealthplanner.notifications.AlarmGateway
import com.project011.lifehealthplanner.notifications.ExactReminderScheduler
import com.project011.lifehealthplanner.notifications.InMemoryAlarmRegistry
import com.project011.lifehealthplanner.notifications.ScheduledAlarmRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class CommandAndLedgerTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    // region T4: Cross-week postpone, concurrent idempotent completion, dual metrics & Undo
    @Test
    fun t4_crossWeekPostpone_concurrentIdempotentComplete_dualMetrics_andUndo() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        var clockMs = epochMs(LocalDate.of(2026, 12, 13), 18, 0) // 2026-W50 Sunday
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { clockMs },
            zoneId = { shanghai },
        )

        val w50Commitment = sampleCommitment(
            id = "c-w50-study",
            periodKey = "2026-W50",
            targetAmount = 300,
            unit = CommitmentUnit.MINUTES,
            title = "深度学习",
        )
        val w51Commitment = sampleCommitment(
            id = "c-w51-study",
            periodKey = "2026-W51",
            targetAmount = 300,
            unit = CommitmentUnit.MINUTES,
            title = "深度学习",
        )
        store.commitments[w50Commitment.id] = w50Commitment
        store.commitments[w51Commitment.id] = w51Commitment

        // Prior on-time work in W50: 265 minutes already logged.
        store.ledger["op-w50-prior"] = CompletionLedgerEntity(
            operationId = "op-w50-prior",
            planItemId = "item-w50-prior",
            commitmentId = w50Commitment.id,
            actionType = LedgerActionType.COMPLETE,
            actualMinutes = 265,
            isEstimated = false,
            countsAsSession = true,
            effectiveDate = "2026-12-10",
            effectiveWeek = "2026-W50",
            originalCommitmentWeek = "2026-W50",
            difficulty = null,
            energy = null,
            createdAt = epochMs(LocalDate.of(2026, 12, 10), 20, 0),
        )

        val sundayDate = LocalDate.of(2026, 12, 13) // 2026-W50 Sunday
        val mondayDate = LocalDate.of(2026, 12, 14) // 2026-W51 Monday
        assertEquals("2026-W50", CommitmentLedgerEngine.weekKeyOf(sundayDate))
        assertEquals("2026-W51", CommitmentLedgerEngine.weekKeyOf(mondayDate))

        val sundayItem = samplePlanItem(
            id = "item-w50-sun",
            commitmentId = w50Commitment.id,
            title = "周日深度学习冲刺",
            startAt = epochMs(sundayDate, 20, 0),
            endAt = epochMs(sundayDate, 20, 35),
            estimatedMinutes = 35,
            version = 1,
        )
        store.planItems[sundayItem.id] = sundayItem

        // 1. Postpone Sunday task to W51 Monday 09:00-09:35.
        val postponeResult = executor.execute(
            MutationCommand.PostponePlanItem(
                operationId = "op-postpone-sun-to-mon",
                itemId = sundayItem.id,
                expectedVersion = 1,
                newStartAtEpochMs = epochMs(mondayDate, 9, 0),
                newEndAtEpochMs = epochMs(mondayDate, 9, 35),
                effectiveDate = sundayDate,
            ),
        )
        assertTrue(postponeResult is CommandResult.Applied)
        assertEquals(2, store.planItems[sundayItem.id]!!.version)
        assertEquals(1, store.planItems[sundayItem.id]!!.postponeCount)

        // 2. On W51 Monday, two coroutines concurrently fire CompletePlanItem with the SAME operationId.
        clockMs = epochMs(mondayDate, 9, 40)
        val sharedOpId = "op-t4-concurrent-complete"
        val startGate = CompletableDeferred<Unit>()
        val results = listOf(
            async(Dispatchers.Default) {
                startGate.await()
                executor.execute(
                    MutationCommand.CompletePlanItem(
                        operationId = sharedOpId,
                        itemId = sundayItem.id,
                        expectedVersion = 2,
                        actualMinutes = 35,
                        effectiveDate = mondayDate,
                    ),
                )
            },
            async(Dispatchers.Default) {
                startGate.await()
                executor.execute(
                    MutationCommand.CompletePlanItem(
                        operationId = sharedOpId,
                        itemId = sundayItem.id,
                        expectedVersion = 2,
                        actualMinutes = 35,
                        effectiveDate = mondayDate,
                    ),
                )
            },
        )
        startGate.complete(Unit)
        val outcomes = results.awaitAll()

        assertEquals(1, outcomes.count { it is CommandResult.Applied })
        assertEquals(1, outcomes.count { it is CommandResult.AlreadyApplied })

        val completeEntries = store.ledger.values.filter {
            it.planItemId == sundayItem.id && it.actionType == LedgerActionType.COMPLETE
        }
        assertEquals(1, completeEntries.size)
        val entry = completeEntries.single()
        assertEquals("2026-W51", entry.effectiveWeek)
        assertEquals("2026-W50", entry.originalCommitmentWeek)
        assertNull(entry.difficulty)
        assertNull(entry.energy)

        // 3. Verify dual-metric progress isolation across W50 and W51.
        val w50Summary = CommitmentLedgerEngine.computeWeekSummary(
            commitments = listOf(w50Commitment, w51Commitment),
            ledger = store.ledger.values.toList(),
            targetWeekKey = "2026-W50",
        )
        val w51Summary = CommitmentLedgerEngine.computeWeekSummary(
            commitments = listOf(w50Commitment, w51Commitment),
            ledger = store.ledger.values.toList(),
            targetWeekKey = "2026-W51",
        )

        val w50Prog = w50Summary.progressByCommitmentId[w50Commitment.id]!!
        assertEquals(265, w50Prog.onTimeAmount)
        assertEquals(35, w50Prog.remainingOnTimeAmount)
        assertEquals(300, w50Prog.retroactiveAmount)
        assertEquals(0, w50Prog.remainingRetroactiveAmount)

        val w51Prog = w51Summary.progressByCommitmentId[w51Commitment.id]!!
        assertEquals(0, w51Prog.onTimeAmount)
        assertEquals(0, w51Prog.retroactiveAmount)
        assertEquals(300, w51Prog.remainingOnTimeAmount)
        // Carryover into W51 is tracked separately without polluting W51's own quota.
        assertEquals(35, w51Summary.carryoverFromPriorWeeks.totalMinutes)
        assertEquals(1, w51Summary.carryoverFromPriorWeeks.entryCount)

        // 4. Undo the completion -> W50 retroactive returns to 265 and item returns to planned.
        val undoResult = executor.execute(
            MutationCommand.UndoAction(
                operationId = "op-undo-t4",
                targetOperationId = sharedOpId,
            ),
        )
        assertTrue(undoResult is CommandResult.Applied)
        assertEquals("op-undo-t4", store.ledger[sharedOpId]!!.revokedByOperationId)
        assertEquals(PlanItemStatus.PLANNED, store.planItems[sundayItem.id]!!.status)

        val afterUndoProgress = CommitmentLedgerEngine.computeProgress(
            commitments = listOf(w50Commitment, w51Commitment),
            ledger = store.ledger.values.toList(),
            targetWeekKey = "2026-W51",
        )
        assertEquals(265, afterUndoProgress[w50Commitment.id]!!.onTimeAmount)
        assertEquals(265, afterUndoProgress[w50Commitment.id]!!.retroactiveAmount)
        assertEquals(0, afterUndoProgress[w51Commitment.id]!!.onTimeAmount)
        assertEquals(
            0,
            CommitmentLedgerEngine.computeCarryoverFromPriorWeeks(
                store.ledger.values.toList(),
                "2026-W51",
            ).totalMinutes,
        )
    }

    @Test
    fun t4_zeroBaselineRetroactiveUndoReturnsToZero() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        val mondayDate = LocalDate.of(2026, 12, 14) // W51
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { epochMs(mondayDate, 10, 0) },
            zoneId = { shanghai },
        )
        val w50Only = sampleCommitment(
            id = "c-w50-clean",
            periodKey = "2026-W50",
            targetAmount = 60,
            unit = CommitmentUnit.MINUTES,
            title = "周报撰写",
        )
        store.commitments[w50Only.id] = w50Only
        val item = samplePlanItem(
            id = "item-clean",
            commitmentId = w50Only.id,
            title = "补写周报",
            startAt = epochMs(mondayDate, 9, 0),
            endAt = epochMs(mondayDate, 10, 0),
            estimatedMinutes = 60,
        )
        store.planItems[item.id] = item

        val completeRes = executor.execute(
            MutationCommand.CompletePlanItem(
                operationId = "op-clean-done",
                itemId = item.id,
                expectedVersion = 1,
                effectiveDate = mondayDate,
            ),
        )
        assertTrue(completeRes is CommandResult.Applied)

        val beforeUndo = CommitmentLedgerEngine.computeProgress(
            listOf(w50Only),
            store.ledger.values.toList(),
            "2026-W51",
        )[w50Only.id]!!
        assertEquals(0, beforeUndo.onTimeAmount)
        assertEquals(60, beforeUndo.retroactiveAmount)

        val undoRes = executor.execute(
            MutationCommand.UndoAction(
                operationId = "op-clean-undo",
                targetOperationId = "op-clean-done",
            ),
        )
        assertTrue(undoRes is CommandResult.Applied)

        val afterUndo = CommitmentLedgerEngine.computeProgress(
            listOf(w50Only),
            store.ledger.values.toList(),
            "2026-W51",
        )[w50Only.id]!!
        assertEquals(0, afterUndo.onTimeAmount)
        assertEquals(0, afterUndo.retroactiveAmount)
    }
    // endregion

    // region T7: 10 consecutive one-tap completions keep difficulty & energy strictly NULL
    @Test
    fun t7_tenConsecutiveOneTapCompletions_keepDifficultyAndEnergyStrictlyNull() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        val today = LocalDate.of(2026, 12, 16)
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { epochMs(today, 12, 0) },
            zoneId = { shanghai },
        )

        repeat(10) { idx ->
            val item = samplePlanItem(
                id = "t7-item-$idx",
                commitmentId = null,
                title = "一键任务 $idx",
                startAt = epochMs(today, 8 + (idx % 10), 0),
                endAt = epochMs(today, 8 + (idx % 10), 30),
                estimatedMinutes = 30,
                version = 1,
            )
            store.planItems[item.id] = item
            val result = executor.execute(
                MutationCommand.CompletePlanItem(
                    operationId = "t7-op-$idx",
                    itemId = item.id,
                    expectedVersion = 1,
                ),
            )
            assertTrue(result is CommandResult.Applied)
        }

        val entries = (0 until 10).map { store.ledger["t7-op-$it"]!! }
        assertEquals(10, entries.size)
        assertTrue("Every one-tap completion must keep difficulty == null", entries.all { it.difficulty == null })
        assertTrue("Every one-tap completion must keep energy == null", entries.all { it.energy == null })

        // Verify PartialPlanItem also keeps nullable difficulty/energy and does NOT coerce 0 to 1.
        val partialItem = samplePlanItem(
            id = "t7-partial",
            commitmentId = null,
            title = "部分完成任务",
            startAt = epochMs(today, 15, 0),
            endAt = epochMs(today, 16, 0),
            estimatedMinutes = 60,
        )
        store.planItems[partialItem.id] = partialItem
        val partialRes = executor.execute(
            MutationCommand.PartialPlanItem(
                operationId = "t7-op-partial",
                itemId = partialItem.id,
                expectedVersion = 1,
                actualMinutes = 25,
                difficulty = 0,
                energy = 0,
            ),
        )
        assertTrue(partialRes is CommandResult.Applied)
        val partialLedger = store.ledger["t7-op-partial"]!!
        assertNull(partialLedger.difficulty)
        assertNull(partialLedger.energy)
        assertEquals(25, partialLedger.actualMinutes)
    }
    // endregion

    // region X4: Skip/Delete Outbox reconciliation, permission recovery, error retry & mutual exclusion
    @Test
    fun x4_skipAndDelete_outboxReconcilerCleansCalendarAndReminders_andRecoversFromErrors() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        val futureDay = LocalDate.of(2026, 12, 20)
        var nowMs = epochMs(futureDay, 8, 0)

        val fakeCalendarStore = FakeCalendarEventStore()
        val calendarManager = CalendarManager(fakeCalendarStore) { shanghai }
        val fakeAlarmGateway = FakeAlarmGateway(canSchedule = true)
        val alarmRegistry = InMemoryAlarmRegistry()
        val scheduler = ExactReminderScheduler(
            alarmGateway = fakeAlarmGateway,
            registry = alarmRegistry,
            nowEpochMs = { nowMs },
        )
        var preferCalendarFallback = false

        val reconciler = SyncOutboxReconciler(
            storage = store,
            calendar = CalendarManagerSyncPort(calendarManager),
            reminder = ExactReminderSyncPort(
                scheduler = scheduler,
                calendarFallbackPreferredProvider = { preferCalendarFallback },
            ),
            nowEpochMs = { nowMs },
        )
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { nowMs },
            zoneId = { shanghai },
        )

        val item1 = samplePlanItem(
            id = "x4-skip-item",
            commitmentId = null,
            title = "深度写作",
            startAt = epochMs(futureDay, 10, 0),
            endAt = epochMs(futureDay, 11, 0),
            estimatedMinutes = 60,
            reminderMinutesJson = "[15]",
        )
        val item2 = samplePlanItem(
            id = "x4-delete-item",
            commitmentId = null,
            title = "整理周计划",
            startAt = epochMs(futureDay, 14, 0),
            endAt = epochMs(futureDay, 15, 0),
            estimatedMinutes = 60,
            reminderMinutesJson = "[15]",
        )
        store.planItems[item1.id] = item1
        store.planItems[item2.id] = item2

        // Initial UPSERT sync into dedicated calendar (HAS_ALARM = 0) & AlarmManager.
        store.upsertSyncOutboxEntries(
            listOf(
                MutationCommandExecutor.newOutboxEntry(OutboxTargetType.CALENDAR, item1.id, 1, OutboxDesiredAction.UPSERT, nowMs),
                MutationCommandExecutor.newOutboxEntry(OutboxTargetType.REMINDER, item1.id, 1, OutboxDesiredAction.UPSERT, nowMs),
                MutationCommandExecutor.newOutboxEntry(OutboxTargetType.CALENDAR, item2.id, 1, OutboxDesiredAction.UPSERT, nowMs),
                MutationCommandExecutor.newOutboxEntry(OutboxTargetType.REMINDER, item2.id, 1, OutboxDesiredAction.UPSERT, nowMs),
            ),
        )
        val initialSummary = reconciler.reconcilePending()
        assertEquals(4, initialSummary.syncedCount)
        assertEquals(0, initialSummary.failedCount)
        assertEquals(0, initialSummary.needsPermissionCount)
        assertEquals(2, fakeCalendarStore.events.size)
        assertTrue(fakeCalendarStore.events.values.all { !it.hasAlarm && it.alarmMinutes == null })
        assertEquals(2, store.calendarLinks.size)
        assertEquals(2, fakeAlarmGateway.activeAlarms.size)

        // 1. Skip item1 -> transaction writes CALENDAR DELETE & REMINDER DELETE -> reconciler removes event & alarm.
        val skipRes = executor.execute(
            MutationCommand.SkipPlanItem(
                operationId = "op-x4-skip",
                itemId = item1.id,
                expectedVersion = 1,
            ),
        )
        assertTrue(skipRes is CommandResult.Applied)
        val skipOutbox = store.outbox.values.filter { it.planItemId == item1.id && it.itemVersion == 2 }
        assertEquals(setOf(OutboxTargetType.CALENDAR, OutboxTargetType.REMINDER), skipOutbox.map { it.targetType }.toSet())
        assertTrue(skipOutbox.all { it.desiredAction == OutboxDesiredAction.DELETE })

        val skipReconcile = reconciler.reconcilePending()
        assertEquals(2, skipReconcile.syncedCount)
        assertNull(store.calendarLinks[item1.id])
        assertNull(fakeCalendarStore.findEventIdByCustomAppUri(fakeCalendarStore.appCalendarId, CalendarEventPolicy.customAppUri(item1.id)))
        assertEquals(1, fakeCalendarStore.events.size)
        assertEquals(1, fakeAlarmGateway.activeAlarms.size)
        assertTrue(store.outbox.values.filter { it.planItemId == item1.id }.all { it.syncStatus == OutboxSyncStatus.SYNCED })

        // 2. Delete item2 -> reconciler removes remaining event & alarm.
        val delRes = executor.execute(
            MutationCommand.DeletePlanItem(
                operationId = "op-x4-delete",
                itemId = item2.id,
                expectedVersion = 1,
            ),
        )
        assertTrue(delRes is CommandResult.Applied)
        val delReconcile = reconciler.reconcilePending()
        assertEquals(2, delReconcile.syncedCount)
        assertTrue(fakeCalendarStore.events.isEmpty())
        assertTrue(store.calendarLinks.isEmpty())
        assertTrue(fakeAlarmGateway.activeAlarms.isEmpty())

        // 3. Permission missing -> NEEDS_PERMISSION; exception -> FAILED with retryCount++; then retry -> SYNCED.
        val item3 = samplePlanItem(
            id = "x4-retry-item",
            commitmentId = null,
            title = "英语阅读",
            startAt = epochMs(futureDay, 16, 0),
            endAt = epochMs(futureDay, 16, 45),
            estimatedMinutes = 45,
            reminderMinutesJson = "[15]",
        )
        store.planItems[item3.id] = item3
        val retryOutboxId = MutationCommandExecutor.newOutboxEntry(
            OutboxTargetType.CALENDAR,
            item3.id,
            1,
            OutboxDesiredAction.UPSERT,
            nowMs,
        )
        store.upsertSyncOutboxEntries(listOf(retryOutboxId))

        fakeCalendarStore.writePermission = false
        val noPermSummary = reconciler.reconcilePending()
        assertEquals(1, noPermSummary.needsPermissionCount)
        assertEquals(OutboxSyncStatus.NEEDS_PERMISSION, store.outbox[retryOutboxId.outboxId]!!.syncStatus)

        fakeCalendarStore.writePermission = true
        fakeCalendarStore.throwOnNextWrite = RuntimeException("CalendarProvider IPC timeout")
        val failSummary = reconciler.reconcilePending()
        assertEquals(1, failSummary.failedCount)
        assertEquals(OutboxSyncStatus.FAILED, store.outbox[retryOutboxId.outboxId]!!.syncStatus)
        assertEquals(1, store.outbox[retryOutboxId.outboxId]!!.retryCount)
        assertTrue(store.outbox[retryOutboxId.outboxId]!!.lastError.contains("IPC timeout"))

        val recoveredSummary = reconciler.reconcilePending()
        assertEquals(1, recoveredSummary.syncedCount)
        assertEquals(0, recoveredSummary.failedCount)
        assertEquals(OutboxSyncStatus.SYNCED, store.outbox[retryOutboxId.outboxId]!!.syncStatus)
        assertNotNull(store.calendarLinks[item3.id])

        // 4. OriginOS mutual exclusion: exact alarm revoked -> NEEDS_PERMISSION; switch to calendar fallback -> zero double-ring.
        fakeAlarmGateway.canSchedule = false
        val remOutbox = MutationCommandExecutor.newOutboxEntry(
            OutboxTargetType.REMINDER,
            item3.id,
            2,
            OutboxDesiredAction.UPSERT,
            nowMs + 1_000L,
        )
        store.upsertSyncOutboxEntries(listOf(remOutbox))
        val exactDeniedSummary = reconciler.reconcilePending()
        assertEquals(1, exactDeniedSummary.needsPermissionCount)
        assertEquals(OutboxSyncStatus.NEEDS_PERMISSION, store.outbox[remOutbox.outboxId]!!.syncStatus)

        preferCalendarFallback = true
        val calFallbackOutbox = MutationCommandExecutor.newOutboxEntry(
            OutboxTargetType.CALENDAR,
            item3.id,
            2,
            OutboxDesiredAction.UPSERT,
            nowMs + 2_000L,
        )
        store.upsertSyncOutboxEntries(listOf(calFallbackOutbox))
        val fallbackSummary = reconciler.reconcilePending()
        assertEquals(2, fallbackSummary.syncedCount)
        assertEquals(0, fallbackSummary.needsPermissionCount)
        assertTrue("Local AlarmManager must be empty in calendar-fallback mode", fakeAlarmGateway.activeAlarms.isEmpty())
        val syncedEvent = fakeCalendarStore.events.values.single()
        assertTrue("Dedicated calendar event should enable native alarm in fallback mode", syncedEvent.hasAlarm)
        assertEquals(15, syncedEvent.alarmMinutes)
    }
    // endregion

    // region Optimistic Lock & ApplyReplan / UndoAction
    @Test
    fun optimisticLock_staleExpectedVersion_rejectedAndRecorded_andUndoBlocksOverwrite() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        val today = LocalDate.of(2026, 12, 16)
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { epochMs(today, 11, 0) },
            zoneId = { shanghai },
        )
        val item = samplePlanItem(
            id = "lock-item",
            commitmentId = null,
            title = "核心编码",
            startAt = epochMs(today, 9, 0),
            endAt = epochMs(today, 10, 0),
            estimatedMinutes = 60,
            version = 2,
        )
        store.planItems[item.id] = item

        // Stale version rejected with REJECTED_STALE receipt and zero side effects.
        val staleRes = executor.execute(
            MutationCommand.CompletePlanItem(
                operationId = "op-stale-1",
                itemId = item.id,
                expectedVersion = 1,
            ),
        )
        assertTrue(staleRes is CommandResult.RejectedStale)
        val rejected = staleRes as CommandResult.RejectedStale
        assertEquals(1, rejected.expectedVersion)
        assertEquals(2, rejected.actualVersion)
        assertEquals(ReceiptStatus.REJECTED_STALE, store.receipts["op-stale-1"]!!.status)
        assertEquals(PlanItemStatus.PLANNED, store.planItems[item.id]!!.status)
        assertTrue(store.ledger.isEmpty())

        // Valid version succeeds (v2 -> v3).
        val okRes = executor.execute(
            MutationCommand.CompletePlanItem(
                operationId = "op-valid-2",
                itemId = item.id,
                expectedVersion = 2,
            ),
        )
        assertTrue(okRes is CommandResult.Applied)
        assertEquals(3, store.planItems[item.id]!!.version)

        // Simulate subsequent user edit (v3 -> v4), then attempt to Undo op-valid-2 -> must reject stale!
        store.planItems[item.id] = store.planItems[item.id]!!.copy(title = "用户新改标题", version = 4)
        val undoStale = executor.execute(
            MutationCommand.UndoAction(
                operationId = "op-undo-stale",
                targetOperationId = "op-valid-2",
            ),
        )
        assertTrue(undoStale is CommandResult.RejectedStale)
        assertEquals(ReceiptStatus.REJECTED_STALE, store.receipts["op-undo-stale"]!!.status)
        assertNull(store.ledger["op-valid-2"]!!.revokedByOperationId)
        assertEquals("用户新改标题", store.planItems[item.id]!!.title)
    }

    @Test
    fun applyReplan_updatesMovedSplitsAndDrops_andUndoRestoresExactPreReplanSnapshot() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        val today = LocalDate.of(2026, 12, 16)
        val nowMs = epochMs(today, 13, 0)
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { nowMs },
            zoneId = { shanghai },
        )

        val itemA = samplePlanItem(
            id = "item-a-morning",
            commitmentId = null,
            title = "上午复盘",
            startAt = epochMs(today, 9, 0),
            endAt = epochMs(today, 10, 0),
            estimatedMinutes = 60,
            version = 1,
        )
        val itemB = samplePlanItem(
            id = "item-b-split",
            commitmentId = "c-study",
            title = "架构阅读",
            startAt = epochMs(today, 14, 0),
            endAt = epochMs(today, 15, 0),
            estimatedMinutes = 60,
            splittable = true,
            version = 1,
        )
        val itemC = samplePlanItem(
            id = "item-c-drop",
            commitmentId = null,
            title = "低优先整理",
            startAt = epochMs(today, 15, 0),
            endAt = epochMs(today, 15, 45),
            estimatedMinutes = 45,
            version = 1,
        )
        store.planItems[itemA.id] = itemA
        store.planItems[itemB.id] = itemB
        store.planItems[itemC.id] = itemC

        val snapshot = PreReplanSnapshot(
            snapshotId = "snap-2026-12-16-1",
            createdAtEpochMs = nowMs,
            logicalDate = today,
            previousItems = listOf(
                SnapshotItem(itemA.id, itemA.startAt, itemA.endAt, itemA.status, itemA.version),
                SnapshotItem(itemB.id, itemB.startAt, itemB.endAt, itemB.status, itemB.version),
                SnapshotItem(itemC.id, itemC.startAt, itemC.endAt, itemC.status, itemC.version),
            ),
        )
        val option = PlanOption(
            id = "opt-split",
            label = "拆分保底方案",
            strategyTag = "balanced_optimal",
            status = SolveStatus.OPTIMAL_PARTIAL,
            blocks = listOf(
                ScheduledBlock(itemA.id, null, itemA.title, itemA.domain, "d0_540_600", today, 9 * 60, 10 * 60),
                ScheduledBlock(itemB.id, "c-study", itemB.title, itemB.domain, "d0_810_840", today, 13 * 60 + 30, 14 * 60, chunkIndex = 1, totalChunks = 2),
                ScheduledBlock(itemB.id, "c-study", itemB.title, itemB.domain, "d0_990_1020", today, 16 * 60 + 30, 17 * 60, chunkIndex = 2, totalChunks = 2),
            ),
            unscheduledTaskIds = listOf(itemC.id),
            objectiveScore = LexicographicScore(10.0, -3.0, 0.5),
            diffs = emptyList(),
            explanation = PlanExplanation(
                summary = "拆分为两段",
                placementReasons = emptyList(),
                sacrificedPreferences = emptyList(),
                reservedSlackMinutes = 60,
                reservedSlackRatio = 0.25,
                postponeReflections = emptyList(),
                shortfallSummaries = emptyList(),
            ),
            exploredNodes = 8,
            elapsedMs = 2L,
        )

        val applyRes = executor.execute(
            MutationCommand.ApplyReplan(
                operationId = "op-replan-1",
                planId = "plan-main",
                logicalDate = today,
                option = option,
                snapshot = snapshot,
                zoneId = shanghai,
            ),
        )
        assertTrue(applyRes is CommandResult.Applied)

        // A was unchanged -> zero version churn.
        assertEquals(1, store.planItems[itemA.id]!!.version)
        // B updated to chunk 1 (13:30-14:00, 30m) + chunk 2 created (16:30-17:00, 30m).
        val updatedB = store.planItems[itemB.id]!!
        assertEquals(2, updatedB.version)
        assertEquals(epochMs(today, 13, 30), updatedB.startAt)
        assertEquals(epochMs(today, 14, 0), updatedB.endAt)
        assertEquals(30, updatedB.estimatedMinutes)

        val createdChunks = store.planItems.values.filter { it.id.startsWith("${itemB.id}#chunk2") }
        assertEquals(1, createdChunks.size)
        val chunk2 = createdChunks.single()
        assertEquals(epochMs(today, 16, 30), chunk2.startAt)
        assertEquals(epochMs(today, 17, 0), chunk2.endAt)
        assertEquals(PlanItemStatus.PLANNED, chunk2.status)

        // C marked rescheduled + DELETE outbox created.
        val updatedC = store.planItems[itemC.id]!!
        assertEquals(PlanItemStatus.RESCHEDULED, updatedC.status)
        assertEquals(2, updatedC.version)
        assertTrue(
            store.outbox.values.any {
                it.planItemId == itemC.id && it.targetType == OutboxTargetType.CALENDAR && it.desiredAction == OutboxDesiredAction.DELETE
            },
        )

        // 1-click Undo of entire ApplyReplan restores B, C and soft-deletes chunk2 with DELETE outbox.
        val undoRes = executor.execute(
            MutationCommand.UndoAction(
                operationId = "op-undo-replan-1",
                targetOperationId = "op-replan-1",
            ),
        )
        assertTrue(undoRes is CommandResult.Applied)

        val restoredB = store.planItems[itemB.id]!!
        assertEquals(itemB.startAt, restoredB.startAt)
        assertEquals(itemB.endAt, restoredB.endAt)
        assertEquals(60, restoredB.estimatedMinutes)
        assertEquals(PlanItemStatus.PLANNED, restoredB.status)
        assertEquals(3, restoredB.version)

        val restoredC = store.planItems[itemC.id]!!
        assertEquals(PlanItemStatus.PLANNED, restoredC.status)
        assertEquals(itemC.startAt, restoredC.startAt)
        assertEquals(3, restoredC.version)

        val deletedChunk2 = store.planItems[chunk2.id]!!
        assertEquals(PlanItemStatus.DELETED, deletedChunk2.status)
        assertTrue(
            store.outbox.values.any {
                it.planItemId == chunk2.id &&
                    it.targetType == OutboxTargetType.CALENDAR &&
                    it.desiredAction == OutboxDesiredAction.DELETE &&
                    it.itemVersion == deletedChunk2.version
            },
        )
    }

    @Test
    fun postponeImmediateNullReason_thenAttachDeferralReason() = runBlocking {
        val store = InMemoryCommandAndOutboxStore()
        val today = LocalDate.of(2026, 12, 16)
        val executor = MutationCommandExecutor(
            storage = store,
            nowEpochMs = { epochMs(today, 14, 5) },
            zoneId = { shanghai },
        )
        val item = samplePlanItem(
            id = "postpone-chip-item",
            commitmentId = null,
            title = "算法题练习",
            startAt = epochMs(today, 14, 0),
            endAt = epochMs(today, 15, 0),
            estimatedMinutes = 60,
        )
        store.planItems[item.id] = item

        val postponeRes = executor.execute(
            MutationCommand.PostponePlanItem(
                operationId = "op-postpone-chip",
                itemId = item.id,
                expectedVersion = 1,
            ),
        )
        assertTrue(postponeRes is CommandResult.Applied)
        assertEquals(PlanItemStatus.RESCHEDULED, store.planItems[item.id]!!.status)
        assertEquals(1, store.planItems[item.id]!!.postponeCount)
        assertNull(store.ledger["op-postpone-chip"]!!.deferralReason)

        val attachRes = executor.execute(
            MutationCommand.AttachDeferralReason(
                operationId = "op-attach-reason",
                ledgerOperationId = "op-postpone-chip",
                deferralReason = DeferralReason.INTERRUPTED,
            ),
        )
        assertTrue(attachRes is CommandResult.Applied)
        assertEquals(DeferralReason.INTERRUPTED, store.ledger["op-postpone-chip"]!!.deferralReason)
    }
    // endregion

    // region CommitmentRolloverService tests
    @Test
    fun rolloverService_mondayActiveRollover_idempotent_andRespectsArchiveAndMilestones() {
        val w49Run = sampleCommitment(
            id = "c-run",
            periodKey = "2026-W49",
            domain = "health",
            title = "晨跑",
            status = "active",
            updatedAt = 1_000L,
        )
        val w50RunArchived = sampleCommitment(
            id = CommitmentRolloverService.deterministicRolloverId("c-run", "2026-W50"),
            periodKey = "2026-W50",
            domain = "health",
            title = "晨跑",
            status = "archived",
            updatedAt = 2_000L,
        )
        val w50ReadActive = sampleCommitment(
            id = "c-read",
            periodKey = "2026-W50",
            domain = "learning",
            title = "专业阅读",
            status = "active",
            priority = 5,
            updatedAt = 3_000L,
        )
        val w50MilestoneActive = sampleCommitment(
            id = "c-milestone",
            kind = CommitmentKind.ONE_OFF_MILESTONE,
            periodKey = "2026-W50",
            domain = "work",
            title = "提交季度研究报告",
            status = "active",
        )
        val w50ExistingInW51 = sampleCommitment(
            id = "c-english-w50",
            periodKey = "2026-W50",
            domain = "learning",
            title = "英语听力",
            status = "active",
        )
        val w51ManualSameTitle = sampleCommitment(
            id = "c-english-manual-w51",
            periodKey = "2026-W51",
            domain = "learning",
            title = "英语听力",
            status = "active",
        )

        val existing = listOf(
            w49Run,
            w50RunArchived,
            w50ReadActive,
            w50MilestoneActive,
            w50ExistingInW51,
            w51ManualSameTitle,
        )
        val firstRun = CommitmentRolloverService.planRollover(
            existingCommitments = existing,
            targetWeekKey = "2026-W51",
            nowEpochMs = 99_999L,
        )

        // Only w50ReadActive rolls over: w49Run was archived in W50, milestone excluded, English already exists in W51.
        assertEquals(1, firstRun.size)
        val rolled = firstRun.single()
        assertEquals("rollover:c-read:2026-W51", rolled.id)
        assertEquals("2026-W51", rolled.periodKey)
        assertEquals(1, rolled.version)
        assertEquals("auto_rollover:2026-W50:c-read", rolled.changeReason)
        assertEquals("active", rolled.status)

        // Repeated execution after persisting must be 100% idempotent.
        val secondRun = CommitmentRolloverService.planRollover(
            existingCommitments = existing + firstRun,
            targetWeekKey = "2026-W51",
            nowEpochMs = 100_000L,
        )
        assertTrue(secondRun.isEmpty())
    }
    // endregion

    // region FreshStartService tests
    @Test
    fun freshStartService_twoDaysDoesNotTrigger_threeDaysShelvesExpiredQuietly() {
        val today = LocalDate.of(2026, 12, 17)
        val expiredItem = samplePlanItem(
            id = "fs-expired",
            commitmentId = null,
            title = "三天前未完成任务",
            startAt = epochMs(LocalDate.of(2026, 12, 14), 10, 0),
            endAt = epochMs(LocalDate.of(2026, 12, 14), 11, 0),
            status = PlanItemStatus.PLANNED,
            version = 1,
        )
        val todayItem = samplePlanItem(
            id = "fs-today",
            commitmentId = null,
            title = "今天正常安排",
            startAt = epochMs(today, 10, 0),
            endAt = epochMs(today, 11, 0),
            status = PlanItemStatus.PLANNED,
            version = 1,
        )
        val alreadyShelved = samplePlanItem(
            id = "fs-already-shelved",
            commitmentId = null,
            title = "旧搁置项",
            startAt = epochMs(LocalDate.of(2026, 12, 1), 9, 0),
            endAt = epochMs(LocalDate.of(2026, 12, 1), 10, 0),
            status = PlanItemStatus.SHELVED,
            version = 2,
        )
        val items = listOf(expiredItem, todayItem, alreadyShelved)

        // First launch (null lastActiveDate) -> does not trigger.
        val firstLaunch = FreshStartService.evaluate(null, today, items, shanghai)
        assertFalse(firstLaunch.triggered)
        assertTrue(firstLaunch.itemsToShelve.isEmpty())
        assertNull(firstLaunch.bannerMessage)

        // 2 days gap -> does not trigger.
        val twoDaysGap = FreshStartService.evaluate(today.minusDays(2), today, items, shanghai)
        assertFalse(twoDaysGap.triggered)
        assertEquals(2L, twoDaysGap.inactiveDays)
        assertTrue(twoDaysGap.itemsToShelve.isEmpty())
        assertNull(twoDaysGap.bannerMessage)

        // 3 days gap -> triggers quiet Fresh Start shelving of overdue planned items only.
        val threeDaysGap = FreshStartService.evaluate(today.minusDays(3), today, items, shanghai)
        assertTrue(threeDaysGap.triggered)
        assertEquals(3L, threeDaysGap.inactiveDays)
        assertEquals(1, threeDaysGap.itemsToShelve.size)
        assertEquals("fs-expired", threeDaysGap.itemsToShelve.single().id)
        assertEquals(PlanItemStatus.SHELVED, threeDaysGap.itemsToShelve.single().status)
        assertEquals(2, threeDaysGap.itemsToShelve.single().version)
        assertEquals(setOf("fs-expired", "fs-already-shelved"), threeDaysGap.shelvedItems.map { it.id }.toSet())
        assertNotNull(threeDaysGap.bannerMessage)
        assertTrue(threeDaysGap.bannerMessage!!.contains("1 项"))
    }
    // endregion

    // region CommitmentLedgerEngine ISO-8601, sessions, milestones & WeekCapacityAnalyzer integration
    @Test
    fun ledgerEngine_isoWeekTools_sessions_milestones_andDemandsIntegration() {
        assertEquals("2026-W01", CommitmentLedgerEngine.weekKeyOf(LocalDate.of(2025, 12, 29)))
        assertEquals(LocalDate.of(2025, 12, 29), CommitmentLedgerEngine.weekStartDate("2026-W01"))
        assertEquals(LocalDate.of(2026, 1, 4), CommitmentLedgerEngine.weekEndDate("2026-W01"))
        assertEquals("2025-W52", CommitmentLedgerEngine.previousWeekKey("2026-W01"))
        assertEquals(7, CommitmentLedgerEngine.remainingDaysInWeek(LocalDate.of(2026, 12, 14))) // Monday
        assertEquals(1, CommitmentLedgerEngine.remainingDaysInWeek(LocalDate.of(2026, 12, 20))) // Sunday

        val sessionQuota = sampleCommitment(
            id = "c-sessions",
            kind = CommitmentKind.WEEKLY_QUOTA,
            unit = CommitmentUnit.SESSIONS,
            targetAmount = 3,
            defaultDurationMinutes = 45,
            minSessionMinutes = 20,
            periodKey = "2026-W51",
            title = "有氧训练",
        )
        val milestone = sampleCommitment(
            id = "c-milestone-1",
            kind = CommitmentKind.ONE_OFF_MILESTONE,
            unit = CommitmentUnit.MINUTES,
            targetAmount = 180,
            defaultDurationMinutes = 60,
            splittable = false,
            periodKey = "2026-W50",
            title = "架构重构里程碑",
            deadlineAt = epochMs(LocalDate.of(2026, 12, 19), 20, 0),
        )
        val ledger = listOf(
            // Valid session (>= 20m, countsAsSession = true)
            CompletionLedgerEntity(
                operationId = "s-1",
                planItemId = "p-1",
                commitmentId = sessionQuota.id,
                actionType = LedgerActionType.COMPLETE,
                actualMinutes = 40,
                countsAsSession = true,
                effectiveDate = "2026-12-14",
                effectiveWeek = "2026-W51",
                originalCommitmentWeek = "2026-W51",
            ),
            // Too short to count as session (countsAsSession = false)
            CompletionLedgerEntity(
                operationId = "s-2",
                planItemId = "p-2",
                commitmentId = sessionQuota.id,
                actionType = LedgerActionType.PARTIAL,
                actualMinutes = 10,
                countsAsSession = false,
                effectiveDate = "2026-12-15",
                effectiveWeek = "2026-W51",
                originalCommitmentWeek = "2026-W51",
            ),
            // Milestone cross-week investments (W50 + W51 both count for ONE_OFF_MILESTONE)
            CompletionLedgerEntity(
                operationId = "m-1",
                planItemId = "p-m1",
                commitmentId = milestone.id,
                actionType = LedgerActionType.COMPLETE,
                actualMinutes = 60,
                countsAsSession = true,
                effectiveDate = "2026-12-12",
                effectiveWeek = "2026-W50",
                originalCommitmentWeek = "2026-W50",
            ),
            CompletionLedgerEntity(
                operationId = "m-2",
                planItemId = "p-m2",
                commitmentId = milestone.id,
                actionType = LedgerActionType.PARTIAL,
                actualMinutes = 60,
                countsAsSession = true,
                effectiveDate = "2026-12-15",
                effectiveWeek = "2026-W51",
                originalCommitmentWeek = "2026-W50",
            ),
            // Revoked entry must be ignored
            CompletionLedgerEntity(
                operationId = "m-revoked",
                planItemId = "p-m3",
                commitmentId = milestone.id,
                actionType = LedgerActionType.COMPLETE,
                actualMinutes = 60,
                countsAsSession = true,
                effectiveDate = "2026-12-16",
                effectiveWeek = "2026-W51",
                originalCommitmentWeek = "2026-W50",
                revokedByOperationId = "undo-m3",
            ),
        )

        val progress = CommitmentLedgerEngine.computeProgress(
            commitments = listOf(sessionQuota, milestone),
            ledger = ledger,
            targetWeekKey = "2026-W51",
        )
        assertEquals(1, progress[sessionQuota.id]!!.onTimeAmount)
        assertEquals(2, progress[sessionQuota.id]!!.remainingOnTimeAmount)
        assertEquals(120, progress[milestone.id]!!.onTimeAmount)
        assertEquals(60, progress[milestone.id]!!.remainingOnTimeAmount)

        val today = LocalDate.of(2026, 12, 17)
        val demands = CommitmentLedgerEngine.toWeekCommitmentDemands(
            commitments = listOf(sessionQuota, milestone),
            ledger = ledger,
            targetWeekKey = "2026-W51",
            today = today,
            zoneId = shanghai,
        )
        assertEquals(2, demands.size)
        val milestoneDemand = demands.first { it.commitmentId == milestone.id }
        assertEquals(60, milestoneDemand.remainingMinutes)
        assertEquals(2, milestoneDemand.deadlineDayOffset)

        // Feed demands into WeekCapacityAnalyzer with only short 30m windows -> detects shortfall for 60m milestone.
        val shortWindows = listOf(
            TimeWindow("d0_600_630", today, 0, 600, 630),
            TimeWindow("d1_600_630", today.plusDays(1), 1, 600, 630),
        )
        val envelope = WeekCapacityAnalyzer.analyze(
            commitments = demands,
            horizonWindows = HorizonWindows(
                today = listOf(shortWindows[0]),
                futureDays = mapOf(today.plusDays(1) to listOf(shortWindows[1])),
                allDays = shortWindows,
                todayWakingFreeMinutes = 30,
            ),
        )
        assertTrue(envelope.shortfalls.isNotEmpty())
        assertTrue(envelope.shortfalls.any { milestone.id in it.commitmentIds })
    }
    // endregion

    // region Helpers & In-Memory Test Doubles
    private fun epochMs(date: LocalDate, hour: Int, minute: Int): Long =
        date.atTime(hour, minute).atZone(shanghai).toInstant().toEpochMilli()

    private fun sampleCommitment(
        id: String,
        kind: String = CommitmentKind.WEEKLY_QUOTA,
        unit: String = CommitmentUnit.MINUTES,
        targetAmount: Int = 180,
        minSessionMinutes: Int = 15,
        defaultDurationMinutes: Int = 30,
        splittable: Boolean = false,
        periodKey: String = "2026-W51",
        domain: String = "learning",
        title: String = "测试承诺",
        priority: Int = 4,
        status: String = "active",
        deadlineAt: Long? = null,
        updatedAt: Long = 100L,
    ) = CommitmentEntity(
        id = id,
        goalId = null,
        kind = kind,
        unit = unit,
        targetAmount = targetAmount,
        minSessionMinutes = minSessionMinutes,
        periodKey = periodKey,
        timezone = shanghai.id,
        domain = domain,
        title = title,
        priority = priority,
        splittable = splittable,
        minChunkMinutes = 25,
        defaultDurationMinutes = defaultDurationMinutes,
        energyDemand = "medium",
        intensityLevel = "light",
        deadlineAt = deadlineAt,
        status = status,
        version = 1,
        changeReason = "",
        createdAt = 100L,
        updatedAt = updatedAt,
    )

    private fun samplePlanItem(
        id: String,
        commitmentId: String?,
        title: String,
        startAt: Long,
        endAt: Long,
        estimatedMinutes: Int = 30,
        status: String = PlanItemStatus.PLANNED,
        splittable: Boolean = false,
        version: Int = 1,
        reminderMinutesJson: String = "[15]",
    ) = PlanItemEntity(
        id = id,
        planId = "plan-main",
        domain = "learning",
        title = title,
        description = "",
        startAt = startAt,
        endAt = endAt,
        priority = 4,
        energy = "medium",
        estimatedCost = 0.0,
        goalIdsJson = "[]",
        reminderMinutesJson = reminderMinutesJson,
        safetyTagsJson = "[]",
        status = status,
        commitmentId = commitmentId,
        estimatedMinutes = estimatedMinutes,
        intensityLevel = "light",
        splittable = splittable,
        minChunkMinutes = 25,
        setupCommuteMinutes = 0,
        recoveryMinutes = 0,
        isLocked = false,
        postponeCount = 0,
        dependsOnJson = "[]",
        version = version,
        updatedAt = startAt,
    )

    private class InMemoryCommandAndOutboxStore : CommandStorageGateway, OutboxStoragePort {
        val plans = linkedMapOf<String, PlanEntity>()
        val planItems = linkedMapOf<String, PlanItemEntity>()
        val commitments = linkedMapOf<String, CommitmentEntity>()
        val ledger = linkedMapOf<String, CompletionLedgerEntity>()
        val receipts = linkedMapOf<String, ActionReceiptEntity>()
        val outbox = linkedMapOf<String, SyncOutboxEntity>()
        val calendarLinks = linkedMapOf<String, CalendarLinkEntity>()

        override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()

        override suspend fun getActionReceiptByOperationId(operationId: String): ActionReceiptEntity? =
            receipts[operationId]

        override suspend fun getActionReceiptsByTargetId(targetId: String): List<ActionReceiptEntity> =
            receipts.values.filter { it.targetId == targetId }.sortedByDescending { it.createdAt }

        override suspend fun insertActionReceipt(receipt: ActionReceiptEntity) {
            check(receipt.operationId !in receipts) { "Duplicate operationId: ${receipt.operationId}" }
            receipts[receipt.operationId] = receipt
        }

        override suspend fun getPlanById(planId: String): PlanEntity? = plans[planId]

        override suspend fun upsertPlan(plan: PlanEntity) {
            plans[plan.id] = plan
        }

        override suspend fun getPlanItemById(itemId: String): PlanItemEntity? = planItems[itemId]

        override suspend fun upsertPlanItem(item: PlanItemEntity) {
            planItems[item.id] = item
        }

        override suspend fun updatePlanItem(item: PlanItemEntity) {
            check(item.id in planItems) { "Missing planItem: ${item.id}" }
            planItems[item.id] = item
        }

        override suspend fun getCommitmentById(commitmentId: String): CommitmentEntity? =
            commitments[commitmentId]

        override suspend fun getCompletionLedgerByOperationId(operationId: String): CompletionLedgerEntity? =
            ledger[operationId]

        override suspend fun getCompletionLedgerByPlanItemId(planItemId: String): List<CompletionLedgerEntity> =
            ledger.values.filter { it.planItemId == planItemId }.sortedByDescending { it.createdAt }

        override suspend fun insertCompletionLedgerEntry(entry: CompletionLedgerEntity) {
            check(entry.operationId !in ledger) { "Duplicate ledger operationId: ${entry.operationId}" }
            ledger[entry.operationId] = entry
        }

        override suspend fun markLedgerRevoked(
            targetOperationId: String,
            revokedByOperationId: String,
        ): Int {
            val existing = ledger[targetOperationId] ?: return 0
            if (existing.revokedByOperationId != null) return 0
            ledger[targetOperationId] = existing.copy(revokedByOperationId = revokedByOperationId)
            return 1
        }

        override suspend fun updateLedgerDeferralReason(
            operationId: String,
            deferralReason: String?,
        ): Int {
            val existing = ledger[operationId] ?: return 0
            if (existing.revokedByOperationId != null) return 0
            ledger[operationId] = existing.copy(deferralReason = deferralReason)
            return 1
        }

        override suspend fun upsertSyncOutboxEntries(entries: List<SyncOutboxEntity>) {
            entries.forEach { outbox[it.outboxId] = it }
        }

        override suspend fun getPendingOutbox(): List<SyncOutboxEntity> = outbox.values
            .filter { it.syncStatus != OutboxSyncStatus.SYNCED }
            .sortedBy { it.updatedAt }

        override suspend fun getCalendarLinkByPlanItemId(planItemId: String): CalendarLinkEntity? =
            calendarLinks[planItemId]

        override suspend fun saveCalendarLink(link: CalendarLinkEntity) {
            calendarLinks[link.planItemId] = link
        }

        override suspend fun deleteCalendarLinkByPlanItemId(planItemId: String) {
            calendarLinks.remove(planItemId)
        }

        override suspend fun updateSyncOutboxStatus(
            outboxId: String,
            syncStatus: String,
            retryCount: Int,
            lastError: String,
            updatedAt: Long,
        ) {
            val existing = outbox[outboxId] ?: return
            outbox[outboxId] = existing.copy(
                syncStatus = syncStatus,
                retryCount = retryCount,
                lastError = lastError,
                updatedAt = updatedAt,
            )
        }
    }

    private data class StoredCalendarEvent(
        val eventId: Long,
        val calendarId: Long,
        val customAppUri: String,
        val title: String,
        val hasAlarm: Boolean,
        val alarmMinutes: Int?,
    )

    private class FakeCalendarEventStore : CalendarEventStore {
        val appCalendarId: Long = 101L
        var readPermission: Boolean = true
        var writePermission: Boolean = true
        var throwOnNextWrite: Exception? = null
        private var nextEventId: Long = 1_000L
        val events = linkedMapOf<Long, StoredCalendarEvent>()

        override fun hasReadPermission(): Boolean = readPermission

        override fun hasWritePermission(): Boolean = writePermission

        override fun findAppCalendarId(): Long? = if (readPermission) appCalendarId else null

        override fun findOrCreateAppCalendarId(): Long? =
            if (readPermission && writePermission) appCalendarId else null

        override fun queryInstances(startEpochMs: Long, endEpochMs: Long): List<RawCalendarInstance> =
            emptyList()

        override fun findEventIdByCustomAppUri(calendarId: Long, customAppUri: String): Long? =
            events.values.firstOrNull { it.calendarId == calendarId && it.customAppUri == customAppUri }?.eventId

        override fun insertEvent(calendarId: Long, request: CalendarEventWriteRequest): Long? {
            throwOnNextWrite?.let {
                throwOnNextWrite = null
                throw it
            }
            if (!writePermission) return null
            val id = nextEventId++
            events[id] = StoredCalendarEvent(
                eventId = id,
                calendarId = calendarId,
                customAppUri = request.customAppUri,
                title = request.title,
                hasAlarm = request.hasAlarm,
                alarmMinutes = null,
            )
            return id
        }

        override fun updateEvent(
            calendarId: Long,
            eventId: Long,
            request: CalendarEventWriteRequest,
        ): Boolean {
            throwOnNextWrite?.let {
                throwOnNextWrite = null
                throw it
            }
            if (!writePermission) return false
            val existing = events[eventId] ?: return false
            events[eventId] = existing.copy(
                customAppUri = request.customAppUri,
                title = request.title,
                hasAlarm = request.hasAlarm,
            )
            return true
        }

        override fun deleteEvent(calendarId: Long, eventId: Long): Boolean {
            if (!writePermission) return false
            events.remove(eventId)
            return true
        }

        override fun replaceEventAlarm(eventId: Long, reminderMinutes: Int?): Boolean {
            if (!writePermission) return false
            val existing = events[eventId] ?: return false
            events[eventId] = existing.copy(
                hasAlarm = reminderMinutes != null,
                alarmMinutes = reminderMinutes,
            )
            return true
        }
    }

    private class FakeAlarmGateway(var canSchedule: Boolean) : AlarmGateway {
        val activeAlarms = linkedMapOf<Int, ScheduledAlarmRequest>()

        override fun canScheduleExactAlarms(): Boolean = canSchedule

        override fun setExactAndAllowWhileIdle(request: ScheduledAlarmRequest): Boolean {
            if (!canSchedule) return false
            activeAlarms[request.requestCode] = request
            return true
        }

        override fun cancel(requestCode: Int, itemId: String, reminderMinutes: Int) {
            activeAlarms.remove(requestCode)
        }
    }
    // endregion
}
