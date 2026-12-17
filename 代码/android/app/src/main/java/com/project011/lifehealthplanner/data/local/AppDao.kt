package com.project011.lifehealthplanner.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    // region User Profile
    @Query("SELECT * FROM user_profile WHERE id = 1")
    fun observeProfile(): Flow<UserProfileEntity?>

    @Query("SELECT * FROM user_profile WHERE id = 1")
    suspend fun getProfile(): UserProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveProfile(profile: UserProfileEntity)

    @Query("DELETE FROM user_profile")
    suspend fun clearProfile()
    // endregion

    // region Health Records
    @Query("SELECT * FROM health_records ORDER BY observedAt DESC")
    fun observeHealthRecords(): Flow<List<HealthRecordEntity>>

    @Query("SELECT * FROM health_records ORDER BY observedAt DESC")
    suspend fun getHealthRecords(): List<HealthRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveHealthRecords(records: List<HealthRecordEntity>)

    @Query(
        "DELETE FROM health_records " +
            "WHERE source = :source AND kind = :kind " +
            "AND observedAt >= :dayStart AND observedAt < :dayEnd",
    )
    suspend fun deleteHealthRecordsForDay(
        source: String,
        kind: String,
        dayStart: Long,
        dayEnd: Long,
    )
    // endregion

    // region Medications
    @Query("SELECT * FROM medications ORDER BY createdAt DESC")
    fun observeMedications(): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medications ORDER BY createdAt DESC")
    suspend fun getMedications(): List<MedicationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMedication(medication: MedicationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMedications(medications: List<MedicationEntity>)

    @Query("DELETE FROM medications WHERE id = :medicationId")
    suspend fun deleteMedicationById(medicationId: String)
    // endregion

    // region Life Goals (FK parent of commitments -> REPLACE strictly forbidden)
    @Query("SELECT * FROM life_goals WHERE status = 'active' ORDER BY priority DESC, createdAt")
    fun observeActiveGoals(): Flow<List<LifeGoalEntity>>

    @Query("SELECT * FROM life_goals ORDER BY priority DESC, createdAt")
    fun observeAllGoals(): Flow<List<LifeGoalEntity>>

    @Query("SELECT * FROM life_goals ORDER BY createdAt")
    suspend fun getGoals(): List<LifeGoalEntity>

    @Query("SELECT * FROM life_goals WHERE id = :goalId LIMIT 1")
    suspend fun getGoalById(goalId: String): LifeGoalEntity?

    @Upsert
    suspend fun saveGoal(goal: LifeGoalEntity)

    @Upsert
    suspend fun saveGoals(goals: List<LifeGoalEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGoal(goal: LifeGoalEntity)

    @Update
    suspend fun updateGoal(goal: LifeGoalEntity)

    @Query("UPDATE life_goals SET status = :status WHERE id = :goalId")
    suspend fun updateGoalStatus(goalId: String, status: String)

    @Query("DELETE FROM life_goals WHERE id = :goalId")
    suspend fun deleteGoalById(goalId: String)
    // endregion

    // region Constraints
    @Query("SELECT * FROM constraints ORDER BY isHard DESC, createdAt DESC")
    fun observeConstraints(): Flow<List<ConstraintEntity>>

    @Query("SELECT * FROM constraints ORDER BY createdAt")
    suspend fun getConstraints(): List<ConstraintEntity>

    @Upsert
    suspend fun upsertConstraint(constraint: ConstraintEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveConstraints(constraints: List<ConstraintEntity>)

    @Query("DELETE FROM constraints WHERE id = :constraintId")
    suspend fun deleteConstraintById(constraintId: String)
    // endregion

    // region Plans (FK parent of plan_items -> REPLACE strictly forbidden)
    @Query("SELECT * FROM plans ORDER BY periodStart DESC")
    fun observePlans(): Flow<List<PlanEntity>>

    @Query("SELECT * FROM plans ORDER BY createdAt")
    suspend fun getPlans(): List<PlanEntity>

    @Query("SELECT * FROM plans WHERE id = :planId LIMIT 1")
    suspend fun getPlanById(planId: String): PlanEntity?

    @Upsert
    suspend fun savePlan(plan: PlanEntity)

    @Upsert
    suspend fun savePlans(plans: List<PlanEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPlan(plan: PlanEntity)

    @Update
    suspend fun updatePlan(plan: PlanEntity)
    // endregion

    // region Plan Items (FK parent of completion_ledger & sync_outbox -> REPLACE strictly forbidden)
    @Query("SELECT * FROM plan_items ORDER BY startAt")
    fun observeAllPlanItems(): Flow<List<PlanItemEntity>>

    @Query("SELECT * FROM plan_items WHERE startAt >= :start AND startAt < :end ORDER BY startAt")
    fun observePlanItemsBetween(start: Long, end: Long): Flow<List<PlanItemEntity>>

    @Query("SELECT * FROM plan_items ORDER BY startAt")
    suspend fun getPlanItems(): List<PlanItemEntity>

    @Query("SELECT * FROM plan_items WHERE id = :itemId LIMIT 1")
    suspend fun getPlanItemById(itemId: String): PlanItemEntity?

    @Query("SELECT * FROM plan_items WHERE planId = :planId ORDER BY startAt")
    suspend fun getPlanItemsByPlanId(planId: String): List<PlanItemEntity>

    @Query("SELECT * FROM plan_items WHERE commitmentId = :commitmentId ORDER BY startAt")
    suspend fun getPlanItemsByCommitmentId(commitmentId: String): List<PlanItemEntity>

    @Query("SELECT * FROM plan_items WHERE startAt >= :start AND startAt < :end ORDER BY startAt")
    suspend fun getPlanItemsBetween(start: Long, end: Long): List<PlanItemEntity>

    @Upsert
    suspend fun savePlanItems(items: List<PlanItemEntity>)

    @Upsert
    suspend fun upsertPlanItem(item: PlanItemEntity)

    @Upsert
    suspend fun upsertPlanItems(items: List<PlanItemEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPlanItem(item: PlanItemEntity)

    @Update
    suspend fun updatePlanItem(item: PlanItemEntity)

    @Update
    suspend fun updatePlanItems(items: List<PlanItemEntity>)

    @Query("UPDATE plan_items SET status = :status WHERE id = :itemId")
    suspend fun updatePlanItemStatus(itemId: String, status: String)

    @Query(
        "UPDATE plan_items SET status = :status, version = version + 1, updatedAt = :updatedAt " +
            "WHERE id = :itemId",
    )
    suspend fun updatePlanItemStatusAndVersion(
        itemId: String,
        status: String,
        updatedAt: Long,
    )

    @Query(
        "UPDATE plan_items SET status = :status, version = version + 1, updatedAt = :updatedAt " +
            "WHERE id = :itemId AND version = :expectedVersion",
    )
    suspend fun updatePlanItemStatusIfVersionMatches(
        itemId: String,
        expectedVersion: Int,
        status: String,
        updatedAt: Long,
    ): Int

    @Query("DELETE FROM plan_items WHERE id = :itemId")
    suspend fun deletePlanItemById(itemId: String)
    // endregion

    // region Commitments (FK parent of completion_ledger -> REPLACE strictly forbidden)
    @Query("SELECT * FROM commitments ORDER BY priority DESC, createdAt")
    fun observeAllCommitments(): Flow<List<CommitmentEntity>>

    @Query("SELECT * FROM commitments WHERE status = 'active' ORDER BY priority DESC, createdAt")
    fun observeActiveCommitments(): Flow<List<CommitmentEntity>>

    @Query("SELECT * FROM commitments WHERE periodKey = :periodKey ORDER BY priority DESC, createdAt")
    fun observeCommitmentsForPeriod(periodKey: String): Flow<List<CommitmentEntity>>

    @Query("SELECT * FROM commitments ORDER BY priority DESC, createdAt")
    suspend fun getCommitments(): List<CommitmentEntity>

    @Query("SELECT * FROM commitments WHERE periodKey = :periodKey ORDER BY priority DESC, createdAt")
    suspend fun getCommitmentsForPeriod(periodKey: String): List<CommitmentEntity>

    @Query("SELECT * FROM commitments WHERE status = :status ORDER BY priority DESC, createdAt")
    suspend fun getCommitmentsByStatus(status: String): List<CommitmentEntity>

    @Query("SELECT * FROM commitments WHERE id = :commitmentId LIMIT 1")
    suspend fun getCommitmentById(commitmentId: String): CommitmentEntity?

    @Upsert
    suspend fun upsertCommitment(commitment: CommitmentEntity)

    @Upsert
    suspend fun upsertCommitments(commitments: List<CommitmentEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCommitment(commitment: CommitmentEntity)

    @Update
    suspend fun updateCommitment(commitment: CommitmentEntity)

    @Query(
        "UPDATE commitments SET status = :status, version = version + 1, updatedAt = :updatedAt " +
            "WHERE id = :commitmentId",
    )
    suspend fun updateCommitmentStatus(
        commitmentId: String,
        status: String,
        updatedAt: Long,
    )

    @Query("DELETE FROM commitments WHERE id = :commitmentId")
    suspend fun deleteCommitmentById(commitmentId: String)
    // endregion

    // region Completion Ledger (append-only idempotent ledger -> ABORT on conflict)
    @Query("SELECT * FROM completion_ledger ORDER BY createdAt DESC")
    fun observeCompletionLedger(): Flow<List<CompletionLedgerEntity>>

    @Query("SELECT * FROM completion_ledger WHERE revokedByOperationId IS NULL ORDER BY createdAt DESC")
    fun observeActiveCompletionLedger(): Flow<List<CompletionLedgerEntity>>

    @Query(
        "SELECT * FROM completion_ledger " +
            "WHERE effectiveWeek = :weekKey OR originalCommitmentWeek = :weekKey " +
            "ORDER BY createdAt DESC",
    )
    fun observeCompletionLedgerForWeek(weekKey: String): Flow<List<CompletionLedgerEntity>>

    @Query("SELECT * FROM completion_ledger ORDER BY createdAt DESC")
    suspend fun getCompletionLedger(): List<CompletionLedgerEntity>

    @Query("SELECT * FROM completion_ledger WHERE operationId = :operationId LIMIT 1")
    suspend fun getCompletionLedgerByOperationId(operationId: String): CompletionLedgerEntity?

    @Query("SELECT * FROM completion_ledger WHERE planItemId = :planItemId ORDER BY createdAt DESC")
    suspend fun getCompletionLedgerByPlanItemId(planItemId: String): List<CompletionLedgerEntity>

    @Query("SELECT * FROM completion_ledger WHERE commitmentId = :commitmentId ORDER BY createdAt DESC")
    suspend fun getCompletionLedgerByCommitmentId(commitmentId: String): List<CompletionLedgerEntity>

    @Query(
        "SELECT * FROM completion_ledger " +
            "WHERE effectiveWeek = :weekKey OR originalCommitmentWeek = :weekKey " +
            "ORDER BY createdAt DESC",
    )
    suspend fun getCompletionLedgerForWeek(weekKey: String): List<CompletionLedgerEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCompletionLedgerEntry(entry: CompletionLedgerEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCompletionLedgerEntries(entries: List<CompletionLedgerEntity>)

    @Query(
        "UPDATE completion_ledger SET revokedByOperationId = :revokedByOperationId " +
            "WHERE operationId = :targetOperationId AND revokedByOperationId IS NULL",
    )
    suspend fun markLedgerRevoked(
        targetOperationId: String,
        revokedByOperationId: String,
    ): Int

    @Query(
        "UPDATE completion_ledger SET deferralReason = :deferralReason " +
            "WHERE operationId = :operationId AND revokedByOperationId IS NULL",
    )
    suspend fun updateLedgerDeferralReason(
        operationId: String,
        deferralReason: String?,
    ): Int
    // endregion

    // region Routine Busy Templates
    @Query("SELECT * FROM routine_busy_templates ORDER BY startMin, createdAt")
    fun observeRoutineBusyTemplates(): Flow<List<RoutineBusyTemplateEntity>>

    @Query("SELECT * FROM routine_busy_templates WHERE enabled = 1 ORDER BY startMin, createdAt")
    fun observeEnabledRoutineBusyTemplates(): Flow<List<RoutineBusyTemplateEntity>>

    @Query("SELECT * FROM routine_busy_templates ORDER BY startMin, createdAt")
    suspend fun getRoutineBusyTemplates(): List<RoutineBusyTemplateEntity>

    @Query("SELECT * FROM routine_busy_templates WHERE enabled = 1 ORDER BY startMin, createdAt")
    suspend fun getEnabledRoutineBusyTemplates(): List<RoutineBusyTemplateEntity>

    @Query("SELECT * FROM routine_busy_templates WHERE id = :id LIMIT 1")
    suspend fun getRoutineBusyTemplateById(id: String): RoutineBusyTemplateEntity?

    @Upsert
    suspend fun upsertRoutineBusyTemplate(template: RoutineBusyTemplateEntity)

    @Upsert
    suspend fun upsertRoutineBusyTemplates(templates: List<RoutineBusyTemplateEntity>)

    @Query("UPDATE routine_busy_templates SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setRoutineBusyTemplateEnabled(id: String, enabled: Boolean, updatedAt: Long)

    @Query("DELETE FROM routine_busy_templates WHERE id = :id")
    suspend fun deleteRoutineBusyTemplateById(id: String)
    // endregion

    // region Ad-Hoc Busy Blocks
    @Query("SELECT * FROM ad_hoc_busy_blocks ORDER BY logicalDate, startMin, createdAt")
    fun observeAllAdHocBusyBlocks(): Flow<List<AdHocBusyBlockEntity>>

    @Query("SELECT * FROM ad_hoc_busy_blocks WHERE logicalDate = :logicalDate ORDER BY startMin, createdAt")
    fun observeAdHocBusyBlocksForDate(logicalDate: String): Flow<List<AdHocBusyBlockEntity>>

    @Query(
        "SELECT * FROM ad_hoc_busy_blocks " +
            "WHERE logicalDate >= :startDate AND logicalDate <= :endDate " +
            "ORDER BY logicalDate, startMin, createdAt",
    )
    fun observeAdHocBusyBlocksBetween(startDate: String, endDate: String): Flow<List<AdHocBusyBlockEntity>>

    @Query("SELECT * FROM ad_hoc_busy_blocks ORDER BY logicalDate, startMin, createdAt")
    suspend fun getAdHocBusyBlocks(): List<AdHocBusyBlockEntity>

    @Query("SELECT * FROM ad_hoc_busy_blocks WHERE logicalDate = :logicalDate ORDER BY startMin, createdAt")
    suspend fun getAdHocBusyBlocksForDate(logicalDate: String): List<AdHocBusyBlockEntity>

    @Query(
        "SELECT * FROM ad_hoc_busy_blocks " +
            "WHERE logicalDate >= :startDate AND logicalDate <= :endDate " +
            "ORDER BY logicalDate, startMin, createdAt",
    )
    suspend fun getAdHocBusyBlocksBetween(startDate: String, endDate: String): List<AdHocBusyBlockEntity>

    @Query("SELECT * FROM ad_hoc_busy_blocks WHERE id = :id LIMIT 1")
    suspend fun getAdHocBusyBlockById(id: String): AdHocBusyBlockEntity?

    @Upsert
    suspend fun upsertAdHocBusyBlock(block: AdHocBusyBlockEntity)

    @Upsert
    suspend fun upsertAdHocBusyBlocks(blocks: List<AdHocBusyBlockEntity>)

    @Query("DELETE FROM ad_hoc_busy_blocks WHERE id = :id")
    suspend fun deleteAdHocBusyBlockById(id: String)

    @Query("DELETE FROM ad_hoc_busy_blocks WHERE logicalDate < :beforeLogicalDate")
    suspend fun deleteAdHocBusyBlocksBefore(beforeLogicalDate: String)
    // endregion

    // region Action Receipts (idempotent command log -> ABORT on conflict)
    @Query("SELECT * FROM action_receipts ORDER BY createdAt DESC")
    fun observeActionReceipts(): Flow<List<ActionReceiptEntity>>

    @Query("SELECT * FROM action_receipts WHERE operationId = :operationId LIMIT 1")
    suspend fun getActionReceiptByOperationId(operationId: String): ActionReceiptEntity?

    @Query("SELECT * FROM action_receipts WHERE targetId = :targetId ORDER BY createdAt DESC")
    suspend fun getActionReceiptsByTargetId(targetId: String): List<ActionReceiptEntity>

    @Query("SELECT * FROM action_receipts ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentActionReceipts(limit: Int): List<ActionReceiptEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertActionReceipt(receipt: ActionReceiptEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertActionReceipts(receipts: List<ActionReceiptEntity>)
    // endregion

    // region Sync Outbox
    @Query("SELECT * FROM sync_outbox ORDER BY updatedAt DESC")
    fun observeSyncOutbox(): Flow<List<SyncOutboxEntity>>

    @Query("SELECT * FROM sync_outbox WHERE syncStatus != 'SYNCED' ORDER BY updatedAt ASC")
    fun observePendingSyncOutbox(): Flow<List<SyncOutboxEntity>>

    @Query("SELECT * FROM sync_outbox ORDER BY updatedAt DESC")
    suspend fun getAllSyncOutbox(): List<SyncOutboxEntity>

    @Query(
        "SELECT * FROM sync_outbox " +
            "WHERE syncStatus IN ('PENDING', 'NEEDS_RECONCILE', 'NEEDS_PERMISSION', 'FAILED') " +
            "ORDER BY updatedAt ASC",
    )
    suspend fun getPendingOutbox(): List<SyncOutboxEntity>

    @Query(
        "SELECT * FROM sync_outbox " +
            "WHERE targetType = :targetType " +
            "AND syncStatus IN ('PENDING', 'NEEDS_RECONCILE', 'NEEDS_PERMISSION', 'FAILED') " +
            "ORDER BY updatedAt ASC",
    )
    suspend fun getPendingOutboxByTargetType(targetType: String): List<SyncOutboxEntity>

    @Query("SELECT * FROM sync_outbox WHERE planItemId = :planItemId ORDER BY updatedAt DESC")
    suspend fun getSyncOutboxByPlanItemId(planItemId: String): List<SyncOutboxEntity>

    @Query("SELECT * FROM sync_outbox WHERE outboxId = :outboxId LIMIT 1")
    suspend fun getSyncOutboxById(outboxId: String): SyncOutboxEntity?

    @Upsert
    suspend fun upsertSyncOutbox(entry: SyncOutboxEntity)

    @Upsert
    suspend fun upsertSyncOutboxEntries(entries: List<SyncOutboxEntity>)

    @Query(
        "UPDATE sync_outbox " +
            "SET syncStatus = :syncStatus, retryCount = :retryCount, lastError = :lastError, updatedAt = :updatedAt " +
            "WHERE outboxId = :outboxId",
    )
    suspend fun updateSyncOutboxStatus(
        outboxId: String,
        syncStatus: String,
        retryCount: Int,
        lastError: String,
        updatedAt: Long,
    )

    @Query("DELETE FROM sync_outbox WHERE outboxId = :outboxId")
    suspend fun deleteSyncOutboxById(outboxId: String)

    @Query("DELETE FROM sync_outbox WHERE planItemId = :planItemId AND targetType = :targetType")
    suspend fun deleteSyncOutboxByPlanItemAndTarget(planItemId: String, targetType: String)
    // endregion

    // region Legacy Check-Ins, Alerts, Calendar Links, Consents, Manifests
    @Query("SELECT * FROM check_ins ORDER BY createdAt DESC")
    suspend fun getCheckIns(): List<CheckInEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCheckIn(checkIn: CheckInEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCheckIns(checkIns: List<CheckInEntity>)

    @Query("SELECT * FROM risk_alerts ORDER BY createdAt DESC")
    suspend fun getRiskAlerts(): List<RiskAlertEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveRiskAlerts(alerts: List<RiskAlertEntity>)

    @Query("SELECT * FROM calendar_links")
    suspend fun getCalendarLinks(): List<CalendarLinkEntity>

    @Query("SELECT * FROM calendar_links WHERE planItemId = :planItemId LIMIT 1")
    suspend fun getCalendarLinkByPlanItemId(planItemId: String): CalendarLinkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCalendarLink(link: CalendarLinkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCalendarLinks(links: List<CalendarLinkEntity>)

    @Query("DELETE FROM calendar_links WHERE planItemId = :planItemId")
    suspend fun deleteCalendarLinkByPlanItemId(planItemId: String)

    @Query("SELECT * FROM ai_consent_receipts ORDER BY createdAt")
    suspend fun getConsentReceipts(): List<AiConsentReceiptEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveConsentReceipt(receipt: AiConsentReceiptEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveConsentReceipts(receipts: List<AiConsentReceiptEntity>)

    @Query("SELECT * FROM backup_manifests ORDER BY createdAt DESC")
    suspend fun getBackupManifests(): List<BackupManifestEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveBackupManifest(manifest: BackupManifestEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveBackupManifests(manifests: List<BackupManifestEntity>)
    // endregion

    // region Stage 2: Health Records V2
    @Query("SELECT * FROM health_records_v2 WHERE verificationState != 'SUPERSEDED' ORDER BY logicalDate DESC, observedEndAt DESC")
    fun observeActiveHealthRecordsV2(): Flow<List<HealthRecordV2Entity>>

    @Query("SELECT * FROM health_records_v2 ORDER BY logicalDate DESC, observedEndAt DESC")
    suspend fun getAllHealthRecordsV2(): List<HealthRecordV2Entity>

    @Query("SELECT * FROM health_records_v2 WHERE verificationState != 'SUPERSEDED' ORDER BY logicalDate DESC, observedEndAt DESC")
    suspend fun getActiveHealthRecordsV2(): List<HealthRecordV2Entity>

    @Query("SELECT * FROM health_records_v2 WHERE id = :id LIMIT 1")
    suspend fun getHealthRecordV2ById(id: String): HealthRecordV2Entity?

    @Query("SELECT * FROM health_records_v2 WHERE logicalDate = :logicalDate AND verificationState != 'SUPERSEDED' ORDER BY observedEndAt DESC")
    suspend fun getHealthRecordsV2ForDate(logicalDate: String): List<HealthRecordV2Entity>

    @Upsert
    suspend fun upsertHealthRecordV2(record: HealthRecordV2Entity)

    @Upsert
    suspend fun upsertHealthRecordsV2(records: List<HealthRecordV2Entity>)

    @Query("UPDATE health_records_v2 SET verificationState = 'SUPERSEDED' WHERE id IN (:ids)")
    suspend fun markHealthRecordsV2Superseded(ids: List<String>)

    @Query("DELETE FROM health_records_v2 WHERE id = :id")
    suspend fun deleteHealthRecordV2ById(id: String)

    @Query("DELETE FROM health_records_v2 WHERE measurementGroupId = :groupId")
    suspend fun deleteHealthRecordsV2ByGroupId(groupId: String)
    // endregion

    // region Stage 2: Daily Reviews
    @Query("SELECT * FROM daily_reviews ORDER BY logicalDate DESC")
    fun observeDailyReviews(): Flow<List<DailyReviewEntity>>

    @Query("SELECT * FROM daily_reviews ORDER BY logicalDate DESC")
    suspend fun getDailyReviews(): List<DailyReviewEntity>

    @Query("SELECT * FROM daily_reviews WHERE logicalDate = :logicalDate LIMIT 1")
    suspend fun getDailyReviewByDate(logicalDate: String): DailyReviewEntity?

    @Upsert
    suspend fun upsertDailyReview(review: DailyReviewEntity)

    @Upsert
    suspend fun upsertDailyReviews(reviews: List<DailyReviewEntity>)
    // endregion

    // region Stage 2: Calibration Stats
    @Query("SELECT * FROM calibration_stats ORDER BY statKey")
    fun observeCalibrationStats(): Flow<List<CalibrationStatEntity>>

    @Query("SELECT * FROM calibration_stats ORDER BY statKey")
    suspend fun getCalibrationStats(): List<CalibrationStatEntity>

    @Query("SELECT * FROM calibration_stats WHERE statKey = :statKey LIMIT 1")
    suspend fun getCalibrationStatByKey(statKey: String): CalibrationStatEntity?

    @Upsert
    suspend fun upsertCalibrationStat(stat: CalibrationStatEntity)

    @Upsert
    suspend fun upsertCalibrationStats(stats: List<CalibrationStatEntity>)

    @Query("DELETE FROM calibration_stats WHERE statKey = :statKey")
    suspend fun deleteCalibrationStatByKey(statKey: String)
    // endregion

    // region Stage 2: Step Anchors
    @Query("SELECT * FROM step_anchors ORDER BY logicalDate DESC")
    fun observeStepAnchors(): Flow<List<StepAnchorEntity>>

    @Query("SELECT * FROM step_anchors ORDER BY logicalDate DESC")
    suspend fun getStepAnchors(): List<StepAnchorEntity>

    @Query("SELECT * FROM step_anchors WHERE logicalDate = :logicalDate LIMIT 1")
    suspend fun getStepAnchorByDate(logicalDate: String): StepAnchorEntity?

    @Query("SELECT * FROM step_anchors WHERE logicalDate < :logicalDate ORDER BY logicalDate DESC LIMIT 1")
    suspend fun getLatestStepAnchorBefore(logicalDate: String): StepAnchorEntity?

    @Upsert
    suspend fun upsertStepAnchor(anchor: StepAnchorEntity)

    @Upsert
    suspend fun upsertStepAnchors(anchors: List<StepAnchorEntity>)
    // endregion

    // region Restore Cleanup (child tables first, then parent tables)
    @Query("DELETE FROM step_anchors")
    suspend fun clearStepAnchors()

    @Query("DELETE FROM calibration_stats")
    suspend fun clearCalibrationStats()

    @Query("DELETE FROM daily_reviews")
    suspend fun clearDailyReviews()

    @Query("DELETE FROM health_records_v2")
    suspend fun clearHealthRecordsV2()

    @Query("DELETE FROM sync_outbox")
    suspend fun clearSyncOutbox()

    @Query("DELETE FROM action_receipts")
    suspend fun clearActionReceipts()

    @Query("DELETE FROM completion_ledger")
    suspend fun clearCompletionLedger()

    @Query("DELETE FROM commitments")
    suspend fun clearCommitments()

    @Query("DELETE FROM routine_busy_templates")
    suspend fun clearRoutineBusyTemplates()

    @Query("DELETE FROM ad_hoc_busy_blocks")
    suspend fun clearAdHocBusyBlocks()

    @Query("DELETE FROM check_ins")
    suspend fun clearCheckIns()

    @Query("DELETE FROM plan_items")
    suspend fun clearPlanItems()

    @Query("DELETE FROM plans")
    suspend fun clearPlans()

    @Query("DELETE FROM life_goals")
    suspend fun clearGoals()

    @Query("DELETE FROM medications")
    suspend fun clearMedications()

    @Query("DELETE FROM health_records")
    suspend fun clearHealthRecords()

    @Query("DELETE FROM constraints")
    suspend fun clearConstraints()

    @Query("DELETE FROM risk_alerts")
    suspend fun clearRiskAlerts()

    @Query("DELETE FROM calendar_links")
    suspend fun clearCalendarLinks()

    @Query("DELETE FROM ai_consent_receipts")
    suspend fun clearConsentReceipts()

    @Query("DELETE FROM backup_manifests")
    suspend fun clearBackupManifests()
    // endregion
}
