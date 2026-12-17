package com.project011.lifehealthplanner.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import androidx.work.WorkManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.project011.lifehealthplanner.backup.ActionReceiptSnapshot
import com.project011.lifehealthplanner.backup.AdHocBusyBlockSnapshot
import com.project011.lifehealthplanner.backup.AiConsentReceiptSnapshot
import com.project011.lifehealthplanner.backup.BackupCrypto
import com.project011.lifehealthplanner.backup.BackupManifestSnapshot
import com.project011.lifehealthplanner.backup.BackupPayloadV2
import com.project011.lifehealthplanner.backup.BackupV2Codec
import com.project011.lifehealthplanner.backup.CalibrationStatSnapshotDto
import com.project011.lifehealthplanner.backup.CheckInSnapshot
import com.project011.lifehealthplanner.backup.CommitmentSnapshot
import com.project011.lifehealthplanner.backup.CompletionLedgerSnapshot
import com.project011.lifehealthplanner.backup.ConstraintSnapshot
import com.project011.lifehealthplanner.backup.DailyReviewSnapshot
import com.project011.lifehealthplanner.backup.HealthRecordV2Snapshot
import com.project011.lifehealthplanner.backup.LegacyHealthRecordSnapshot
import com.project011.lifehealthplanner.backup.LifeGoalSnapshot
import com.project011.lifehealthplanner.backup.LocalBackupPreferences
import com.project011.lifehealthplanner.backup.MedicationSnapshot
import com.project011.lifehealthplanner.backup.OriginOsHealthDiagnostics
import com.project011.lifehealthplanner.backup.PlanItemSnapshot
import com.project011.lifehealthplanner.backup.PlanSnapshot
import com.project011.lifehealthplanner.backup.RiskAlertSnapshot
import com.project011.lifehealthplanner.backup.RoutineBusyTemplateSnapshot
import com.project011.lifehealthplanner.backup.SafBackupTreeState
import com.project011.lifehealthplanner.backup.UserProfileSnapshot
import com.project011.lifehealthplanner.backup.ValidatedRestoreBundle
import com.project011.lifehealthplanner.calendar.CalendarAllDayBanner
import com.project011.lifehealthplanner.calendar.CalendarAllDayPolicy
import com.project011.lifehealthplanner.calendar.CalendarManager
import com.project011.lifehealthplanner.calendar.CalendarReadStatus
import com.project011.lifehealthplanner.data.command.CommandResult
import com.project011.lifehealthplanner.data.command.MutationCommand
import com.project011.lifehealthplanner.data.command.MutationCommandExecutor
import com.project011.lifehealthplanner.data.command.OutboxDesiredAction
import com.project011.lifehealthplanner.data.command.OutboxTargetType
import com.project011.lifehealthplanner.data.command.PlanItemStatus
import com.project011.lifehealthplanner.data.command.RoomCommandStorageGateway
import com.project011.lifehealthplanner.data.local.ActionReceiptEntity
import com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity
import com.project011.lifehealthplanner.data.local.AiConsentReceiptEntity
import com.project011.lifehealthplanner.data.local.AppDao
import com.project011.lifehealthplanner.data.local.AppDatabase
import com.project011.lifehealthplanner.data.local.BackupManifestEntity
import com.project011.lifehealthplanner.data.local.CalendarLinkEntity
import com.project011.lifehealthplanner.data.local.CalibrationStatEntity
import com.project011.lifehealthplanner.data.local.CheckInEntity
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.data.local.ConstraintEntity
import com.project011.lifehealthplanner.data.local.DailyReviewEntity
import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.data.local.HealthRecordV2Entity
import com.project011.lifehealthplanner.data.local.LifeGoalEntity
import com.project011.lifehealthplanner.data.local.MedicationEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.RoutineBusyTemplateEntity
import com.project011.lifehealthplanner.data.local.StepAnchorEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.data.local.UserProfileEntity
import com.project011.lifehealthplanner.data.remote.AiContextMinimizer
import com.project011.lifehealthplanner.data.remote.AiContextSnapshotDto
import com.project011.lifehealthplanner.data.remote.ChatReplyDto
import com.project011.lifehealthplanner.data.remote.ChatRequestDto
import com.project011.lifehealthplanner.data.remote.CompanionClient
import com.project011.lifehealthplanner.data.remote.PairCompleteRequestDto
import com.project011.lifehealthplanner.data.remote.PlanDraftDto
import com.project011.lifehealthplanner.data.remote.PlanItemDto
import com.project011.lifehealthplanner.data.remote.PlanRequestDto
import com.project011.lifehealthplanner.data.remote.StatusDto
import com.project011.lifehealthplanner.data.sync.CalendarManagerSyncPort
import com.project011.lifehealthplanner.data.sync.ExactReminderSyncPort
import com.project011.lifehealthplanner.data.sync.OutboxReconcileSummary
import com.project011.lifehealthplanner.data.sync.RoomOutboxStoragePort
import com.project011.lifehealthplanner.data.sync.SyncOutboxReconciler
import com.project011.lifehealthplanner.domain.FeedbackAdjuster
import com.project011.lifehealthplanner.domain.OfflinePlanSchedule
import com.project011.lifehealthplanner.domain.PlanValidationResult
import com.project011.lifehealthplanner.domain.PlanValidator
import com.project011.lifehealthplanner.domain.RiskDetector
import com.project011.lifehealthplanner.domain.RiskLevel
import com.project011.lifehealthplanner.domain.calibration.BayesianCalibrationEngine
import com.project011.lifehealthplanner.domain.calibration.CalibrationObservation
import com.project011.lifehealthplanner.domain.calibration.CalibrationReport
import com.project011.lifehealthplanner.domain.calibration.DailyEnergyLevel
import com.project011.lifehealthplanner.domain.calibration.DailyLoadObservation
import com.project011.lifehealthplanner.domain.calibration.DailyRegimeTag
import com.project011.lifehealthplanner.domain.calibration.GoalDeclaration
import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthNormalizationPolicy
import com.project011.lifehealthplanner.domain.health.HealthVerificationState
import com.project011.lifehealthplanner.domain.health.StepIntervalTracker
import com.project011.lifehealthplanner.domain.health.StepObservationOutcome
import com.project011.lifehealthplanner.domain.ledger.CommitmentKind
import com.project011.lifehealthplanner.domain.ledger.CommitmentLedgerEngine
import com.project011.lifehealthplanner.domain.ledger.CommitmentProgress
import com.project011.lifehealthplanner.domain.ledger.CommitmentRolloverService
import com.project011.lifehealthplanner.domain.ledger.CommitmentUnit
import com.project011.lifehealthplanner.domain.ledger.FreshStartAssessment
import com.project011.lifehealthplanner.domain.ledger.FreshStartService
import com.project011.lifehealthplanner.domain.planner.AdHocBusyWindow
import com.project011.lifehealthplanner.domain.planner.AllDayBlockPolicy
import com.project011.lifehealthplanner.domain.planner.ExternalCalendarBusy
import com.project011.lifehealthplanner.domain.planner.HorizonWindows
import com.project011.lifehealthplanner.domain.planner.LockedOccupancy
import com.project011.lifehealthplanner.domain.planner.MINUTES_PER_DAY
import com.project011.lifehealthplanner.domain.planner.PlanOption
import com.project011.lifehealthplanner.domain.planner.PlannerCalendarReadStatus
import com.project011.lifehealthplanner.domain.planner.PlannerRiskLevel
import com.project011.lifehealthplanner.domain.planner.PlannerSafetyGate
import com.project011.lifehealthplanner.domain.planner.PlannerTask
import com.project011.lifehealthplanner.domain.planner.PlanningInput
import com.project011.lifehealthplanner.domain.planner.PlanningOutcome
import com.project011.lifehealthplanner.domain.planner.PreReplanSnapshot
import com.project011.lifehealthplanner.domain.planner.RejectedAssignment
import com.project011.lifehealthplanner.domain.planner.RhClpsPlanner
import com.project011.lifehealthplanner.domain.planner.RoutineBusyWindow
import com.project011.lifehealthplanner.domain.planner.SleepWindow
import com.project011.lifehealthplanner.domain.planner.SlotPreference
import com.project011.lifehealthplanner.domain.planner.SnapshotItem
import com.project011.lifehealthplanner.domain.planner.TaskEnergyDemand
import com.project011.lifehealthplanner.domain.planner.TaskIntensity
import com.project011.lifehealthplanner.domain.planner.WeekCapacityAnalyzer
import com.project011.lifehealthplanner.domain.planner.WeekCapacityShortfall
import com.project011.lifehealthplanner.domain.planner.WindowExtractor
import com.project011.lifehealthplanner.health.HealthConnectManager
import com.project011.lifehealthplanner.health.OnDeviceStepSnapshot
import com.project011.lifehealthplanner.notifications.BatchReminderRescheduleResult
import com.project011.lifehealthplanner.notifications.ExactReminderScheduler
import com.project011.lifehealthplanner.notifications.ReminderChannelStrategy
import com.project011.lifehealthplanner.notifications.ReminderDeliveryMode
import com.project011.lifehealthplanner.notifications.ReminderPolicy
import com.project011.lifehealthplanner.notifications.ReminderWorker
import com.project011.lifehealthplanner.pairing.PairingLinkParser
import com.project011.lifehealthplanner.security.SecurePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID

class AppRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val securePreferences: SecurePreferences,
    private val healthConnect: HealthConnectManager,
    private val calendar: CalendarManager,
    private val gson: Gson = Gson(),
    private val exactReminderScheduler: ExactReminderScheduler = ExactReminderScheduler(context),
    private val backupPreferences: LocalBackupPreferences = LocalBackupPreferences(context),
) {
    private val dao: AppDao = database.dao()

    private val outboxReconciler: SyncOutboxReconciler = SyncOutboxReconciler(
        storage = RoomOutboxStoragePort(dao),
        calendar = CalendarManagerSyncPort(
            calendar = calendar,
            maskSensitiveProvider = { backupPreferences.isCalendarMaskSensitiveEnabled() },
        ),
        reminder = ExactReminderSyncPort(
            scheduler = exactReminderScheduler,
            calendarFallbackPreferredProvider = { isCalendarFallbackPreferred() },
            extraLegacyCanceller = { itemId ->
                runCatching {
                    WorkManager.getInstance(context)
                        .cancelAllWorkByTag(ReminderPolicy.itemTag(itemId))
                }
            },
        ),
        gson = gson,
    )

    private val commandExecutor: MutationCommandExecutor = MutationCommandExecutor(
        storage = RoomCommandStorageGateway(database),
        gson = gson,
        onCommitted = {
            withContext(Dispatchers.IO) {
                outboxReconciler.reconcilePending(includePermissionRetries = false)
            }
        },
    )

    // region Observable Flows (Existing + Stage 1)
    val profile: Flow<UserProfileEntity?> = dao.observeProfile()
    val goals: Flow<List<LifeGoalEntity>> = dao.observeActiveGoals()
    val allGoals: Flow<List<LifeGoalEntity>> = dao.observeAllGoals()
    val healthRecords: Flow<List<HealthRecordEntity>> = dao.observeHealthRecords()
    val medications: Flow<List<MedicationEntity>> = dao.observeMedications()
    val plans: Flow<List<PlanEntity>> = dao.observePlans()
    val planItems: Flow<List<PlanItemEntity>> = dao.observeAllPlanItems()
    val commitments: Flow<List<CommitmentEntity>> = dao.observeAllCommitments()
    val activeCommitments: Flow<List<CommitmentEntity>> = dao.observeActiveCommitments()
    val completionLedger: Flow<List<CompletionLedgerEntity>> = dao.observeCompletionLedger()
    val routineBusyTemplates: Flow<List<RoutineBusyTemplateEntity>> = dao.observeRoutineBusyTemplates()
    val adHocBusyBlocks: Flow<List<AdHocBusyBlockEntity>> = dao.observeAllAdHocBusyBlocks()
    val syncOutbox: Flow<List<SyncOutboxEntity>> = dao.observeSyncOutbox()
    val recentActionReceipts: Flow<List<ActionReceiptEntity>> = dao.observeActionReceipts()
    // Stage 2 observable flows
    val constraints: Flow<List<ConstraintEntity>> = dao.observeConstraints()
    val healthRecordsV2: Flow<List<HealthRecordV2Entity>> = dao.observeActiveHealthRecordsV2()
    val dailyReviews: Flow<List<DailyReviewEntity>> = dao.observeDailyReviews()
    val calibrationStats: Flow<List<CalibrationStatEntity>> = dao.observeCalibrationStats()
    val stepAnchors: Flow<List<StepAnchorEntity>> = dao.observeStepAnchors()
    // endregion

    // region Profile, Goals, Constraints & Medication CRUD
    suspend fun saveProfile(profile: UserProfileEntity) {
        dao.saveProfile(profile)
        backupPreferences.recordDataWrite()
    }

    suspend fun saveGoal(goal: LifeGoalEntity) {
        dao.saveGoal(goal)
        backupPreferences.recordDataWrite()
    }

    suspend fun updateGoalStatus(goalId: String, status: String) {
        dao.updateGoalStatus(goalId, status)
        backupPreferences.recordDataWrite()
    }

    suspend fun deleteGoal(goalId: String) {
        dao.deleteGoalById(goalId)
        backupPreferences.recordDataWrite()
    }

    suspend fun saveConstraint(constraint: ConstraintEntity) {
        dao.upsertConstraint(constraint)
        backupPreferences.recordDataWrite()
    }

    suspend fun deleteConstraint(constraintId: String) {
        dao.deleteConstraintById(constraintId)
        backupPreferences.recordDataWrite()
    }

    suspend fun saveMedication(medication: MedicationEntity) {
        dao.saveMedication(medication)
        backupPreferences.recordDataWrite()
    }

    suspend fun deleteMedication(medicationId: String) {
        dao.deleteMedicationById(medicationId)
        backupPreferences.recordDataWrite()
    }
    // endregion

    // region Commitments CRUD & Progress
    suspend fun saveCommitment(commitment: CommitmentEntity) {
        val nowMs = System.currentTimeMillis()
        val existing = dao.getCommitmentById(commitment.id)
        val normalized = if (existing != null) {
            commitment.copy(
                version = existing.version + 1,
                createdAt = existing.createdAt,
                updatedAt = nowMs,
            )
        } else {
            commitment.copy(
                version = commitment.version.coerceAtLeast(1),
                createdAt = commitment.createdAt.takeIf { it > 0L } ?: nowMs,
                updatedAt = nowMs,
            )
        }
        dao.upsertCommitment(normalized)
    }

    suspend fun updateCommitmentStatus(commitmentId: String, status: String) =
        dao.updateCommitmentStatus(commitmentId, status, System.currentTimeMillis())

    suspend fun deleteCommitment(commitmentId: String) =
        dao.deleteCommitmentById(commitmentId)

    suspend fun computeWeekProgress(
        weekKey: String = CommitmentLedgerEngine.weekKeyOf(LocalDate.now()),
    ): Map<String, CommitmentProgress> = CommitmentLedgerEngine.computeProgress(
        commitments = dao.getCommitments(),
        ledger = dao.getCompletionLedger(),
        targetWeekKey = weekKey,
    )

    fun computeWeekProgress(
        commitments: List<CommitmentEntity>,
        ledger: List<CompletionLedgerEntity>,
        weekKey: String,
    ): Map<String, CommitmentProgress> = CommitmentLedgerEngine.computeProgress(
        commitments = commitments,
        ledger = ledger,
        targetWeekKey = weekKey,
    )
    // endregion

    // region Busy Windows CRUD (Routine Templates & Ad-Hoc Busy Blocks)
    suspend fun saveRoutineBusyTemplate(template: RoutineBusyTemplateEntity) {
        val nowMs = System.currentTimeMillis()
        val existing = dao.getRoutineBusyTemplateById(template.id)
        dao.upsertRoutineBusyTemplate(
            template.copy(
                createdAt = existing?.createdAt ?: template.createdAt.takeIf { it > 0L } ?: nowMs,
                updatedAt = nowMs,
            ),
        )
    }

    suspend fun setRoutineBusyTemplateEnabled(id: String, enabled: Boolean) =
        dao.setRoutineBusyTemplateEnabled(id, enabled, System.currentTimeMillis())

    suspend fun deleteRoutineBusyTemplate(id: String) =
        dao.deleteRoutineBusyTemplateById(id)

    suspend fun addAdHocBusyBlock(
        logicalDate: LocalDate,
        startMin: Int,
        endMin: Int,
        label: String,
    ): AdHocBusyBlockEntity {
        val clampedStart = startMin.coerceIn(0, MINUTES_PER_DAY - 1)
        val clampedEnd = endMin.coerceIn(clampedStart + 1, MINUTES_PER_DAY)
        val block = AdHocBusyBlockEntity(
            id = "adhoc-${UUID.randomUUID()}",
            logicalDate = logicalDate.toString(),
            startMin = clampedStart,
            endMin = clampedEnd,
            label = label.trim().ifBlank { "临时忙碌" },
            createdAt = System.currentTimeMillis(),
        )
        dao.upsertAdHocBusyBlock(block)
        return block
    }

    suspend fun addBusyOneHourFromNow(label: String = "临时忙碌"): AdHocBusyBlockEntity {
        val now = ZonedDateTime.now(ZoneId.systemDefault())
        val today = now.toLocalDate()
        val rawStart = now.hour * 60 + now.minute
        val startMin = rawStart.coerceAtMost(MINUTES_PER_DAY - 15)
        val endMin = (startMin + 60).coerceAtMost(MINUTES_PER_DAY)
        return addAdHocBusyBlock(
            logicalDate = today,
            startMin = startMin,
            endMin = endMin,
            label = label,
        )
    }

    suspend fun deleteAdHocBusyBlock(id: String) = dao.deleteAdHocBusyBlockById(id)
    // endregion

    // region RH-CLPS Planning & Local Replan
    suspend fun previewReplanToday(
        userRestMode: Boolean = false,
        rejectedPairs: Set<RejectedAssignment> = emptySet(),
        today: LocalDate = LocalDate.now(),
    ): TodayReplanPreview {
        val zoneId = ZoneId.systemDefault()
        val nowZdt = ZonedDateTime.now(zoneId)
        val nowMin = if (nowZdt.toLocalDate() == today) {
            nowZdt.hour * 60 + nowZdt.minute
        } else {
            0
        }
        val horizonDays = CommitmentLedgerEngine.remainingDaysInWeek(today)
        val weekKey = CommitmentLedgerEngine.weekKeyOf(today)
        val profile = dao.getProfile()
        val userRisk = assessUserRisk("")
        val safetyGate = buildSafetyGate(userRisk, profile)
        val emergencyNumber = profile?.emergencyNumber?.takeIf { it.isNotBlank() } ?: "120"
        val sleepWindow = deriveSleepWindow(profile)

        val horizonStart = today.atStartOfDay(zoneId).toInstant()
        val horizonEnd = today.plusDays(horizonDays.toLong()).atStartOfDay(zoneId).toInstant()
        val calendarRead = calendar.readBusyBlocksWithStatus(
            start = horizonStart,
            end = horizonEnd,
            zoneId = zoneId,
            allDayPolicy = CalendarAllDayPolicy.BANNER_NON_BLOCKING,
        )
        val externalBusy = buildList {
            calendarRead.busyBlocks.forEach { block ->
                add(
                    ExternalCalendarBusy(
                        logicalDate = block.logicalDate,
                        startMin = block.startMin,
                        endMin = block.endMin,
                        isAllDay = block.isAllDay,
                        label = block.label,
                    ),
                )
            }
            calendarRead.allDayBanners.forEach { banner ->
                add(
                    ExternalCalendarBusy(
                        logicalDate = banner.logicalDate,
                        startMin = 0,
                        endMin = MINUTES_PER_DAY,
                        isAllDay = true,
                        label = banner.title,
                    ),
                )
            }
        }
        val plannerCalStatus = when (calendarRead.status) {
            CalendarReadStatus.VERIFIED -> PlannerCalendarReadStatus.VERIFIED
            CalendarReadStatus.UNVERIFIED_NO_PERMISSION -> PlannerCalendarReadStatus.UNVERIFIED_NO_PERMISSION
        }

        val routineBusy = dao.getEnabledRoutineBusyTemplates().map { template ->
            RoutineBusyWindow(
                id = template.id,
                dayOfWeekMask = template.dayOfWeekMask,
                startMin = template.startMin,
                endMin = template.endMin,
                label = template.label,
                enabled = template.enabled,
            )
        }
        val horizonEndDate = today.plusDays((horizonDays - 1).toLong())
        val adHocBusy = dao.getAdHocBusyBlocksBetween(today.toString(), horizonEndDate.toString())
            .mapNotNull { block ->
                runCatching { LocalDate.parse(block.logicalDate) }.getOrNull()?.let { parsedDate ->
                    AdHocBusyWindow(
                        id = block.id,
                        logicalDate = parsedDate,
                        startMin = block.startMin,
                        endMin = block.endMin,
                        label = block.label,
                    )
                }
            }

        val allItems = dao.getPlanItems()
        val commitments = dao.getCommitments()
        val commitmentById = commitments.associateBy { it.id }
        val ledger = dao.getCompletionLedger()
        val weekDemands = CommitmentLedgerEngine.toWeekCommitmentDemands(
            commitments = commitments,
            ledger = ledger,
            targetWeekKey = weekKey,
            today = today,
            zoneId = zoneId,
        )
        val demandByCommitmentId = weekDemands.associateBy { it.commitmentId }

        val lockedOccupancies = mutableListOf<LockedOccupancy>()
        val plannerTasks = mutableListOf<PlannerTask>()
        val snapshotItems = mutableListOf<SnapshotItem>()
        val representedCommitmentIds = hashSetOf<String>()

        val todayItems = allItems.filter { item ->
            val itemDate = Instant.ofEpochMilli(item.startAt).atZone(zoneId).toLocalDate()
            itemDate == today && item.status != PlanItemStatus.DELETED && item.status != PlanItemStatus.SHELVED
        }

        for (item in todayItems) {
            val startZdt = Instant.ofEpochMilli(item.startAt).atZone(zoneId)
            val endZdt = Instant.ofEpochMilli(item.endAt).atZone(zoneId)
            val startMin = startZdt.hour * 60 + startZdt.minute
            val endMin = if (endZdt.toLocalDate() > today) {
                MINUTES_PER_DAY
            } else {
                (endZdt.hour * 60 + endZdt.minute).coerceIn(startMin, MINUTES_PER_DAY)
            }
            val durationMin = item.estimatedMinutes.takeIf { it > 0 }
                ?: (endMin - startMin).coerceAtLeast(15)

            when {
                item.status == PlanItemStatus.COMPLETED || item.status == PlanItemStatus.PARTIAL -> {
                    if (endMin > startMin) {
                        lockedOccupancies += LockedOccupancy(
                            taskId = item.id,
                            title = item.title,
                            logicalDate = today,
                            startMin = startMin,
                            endMin = endMin,
                            estimatedMinutes = durationMin,
                            domain = item.domain,
                            recoveryMinutes = item.recoveryMinutes.coerceAtLeast(0),
                            intensityLevel = TaskIntensity.fromName(item.intensityLevel),
                        )
                    }
                }
                item.status == PlanItemStatus.PLANNED && item.isLocked -> {
                    if (endMin > startMin) {
                        lockedOccupancies += LockedOccupancy(
                            taskId = item.id,
                            title = item.title,
                            logicalDate = today,
                            startMin = startMin,
                            endMin = endMin,
                            estimatedMinutes = durationMin,
                            domain = item.domain,
                            recoveryMinutes = item.recoveryMinutes.coerceAtLeast(0),
                            intensityLevel = TaskIntensity.fromName(item.intensityLevel),
                        )
                    }
                    item.commitmentId?.let { representedCommitmentIds += it }
                }
                item.status == PlanItemStatus.PLANNED || item.status == PlanItemStatus.RESCHEDULED -> {
                    val wasPlanned = item.status == PlanItemStatus.PLANNED
                    val commitment = item.commitmentId?.let { commitmentById[it] }
                    val deadlineOffset = commitment?.deadlineAt?.let { deadlineMs ->
                        val deadlineDate = Instant.ofEpochMilli(deadlineMs).atZone(zoneId).toLocalDate()
                        ChronoUnit.DAYS.between(today, deadlineDate).toInt().coerceAtLeast(0)
                    } ?: item.commitmentId?.let { demandByCommitmentId[it]?.deadlineDayOffset }

                    plannerTasks += PlannerTask(
                        id = item.id,
                        commitmentId = item.commitmentId,
                        title = item.title,
                        domain = item.domain,
                        priority = item.priority.coerceIn(1, 5),
                        estimatedMinutes = durationMin,
                        energyDemand = TaskEnergyDemand.fromName(item.energy),
                        intensityLevel = TaskIntensity.fromName(item.intensityLevel),
                        splittable = item.splittable,
                        minChunkMinutes = item.minChunkMinutes.coerceAtLeast(15),
                        setupCommuteMinutes = item.setupCommuteMinutes.coerceAtLeast(0),
                        recoveryMinutes = item.recoveryMinutes.coerceAtLeast(0),
                        isLocked = false,
                        postponeCount = item.postponeCount.coerceAtLeast(0),
                        dependsOn = parseStrings(item.dependsOnJson),
                        estimatedCost = item.estimatedCost.coerceAtLeast(0.0),
                        preferredSlot = SlotPreference.ANY,
                        deadlineDayOffset = deadlineOffset,
                        previousWindowId = null,
                        previousStartMin = if (wasPlanned) startMin else null,
                        wasInPreviousPlan = wasPlanned,
                        healthContraindicationTags = parseStrings(item.safetyTagsJson).toSet(),
                    )
                    snapshotItems += SnapshotItem(
                        taskId = item.id,
                        startAtEpochMs = item.startAt,
                        endAtEpochMs = item.endAt,
                        status = item.status,
                        version = item.version,
                    )
                    item.commitmentId?.let { representedCommitmentIds += it }
                }
            }
        }

        // Synthesize candidate tasks for remaining active commitments not yet placed today.
        for (demand in weekDemands) {
            if (demand.commitmentId in representedCommitmentIds) continue
            val commitment = commitmentById[demand.commitmentId] ?: continue
            val defaultDur = commitment.defaultDurationMinutes.coerceAtLeast(15)
            val candidateDuration = if (commitment.unit.equals(CommitmentUnit.SESSIONS, ignoreCase = true)) {
                defaultDur
            } else {
                minOf(demand.remainingMinutes, defaultDur.coerceAtLeast(commitment.minChunkMinutes))
            }.coerceAtLeast(15)
            plannerTasks += PlannerTask(
                id = "commit:${commitment.id}:$today",
                commitmentId = commitment.id,
                title = commitment.title,
                domain = commitment.domain,
                priority = commitment.priority.coerceIn(1, 5),
                estimatedMinutes = candidateDuration,
                energyDemand = TaskEnergyDemand.fromName(commitment.energyDemand),
                intensityLevel = TaskIntensity.fromName(commitment.intensityLevel),
                splittable = commitment.splittable,
                minChunkMinutes = commitment.minChunkMinutes.coerceAtLeast(15),
                setupCommuteMinutes = 0,
                recoveryMinutes = 0,
                isLocked = false,
                postponeCount = 0,
                dependsOn = emptyList(),
                estimatedCost = 0.0,
                preferredSlot = SlotPreference.ANY,
                deadlineDayOffset = demand.deadlineDayOffset,
                previousWindowId = null,
                previousStartMin = null,
                wasInPreviousPlan = false,
                healthContraindicationTags = emptySet(),
            )
        }

        val targetPlanId = todayItems.firstOrNull()?.planId
            ?: dao.getPlans().firstOrNull()?.id
            ?: localPlanIdForWeek(weekKey)

        // Stage 2: feed trustworthy fresh sleep deficit, today's REST_DAY tag, and local Bayesian
        // calibration hints (bounded, reversible, cold-start gated) into RH-CLPS.
        val todayReview = dao.getDailyReviewByDate(today.toString())
        val effectiveRestMode = userRestMode ||
            todayReview?.regimeTag.equals(DailyRegimeTag.REST_DAY, ignoreCase = true)
        val healthV2 = dao.getActiveHealthRecordsV2().map { it.toDomain() }
        val freshSleepDeficit = HealthNormalizationPolicy.computeFreshSleepDeficitHours(
            records = healthV2,
            todayLogicalDate = today.toString(),
            targetSleepHours = profile?.sleepHours ?: 8.0,
        )
        val calibrationReport = evaluateCalibration(today = today, persistStats = false)

        val input = PlanningInput(
            logicalDate = today,
            nowMin = nowMin,
            zoneId = zoneId,
            horizonDays = horizonDays,
            tasks = plannerTasks,
            weekCommitments = weekDemands,
            routineBusyWindows = routineBusy,
            adHocBusyWindows = adHocBusy,
            externalCalendarBusy = externalBusy,
            calendarReadStatus = plannerCalStatus,
            allDayPolicy = AllDayBlockPolicy.BANNER_NON_BLOCKING,
            sleepWindow = sleepWindow,
            lockedOccupancies = lockedOccupancies,
            safetyGate = safetyGate,
            localEmergencyNumber = emergencyNumber,
            userRestMode = effectiveRestMode,
            sustainableDailyMinutes = calibrationReport.sustainableDailyMinutes,
            freshSleepDeficitHours = freshSleepDeficit,
            weeklyBudgetRemaining = profile?.weeklyBudget,
            rejectedPairs = rejectedPairs,
            previousSnapshotItems = snapshotItems,
            energyProfile = calibrationReport.toCalibratedEnergyProfile(),
        )

        val outcome = RhClpsPlanner.planOrReplanToday(input)
        val shortfalls = (outcome as? PlanningOutcome.Ready)?.weekShortfalls.orEmpty()
        val todayBanners = calendarRead.allDayBanners.filter { it.logicalDate == today }

        return TodayReplanPreview(
            logicalDate = today,
            planId = targetPlanId,
            outcome = outcome,
            allDayBanners = todayBanners,
            calendarStatus = calendarRead.status,
            weekShortfalls = shortfalls,
        )
    }

    suspend fun applyReplanOption(
        option: PlanOption,
        snapshot: PreReplanSnapshot,
        logicalDate: LocalDate = snapshot.logicalDate,
        planId: String? = null,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult {
        val resolvedPlanId = planId
            ?: snapshot.previousItems.firstNotNullOfOrNull { dao.getPlanItemById(it.taskId)?.planId }
            ?: dao.getPlans().firstOrNull()?.id
            ?: localPlanIdForWeek(CommitmentLedgerEngine.weekKeyOf(logicalDate))
        return commandExecutor.execute(
            MutationCommand.ApplyReplan(
                operationId = operationId,
                planId = resolvedPlanId,
                logicalDate = logicalDate,
                option = option,
                snapshot = snapshot,
                zoneId = ZoneId.systemDefault(),
            ),
        )
    }

    suspend fun analyzeCurrentWeekShortfalls(
        today: LocalDate = LocalDate.now(),
    ): List<WeekCapacityShortfall> {
        val zoneId = ZoneId.systemDefault()
        val weekKey = CommitmentLedgerEngine.weekKeyOf(today)
        val commitments = dao.getCommitments()
        val ledger = dao.getCompletionLedger()
        val demands = CommitmentLedgerEngine.toWeekCommitmentDemands(
            commitments = commitments,
            ledger = ledger,
            targetWeekKey = weekKey,
            today = today,
            zoneId = zoneId,
        )
        if (demands.isEmpty()) return emptyList()
        val horizonWindows = previewWeekHorizonWindows(today)
        return WeekCapacityAnalyzer.analyze(
            commitments = demands,
            horizonWindows = horizonWindows,
        ).shortfalls
    }

    suspend fun previewWeekHorizonWindows(
        today: LocalDate = LocalDate.now(),
    ): HorizonWindows {
        val zoneId = ZoneId.systemDefault()
        val nowZdt = ZonedDateTime.now(zoneId)
        val nowMin = if (nowZdt.toLocalDate() == today) nowZdt.hour * 60 + nowZdt.minute else 0
        val horizonDays = CommitmentLedgerEngine.remainingDaysInWeek(today)
        val profile = dao.getProfile()
        val sleepWindow = deriveSleepWindow(profile)

        val horizonStart = today.atStartOfDay(zoneId).toInstant()
        val horizonEnd = today.plusDays(horizonDays.toLong()).atStartOfDay(zoneId).toInstant()
        val calendarRead = calendar.readBusyBlocksWithStatus(
            start = horizonStart,
            end = horizonEnd,
            zoneId = zoneId,
            allDayPolicy = CalendarAllDayPolicy.BANNER_NON_BLOCKING,
        )
        val externalBusy = calendarRead.busyBlocks.map { block ->
            ExternalCalendarBusy(
                logicalDate = block.logicalDate,
                startMin = block.startMin,
                endMin = block.endMin,
                isAllDay = block.isAllDay,
                label = block.label,
            )
        }
        val routineBusy = dao.getEnabledRoutineBusyTemplates().map { template ->
            RoutineBusyWindow(
                id = template.id,
                dayOfWeekMask = template.dayOfWeekMask,
                startMin = template.startMin,
                endMin = template.endMin,
                label = template.label,
                enabled = template.enabled,
            )
        }
        val endDate = today.plusDays((horizonDays - 1).toLong())
        val adHocBusy = dao.getAdHocBusyBlocksBetween(today.toString(), endDate.toString())
            .mapNotNull { block ->
                runCatching { LocalDate.parse(block.logicalDate) }.getOrNull()?.let { date ->
                    AdHocBusyWindow(
                        id = block.id,
                        logicalDate = date,
                        startMin = block.startMin,
                        endMin = block.endMin,
                        label = block.label,
                    )
                }
            }
        val lockedOccupancies = dao.getPlanItemsBetween(
            horizonStart.toEpochMilli(),
            horizonEnd.toEpochMilli(),
        ).filter { item ->
            item.status == PlanItemStatus.COMPLETED ||
                item.status == PlanItemStatus.PARTIAL ||
                (item.status == PlanItemStatus.PLANNED && item.isLocked)
        }.mapNotNull { item ->
            val startZdt = Instant.ofEpochMilli(item.startAt).atZone(zoneId)
            val endZdt = Instant.ofEpochMilli(item.endAt).atZone(zoneId)
            val startMin = startZdt.hour * 60 + startZdt.minute
            val endMin = if (endZdt.toLocalDate() > startZdt.toLocalDate()) {
                MINUTES_PER_DAY
            } else {
                (endZdt.hour * 60 + endZdt.minute).coerceIn(startMin, MINUTES_PER_DAY)
            }
            if (endMin <= startMin) return@mapNotNull null
            LockedOccupancy(
                taskId = item.id,
                title = item.title,
                logicalDate = startZdt.toLocalDate(),
                startMin = startMin,
                endMin = endMin,
                estimatedMinutes = item.estimatedMinutes.takeIf { it > 0 } ?: (endMin - startMin),
                domain = item.domain,
                recoveryMinutes = item.recoveryMinutes.coerceAtLeast(0),
                intensityLevel = TaskIntensity.fromName(item.intensityLevel),
            )
        }

        return WindowExtractor.extract(
            logicalDate = today,
            nowMin = nowMin,
            horizonDays = horizonDays,
            routineBusyWindows = routineBusy,
            adHocBusyWindows = adHocBusy,
            externalCalendarBusy = externalBusy,
            allDayPolicy = AllDayBlockPolicy.BANNER_NON_BLOCKING,
            sleepWindow = sleepWindow,
            lockedOccupancies = lockedOccupancies,
        )
    }
    // endregion

    // region Unified Command Bus Actions (Zero coerceIn(1, 5) on one-tap flows)
    suspend fun completePlanItemOneTap(
        itemId: String,
        expectedVersion: Int,
        actualMinutes: Int? = null,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.CompletePlanItem(
            operationId = operationId,
            itemId = itemId,
            expectedVersion = expectedVersion,
            actualMinutes = actualMinutes,
            difficulty = null,
            energy = null,
        ),
    )

    suspend fun partialPlanItem(
        itemId: String,
        expectedVersion: Int,
        actualMinutes: Int,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.PartialPlanItem(
            operationId = operationId,
            itemId = itemId,
            expectedVersion = expectedVersion,
            actualMinutes = actualMinutes,
            difficulty = null,
            energy = null,
        ),
    )

    suspend fun skipPlanItem(
        itemId: String,
        expectedVersion: Int,
        deferralReason: String? = null,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.SkipPlanItem(
            operationId = operationId,
            itemId = itemId,
            expectedVersion = expectedVersion,
            deferralReason = deferralReason,
        ),
    )

    suspend fun postponePlanItem(
        itemId: String,
        expectedVersion: Int,
        newStartAtEpochMs: Long? = null,
        newEndAtEpochMs: Long? = null,
        deferralReason: String? = null,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.PostponePlanItem(
            operationId = operationId,
            itemId = itemId,
            expectedVersion = expectedVersion,
            newStartAtEpochMs = newStartAtEpochMs,
            newEndAtEpochMs = newEndAtEpochMs,
            deferralReason = deferralReason,
        ),
    )

    suspend fun attachDeferralReason(
        ledgerOperationId: String,
        reason: String?,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.AttachDeferralReason(
            operationId = operationId,
            ledgerOperationId = ledgerOperationId,
            deferralReason = reason,
        ),
    )

    suspend fun undoAction(
        targetOperationId: String,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.UndoAction(
            operationId = operationId,
            targetOperationId = targetOperationId,
        ),
    )

    suspend fun deletePlanItem(
        itemId: String,
        expectedVersion: Int,
        operationId: String = UUID.randomUUID().toString(),
    ): CommandResult = commandExecutor.execute(
        MutationCommand.DeletePlanItem(
            operationId = operationId,
            itemId = itemId,
            expectedVersion = expectedVersion,
        ),
    )

    suspend fun createManualPlanItem(
        title: String,
        domain: String,
        startAtEpochMs: Long,
        endAtEpochMs: Long,
        priority: Int = 3,
        commitmentId: String? = null,
        splittable: Boolean = false,
        isLocked: Boolean = false,
        intensityLevel: String = "light",
        energy: String = "medium",
        reminderMinutes: List<Int> = listOf(15),
        description: String = "",
    ): PlanItemEntity {
        require(title.isNotBlank()) { "请输入事项标题" }
        require(endAtEpochMs > startAtEpochMs) { "结束时间必须晚于开始时间" }
        val zoneId = ZoneId.systemDefault()
        val logicalDate = Instant.ofEpochMilli(startAtEpochMs).atZone(zoneId).toLocalDate()
        val weekKey = CommitmentLedgerEngine.weekKeyOf(logicalDate)
        val planId = dao.getPlans().firstOrNull()?.id ?: localPlanIdForWeek(weekKey)
        val nowMs = System.currentTimeMillis()
        val estimatedMinutes = maxOf(15, ((endAtEpochMs - startAtEpochMs) / 60_000L).toInt())
        val item = PlanItemEntity(
            id = "manual-${UUID.randomUUID()}",
            planId = planId,
            domain = domain.ifBlank { "life" },
            title = title.trim(),
            description = description.trim(),
            startAt = startAtEpochMs,
            endAt = endAtEpochMs,
            priority = priority.coerceIn(1, 5),
            energy = energy,
            estimatedCost = 0.0,
            goalIdsJson = "[]",
            reminderMinutesJson = gson.toJson(reminderMinutes.filter { it in 0..1_440 }.distinct()),
            safetyTagsJson = "[]",
            status = PlanItemStatus.PLANNED,
            commitmentId = commitmentId,
            estimatedMinutes = estimatedMinutes,
            intensityLevel = intensityLevel,
            splittable = splittable,
            minChunkMinutes = 25,
            setupCommuteMinutes = 0,
            recoveryMinutes = 0,
            isLocked = isLocked,
            postponeCount = 0,
            dependsOnJson = "[]",
            version = 1,
            updatedAt = nowMs,
        )
        database.withTransaction {
            if (dao.getPlanById(planId) == null) {
                val periodStart = logicalDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val periodEnd = logicalDate.plusDays(7).atStartOfDay(zoneId).toInstant().toEpochMilli()
                dao.savePlan(
                    PlanEntity(
                        id = planId,
                        title = "本地动态日程",
                        periodStart = periodStart,
                        periodEnd = periodEnd,
                        status = "confirmed",
                        riskLevel = "normal",
                        riskMessage = "",
                        summary = "本地手动添加与动态重排日程",
                        createdAt = nowMs,
                    ),
                )
            }
            dao.upsertPlanItem(item)
            dao.upsertSyncOutboxEntries(
                listOf(
                    MutationCommandExecutor.newOutboxEntry(
                        targetType = OutboxTargetType.CALENDAR,
                        planItemId = item.id,
                        itemVersion = item.version,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    ),
                    MutationCommandExecutor.newOutboxEntry(
                        targetType = OutboxTargetType.REMINDER,
                        planItemId = item.id,
                        itemVersion = item.version,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    ),
                ),
            )
        }
        runCatching { outboxReconciler.reconcilePending(includePermissionRetries = false) }
        return item
    }
    // endregion

    // region Lifecycle Housekeeping (Monday Rollover + Fresh Start + Outbox Catch-Up)
    suspend fun runStartupHousekeeping(
        today: LocalDate = LocalDate.now(),
    ): StartupHousekeepingResult {
        val zoneId = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(HOUSEKEEPING_PREFS_NAME, Context.MODE_PRIVATE)
        val previousActiveDate = prefs.getString(KEY_LAST_ACTIVE_DATE, null)
            ?.let { raw -> runCatching { LocalDate.parse(raw) }.getOrNull() }
        val targetWeekKey = CommitmentLedgerEngine.weekKeyOf(today)

        // 1. Monday weekly quota rollover (idempotent)
        val rolledOver = CommitmentRolloverService.planRollover(
            existingCommitments = dao.getCommitments(),
            targetWeekKey = targetWeekKey,
            nowEpochMs = nowMs,
        )
        if (rolledOver.isNotEmpty()) {
            dao.upsertCommitments(rolledOver)
        }

        // 2. Fresh Start quiet shelving when inactive >= 3 days (zero guilt / zero skip penalty)
        val freshStart = FreshStartService.evaluate(
            lastActiveDate = previousActiveDate,
            today = today,
            planItems = dao.getPlanItems(),
            zoneId = zoneId,
            nowEpochMs = nowMs,
        )
        if (freshStart.triggered && freshStart.itemsToShelve.isNotEmpty()) {
            database.withTransaction {
                dao.updatePlanItems(freshStart.itemsToShelve)
                val outboxEntries = freshStart.itemsToShelve.flatMap { shelved ->
                    listOf(
                        MutationCommandExecutor.newOutboxEntry(
                            targetType = OutboxTargetType.CALENDAR,
                            planItemId = shelved.id,
                            itemVersion = shelved.version,
                            desiredAction = OutboxDesiredAction.DELETE,
                            nowMs = nowMs,
                        ),
                        MutationCommandExecutor.newOutboxEntry(
                            targetType = OutboxTargetType.REMINDER,
                            planItemId = shelved.id,
                            itemVersion = shelved.version,
                            desiredAction = OutboxDesiredAction.DELETE,
                            nowMs = nowMs,
                        ),
                    )
                }
                dao.upsertSyncOutboxEntries(outboxEntries)
            }
        }

        // 3. Record today as latest active date
        if (previousActiveDate == null || today.isAfter(previousActiveDate)) {
            prefs.edit().putString(KEY_LAST_ACTIVE_DATE, today.toString()).apply()
        }

        // 4. Reconcile pending outbox items
        val outboxSummary = runCatching {
            outboxReconciler.reconcilePending(includePermissionRetries = false)
        }.getOrDefault(OutboxReconcileSummary.EMPTY)

        return StartupHousekeepingResult(
            today = today,
            previousActiveDate = previousActiveDate,
            targetWeekKey = targetWeekKey,
            rolledOverCommitments = rolledOver,
            freshStart = freshStart,
            outboxSummary = outboxSummary,
        )
    }

    suspend fun restoreShelvedPlanItem(
        itemId: String,
        today: LocalDate = LocalDate.now(),
    ): PlanItemEntity? {
        val item = dao.getPlanItemById(itemId) ?: return null
        if (item.status != PlanItemStatus.SHELVED) return null

        val zoneId = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val durationMs = (item.endAt - item.startAt)
            .takeIf { it > 0L }
            ?: (item.estimatedMinutes.coerceAtLeast(15) * 60_000L)
        val dayEndMs = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val newStartMs = if (item.startAt > nowMs) {
            item.startAt
        } else {
            val candidate = nowMs + 30 * 60_000L
            minOf(candidate, (dayEndMs - durationMs).coerceAtLeast(nowMs + 5 * 60_000L))
        }
        val newEndMs = maxOf(newStartMs + 15 * 60_000L, minOf(newStartMs + durationMs, dayEndMs))

        val restored = item.copy(
            startAt = newStartMs,
            endAt = newEndMs,
            status = PlanItemStatus.PLANNED,
            version = item.version + 1,
            updatedAt = nowMs,
        )
        database.withTransaction {
            dao.updatePlanItem(restored)
            dao.upsertSyncOutboxEntries(
                listOf(
                    MutationCommandExecutor.newOutboxEntry(
                        targetType = OutboxTargetType.CALENDAR,
                        planItemId = restored.id,
                        itemVersion = restored.version,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    ),
                    MutationCommandExecutor.newOutboxEntry(
                        targetType = OutboxTargetType.REMINDER,
                        planItemId = restored.id,
                        itemVersion = restored.version,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    ),
                ),
            )
        }
        runCatching { outboxReconciler.reconcilePending(includePermissionRetries = false) }
        return restored
    }
    // endregion

    // region OriginOS Mutually-Exclusive Reminder Dual-Insurance & Outbox Reconciliation
    fun reminderDeliveryMode(): ReminderDeliveryMode =
        exactReminderScheduler.resolveDeliveryMode(isCalendarFallbackPreferred())

    fun isCalendarFallbackPreferred(): Boolean =
        ExactReminderScheduler.isCalendarFallbackPreferred(context)

    suspend fun setCalendarFallbackPreferred(enabled: Boolean): OutboxReconcileSummary {
        ExactReminderScheduler.setCalendarFallbackPreferred(context, enabled)
        val nowMs = System.currentTimeMillis()
        val allItems = dao.getPlanItems()
        // Immediately enforce mutual exclusion on local AlarmManager:
        // enabled == true cancels all local alarms; enabled == false re-schedules future alarms.
        exactReminderScheduler.rescheduleAll(
            items = allItems,
            userPreferCalendarFallback = enabled,
        )
        val futurePlanned = allItems.filter {
            it.status == PlanItemStatus.PLANNED && it.endAt > nowMs
        }
        if (futurePlanned.isNotEmpty()) {
            val outboxEntries = futurePlanned.flatMap { item ->
                listOf(
                    MutationCommandExecutor.newOutboxEntry(
                        targetType = OutboxTargetType.CALENDAR,
                        planItemId = item.id,
                        itemVersion = item.version,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    ),
                    MutationCommandExecutor.newOutboxEntry(
                        targetType = OutboxTargetType.REMINDER,
                        planItemId = item.id,
                        itemVersion = item.version,
                        desiredAction = OutboxDesiredAction.UPSERT,
                        nowMs = nowMs,
                    ),
                )
            }
            dao.upsertSyncOutboxEntries(outboxEntries)
        }
        return outboxReconciler.reconcilePending(includePermissionRetries = true)
    }

    suspend fun retryOutboxReconciliation(): OutboxReconcileSummary =
        outboxReconciler.reconcilePending(includePermissionRetries = true)

    suspend fun rescheduleExactRemindersAfterSystemEvent(): BatchReminderRescheduleResult {
        val allItems = dao.getPlanItems()
        val preferFallback = isCalendarFallbackPreferred()
        val result = exactReminderScheduler.rescheduleAll(
            items = allItems,
            userPreferCalendarFallback = preferFallback,
        )
        runCatching { outboxReconciler.reconcilePending(includePermissionRetries = true) }
        return result
    }

    fun createExactAlarmSettingsIntent(): Intent =
        ExactReminderScheduler.createExactAlarmSettingsIntent(context)

    fun canScheduleExactAlarms(): Boolean = exactReminderScheduler.canScheduleExactAlarms()
    // endregion

    // region Stage 2: Trustworthy Health V2, Honest Step Interval, Daily Micro-Review & Bayesian Calibration
    suspend fun saveQuickSleepAndSteps(
        logicalDate: LocalDate,
        sleepHours: Double?,
        steps: Double?,
        source: String = QUICK_DAILY_HEALTH_SOURCE,
    ): List<String> {
        require(sleepHours != null || steps != null) { "请至少填写昨晚睡眠或步数中的一项" }
        val warnings = mutableListOf<String>()
        sleepHours?.let { hours ->
            val (_, warn) = saveHealthRecordV2(
                rawKind = HealthMetricKind.SLEEP,
                rawValue = hours,
                rawUnit = "h",
                measurementContext = HealthMeasurementContext.UNSPECIFIED,
                granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = logicalDate,
                source = source,
            )
            warn?.let(warnings::add)
        }
        steps?.let { count ->
            val (_, warn) = saveHealthRecordV2(
                rawKind = HealthMetricKind.STEPS,
                rawValue = count,
                rawUnit = "步",
                measurementContext = HealthMeasurementContext.UNSPECIFIED,
                granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = logicalDate,
                source = source,
            )
            warn?.let(warnings::add)
        }
        return warnings
    }

    suspend fun saveHealthRecordV2(
        rawKind: String,
        rawValue: Double,
        rawUnit: String?,
        measurementContext: String = HealthMeasurementContext.UNSPECIFIED,
        granularity: String = HealthGranularity.INSTANT,
        logicalDate: LocalDate = LocalDate.now(),
        measurementGroupId: String? = null,
        source: String = "manual",
        forceConfirmOutlier: Boolean = false,
        rawSourceExcerpt: String = "",
    ): Pair<HealthRecordV2Entity, String?> {
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val observedMs = if (logicalDate == LocalDate.now(zone)) {
            nowMs
        } else {
            logicalDate.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
        }
        val kind = HealthMetricKind.normalizeKind(rawKind)
        val existingAll = dao.getActiveHealthRecordsV2().map { it.toDomain() }
        val sameKindRecent = existingAll.filter { it.kind == kind }

        val normalized = HealthNormalizationPolicy.normalize(
            rawKind = kind,
            rawValue = rawValue,
            rawUnit = rawUnit,
            measurementContext = measurementContext,
            recentConfirmedSameKind = sameKindRecent,
            observedAtMs = observedMs,
            forceConfirmedOutlier = forceConfirmOutlier,
        )

        val entity = HealthRecordV2Entity(
            id = "hr2-${UUID.randomUUID()}",
            kind = normalized.kind,
            measurementGroupId = measurementGroupId,
            rawValue = normalized.rawValue,
            rawUnit = normalized.rawUnit,
            canonicalValue = normalized.canonicalValue,
            canonicalUnit = normalized.canonicalUnit,
            measurementContext = normalized.measurementContext,
            granularity = granularity,
            logicalDate = logicalDate.toString(),
            observedStartAt = if (granularity == HealthGranularity.DAILY_TOTAL) {
                logicalDate.atStartOfDay(zone).toInstant().toEpochMilli()
            } else {
                observedMs
            },
            observedEndAt = observedMs,
            recordedAt = nowMs,
            timezone = zone.id,
            source = source,
            verificationState = normalized.verificationState,
            rawSourceExcerpt = rawSourceExcerpt,
        )

        val toSupersede = HealthNormalizationPolicy.findRecordsToSupersede(
            existing = existingAll,
            incoming = entity.toDomain(),
        )
        database.withTransaction {
            if (toSupersede.isNotEmpty()) {
                dao.markHealthRecordsV2Superseded(toSupersede)
            }
            dao.upsertHealthRecordV2(entity)
        }
        backupPreferences.recordDataWrite(nowMs)
        return entity to normalized.warningMessage
    }

    suspend fun saveBloodPressurePair(
        systolic: Double,
        diastolic: Double,
        logicalDate: LocalDate = LocalDate.now(),
        measurementContext: String = HealthMeasurementContext.RESTING,
        source: String = "manual",
    ): List<String> {
        val groupId = "bp-${UUID.randomUUID()}"
        val warnings = mutableListOf<String>()
        saveHealthRecordV2(
            rawKind = HealthMetricKind.BP_SYSTOLIC,
            rawValue = systolic,
            rawUnit = "mmHg",
            measurementContext = measurementContext,
            granularity = HealthGranularity.INSTANT,
            logicalDate = logicalDate,
            measurementGroupId = groupId,
            source = source,
        ).second?.let(warnings::add)
        saveHealthRecordV2(
            rawKind = HealthMetricKind.BP_DIASTOLIC,
            rawValue = diastolic,
            rawUnit = "mmHg",
            measurementContext = measurementContext,
            granularity = HealthGranularity.INSTANT,
            logicalDate = logicalDate,
            measurementGroupId = groupId,
            source = source,
        ).second?.let(warnings::add)
        return warnings
    }

    suspend fun confirmHealthRecordV2Unit(recordId: String, confirmedUnit: String): String? {
        val existing = dao.getHealthRecordV2ById(recordId) ?: error("记录不存在")
        val normalized = HealthNormalizationPolicy.normalize(
            rawKind = existing.kind,
            rawValue = existing.rawValue,
            rawUnit = confirmedUnit,
            measurementContext = existing.measurementContext,
            observedAtMs = existing.observedEndAt,
        )
        require(normalized.canonicalValue != null) { "无法识别所选单位：$confirmedUnit" }
        dao.upsertHealthRecordV2(
            existing.copy(
                rawUnit = normalized.rawUnit,
                canonicalValue = normalized.canonicalValue,
                canonicalUnit = normalized.canonicalUnit,
                verificationState = normalized.verificationState,
                recordedAt = System.currentTimeMillis(),
            ),
        )
        backupPreferences.recordDataWrite()
        return normalized.warningMessage
    }

    suspend fun confirmHealthRecordV2Outlier(recordId: String) {
        val existing = dao.getHealthRecordV2ById(recordId) ?: error("记录不存在")
        require(existing.canonicalValue != null) { "请先确认单位" }
        dao.upsertHealthRecordV2(
            existing.copy(
                verificationState = HealthVerificationState.CONFIRMED,
                recordedAt = System.currentTimeMillis(),
            ),
        )
        backupPreferences.recordDataWrite()
    }

    suspend fun updateHealthRecordV2(
        recordId: String,
        newRawValue: Double,
        newRawUnit: String,
        newContext: String,
        newLogicalDate: LocalDate,
    ): String? {
        val existing = dao.getHealthRecordV2ById(recordId) ?: error("记录不存在")
        val normalized = HealthNormalizationPolicy.normalize(
            rawKind = existing.kind,
            rawValue = newRawValue,
            rawUnit = newRawUnit,
            measurementContext = newContext,
            observedAtMs = existing.observedEndAt,
        )
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val newObsMs = if (newLogicalDate.toString() == existing.logicalDate) {
            existing.observedEndAt
        } else {
            newLogicalDate.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
        }
        dao.upsertHealthRecordV2(
            existing.copy(
                rawValue = normalized.rawValue,
                rawUnit = normalized.rawUnit,
                canonicalValue = normalized.canonicalValue,
                canonicalUnit = normalized.canonicalUnit,
                measurementContext = normalized.measurementContext,
                logicalDate = newLogicalDate.toString(),
                observedEndAt = newObsMs,
                recordedAt = nowMs,
                verificationState = normalized.verificationState,
            ),
        )
        backupPreferences.recordDataWrite(nowMs)
        return normalized.warningMessage
    }

    suspend fun deleteHealthRecordV2(recordId: String) {
        val existing = dao.getHealthRecordV2ById(recordId) ?: return
        val groupId = existing.measurementGroupId
        if (!groupId.isNullOrBlank()) {
            dao.deleteHealthRecordsV2ByGroupId(groupId)
        } else {
            dao.deleteHealthRecordV2ById(recordId)
        }
        backupPreferences.recordDataWrite()
    }

    suspend fun saveDailyReview(
        logicalDate: LocalDate,
        overallEnergy: String?,
        regimeTag: String,
        note: String,
    ) {
        val nowMs = System.currentTimeMillis()
        val dateStr = logicalDate.toString()
        val existing = dao.getDailyReviewByDate(dateStr)
        dao.upsertDailyReview(
            DailyReviewEntity(
                logicalDate = dateStr,
                overallEnergy = DailyEnergyLevel.normalizeNullable(overallEnergy),
                regimeTag = regimeTag.trim().uppercase().ifBlank { DailyRegimeTag.NORMAL },
                note = note.trim(),
                createdAt = existing?.createdAt ?: nowMs,
                updatedAt = nowMs,
            ),
        )
        backupPreferences.recordDataWrite(nowMs)
    }

    suspend fun markAnomalyRegimeRange(
        startDate: LocalDate,
        endDate: LocalDate,
        regimeTag: String,
    ) {
        val nowMs = System.currentTimeMillis()
        var cursor = startDate
        val entries = mutableListOf<DailyReviewEntity>()
        while (!cursor.isAfter(endDate)) {
            val dateStr = cursor.toString()
            val existing = dao.getDailyReviewByDate(dateStr)
            entries += DailyReviewEntity(
                logicalDate = dateStr,
                overallEnergy = existing?.overallEnergy,
                regimeTag = regimeTag,
                note = existing?.note.orEmpty(),
                createdAt = existing?.createdAt ?: nowMs,
                updatedAt = nowMs,
            )
            cursor = cursor.plusDays(1)
        }
        if (entries.isNotEmpty()) {
            dao.upsertDailyReviews(entries)
            backupPreferences.recordDataWrite(nowMs)
        }
    }

    suspend fun evaluateCalibration(
        today: LocalDate = LocalDate.now(),
        persistStats: Boolean = true,
    ): CalibrationReport {
        val zone = ZoneId.systemDefault()
        val ledger = dao.getCompletionLedger()
        val planItems = dao.getPlanItems()
        val planItemById = planItems.associateBy { it.id }
        val commitments = dao.getCommitments()
        val commitmentById = commitments.associateBy { it.id }
        val goals = dao.getGoals()
        val reviews = dao.getDailyReviews().mapNotNull { it.toDomainOrNull() }
        val healthV2 = dao.getActiveHealthRecordsV2().map { it.toDomain() }
        val existingStats = dao.getCalibrationStats()
        val resetCutoffs = existingStats
            .filter { it.isUserReset }
            .associate { it.statKey to it.lastComputedAt }

        val observations = ledger.mapNotNull { entry ->
            val item = planItemById[entry.planItemId]
            val effectiveDate = runCatching { LocalDate.parse(entry.effectiveDate) }.getOrNull()
                ?: Instant.ofEpochMilli(entry.createdAt).atZone(zone).toLocalDate()
            val startMin = item?.let {
                val z = Instant.ofEpochMilli(it.startAt).atZone(zone)
                z.hour * 60 + z.minute
            } ?: Instant.ofEpochMilli(entry.createdAt).atZone(zone).let { it.hour * 60 + it.minute }
            val commitment = entry.commitmentId?.let { commitmentById[it] }
            CalibrationObservation(
                operationId = entry.operationId,
                planItemId = entry.planItemId,
                commitmentId = entry.commitmentId,
                goalId = commitment?.goalId,
                domain = item?.domain ?: commitment?.domain ?: "general",
                actionType = entry.actionType,
                estimatedMinutes = item?.estimatedMinutes?.takeIf { it > 0 }
                    ?: commitment?.defaultDurationMinutes?.takeIf { it > 0 }
                    ?: 30,
                actualMinutes = entry.actualMinutes,
                slot = SlotPreference.fromMinuteOfDay(startMin),
                energyDemand = item?.energy ?: commitment?.energyDemand ?: "medium",
                effectiveDate = effectiveDate,
                deferralReason = entry.deferralReason,
                difficulty = entry.difficulty,
                energy = entry.energy,
                createdAtMs = entry.createdAt,
                isRevoked = entry.revokedByOperationId != null,
            )
        }

        val profile = dao.getProfile()
        val wakingFreeEstimateMin = ((24.0 - (profile?.sleepHours ?: 8.0)) * 60.0 * 0.65).toInt().coerceIn(240, 840)
        val dailyLoads = planItems
            .filter { it.status != PlanItemStatus.DELETED && it.status != PlanItemStatus.SHELVED }
            .groupBy { Instant.ofEpochMilli(it.startAt).atZone(zone).toLocalDate() }
            .map { (date, items) ->
                val plannedMins = items.sumOf { it.estimatedMinutes.coerceAtLeast(15) }
                val dateObs = observations.filter { !it.isRevoked && it.effectiveDate == date }
                val completedMins = dateObs
                    .filter { it.actionType == "COMPLETE" || it.actionType == "PARTIAL" }
                    .sumOf { it.actualMinutes ?: it.estimatedMinutes }
                val forcedPostpones = dateObs.count { it.actionType == "POSTPONE" || it.actionType == "SKIP" }
                DailyLoadObservation(
                    logicalDate = date,
                    plannedMinutes = plannedMins,
                    wakingFreeMinutes = wakingFreeEstimateMin,
                    completedMinutes = completedMins,
                    forcedPostponeCount = forcedPostpones,
                    totalActionCount = dateObs.size,
                )
            }

        val goalDeclarations = goals.map { g ->
            GoalDeclaration(
                goalId = g.id,
                domain = g.domain,
                title = g.title,
                declaredPriority = g.priority,
                status = g.status,
            )
        }

        val nowMs = System.currentTimeMillis()
        val report = BayesianCalibrationEngine.evaluate(
            observations = observations,
            dailyReviews = reviews,
            dailyLoads = dailyLoads,
            healthMeasurements = healthV2,
            goals = goalDeclarations,
            resetCutoffs = resetCutoffs,
            today = today,
            nowEpochMs = nowMs,
        )

        if (persistStats && report.persistedStats.isNotEmpty()) {
            // Preserve user reset markers cleanly when refreshing non-reset stats
            val toPersist = report.persistedStats.filterNot { it.statKey in resetCutoffs }.map { it.toEntity() }
            if (toPersist.isNotEmpty()) {
                dao.upsertCalibrationStats(toPersist)
            }
        }
        return report
    }

    suspend fun resetCalibrationCategory(statKey: String, statType: String) {
        val nowMs = System.currentTimeMillis()
        dao.upsertCalibrationStat(
            CalibrationStatEntity(
                statKey = statKey,
                statType = statType,
                posteriorValue = if (statType == "DURATION_RATIO") BayesianCalibrationEngine.COLD_START_PRIOR_RATIO else 0.0,
                effectiveSampleSize = 0.0,
                censoredCount = 0,
                lastComputedAt = nowMs,
                isUserReset = true,
            ),
        )
        backupPreferences.recordDataWrite(nowMs)
    }

    fun readSafBackupState(): SafBackupTreeState = backupPreferences.readSafState()

    fun saveSafBackupTree(uri: Uri) = backupPreferences.saveSafTreeUri(uri)

    fun clearSafBackupTree() = backupPreferences.clearSafTreeUri()

    fun isCalendarMaskSensitiveEnabled(): Boolean = backupPreferences.isCalendarMaskSensitiveEnabled()

    fun setCalendarMaskSensitiveEnabled(enabled: Boolean) =
        backupPreferences.setCalendarMaskSensitiveEnabled(enabled)

    fun createBatteryOptimizationSettingsIntent(): Intent =
        backupPreferences.createBatteryOptimizationSettingsIntent()

    fun createAppDetailsSettingsIntent(): Intent =
        backupPreferences.createAppDetailsSettingsIntent()

    fun collectOriginOsDiagnostics(): OriginOsHealthDiagnostics {
        val notifGranted = if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return OriginOsHealthDiagnostics(
            ignoringBatteryOptimizations = backupPreferences.isIgnoringBatteryOptimizations(),
            exactAlarmAllowed = exactReminderScheduler.canScheduleExactAlarms(),
            calendarPermissionGranted = calendar.hasReadPermission() && calendar.hasWritePermission(),
            notificationPermissionGranted = notifGranted,
            deviceManufacturer = LocalBackupPreferences.deviceManufacturer(),
        )
    }

    suspend fun exportPayloadV2(): BackupPayloadV2 = database.withTransaction {
        BackupPayloadV2(
            version = BackupPayloadV2.CURRENT_VERSION,
            exportedAt = System.currentTimeMillis(),
            profile = dao.getProfile()?.let(UserProfileSnapshot::from),
            healthRecords = dao.getHealthRecords()
                .filterNot { it.source == OnDeviceStepSnapshot.SOURCE }
                .map(LegacyHealthRecordSnapshot::from),
            healthRecordsV2 = dao.getAllHealthRecordsV2()
                .filterNot {
                    it.source == OnDeviceStepSnapshot.SOURCE ||
                        it.granularity == HealthGranularity.SINCE_BOOT_DELTA
                }
                .map(HealthRecordV2Snapshot::from),
            medications = dao.getMedications().map(MedicationSnapshot::from),
            goals = dao.getGoals().map(LifeGoalSnapshot::from),
            constraints = dao.getConstraints().map(ConstraintSnapshot::from),
            plans = dao.getPlans().map(PlanSnapshot::from),
            planItems = dao.getPlanItems().map(PlanItemSnapshot::from),
            checkIns = dao.getCheckIns().map(CheckInSnapshot::from),
            riskAlerts = dao.getRiskAlerts().map(RiskAlertSnapshot::from),
            commitments = dao.getCommitments().map(CommitmentSnapshot::from),
            completionLedger = dao.getCompletionLedger().map(CompletionLedgerSnapshot::from),
            routineBusyTemplates = dao.getRoutineBusyTemplates().map(RoutineBusyTemplateSnapshot::from),
            adHocBusyBlocks = dao.getAdHocBusyBlocks().map(AdHocBusyBlockSnapshot::from),
            actionReceipts = dao.getRecentActionReceipts(500).map(ActionReceiptSnapshot::from),
            dailyReviews = dao.getDailyReviews().map(DailyReviewSnapshot::from),
            calibrationStats = dao.getCalibrationStats().map(CalibrationStatSnapshotDto::from),
            consentReceipts = dao.getConsentReceipts().map(AiConsentReceiptSnapshot::from),
            backupManifests = dao.getBackupManifests().map(BackupManifestSnapshot::from),
        )
    }

    suspend fun exportEncryptedLhpEncToUri(uri: Uri, password: CharArray) {
        try {
            val payload = exportPayloadV2()
            val (encoded, envelope) = BackupV2Codec.encryptToLhpEnc(payload, password)
            withContext(Dispatchers.IO) {
                backupPreferences.writeTextToUri(uri, encoded)
            }
            val nowMs = System.currentTimeMillis()
            dao.saveBackupManifest(
                BackupManifestEntity(
                    id = UUID.randomUUID().toString(),
                    createdAt = nowMs,
                    sha256 = envelope.sha256,
                    serverReceiptId = "local-saf-file",
                    status = "exported_lhpenc",
                ),
            )
            backupPreferences.recordSuccessfulBackup(nowMs)
        } finally {
            password.fill('\u0000')
        }
    }

    suspend fun exportEncryptedLhpEncToSafTree(password: CharArray): String {
        try {
            val payload = exportPayloadV2()
            val (encoded, envelope) = BackupV2Codec.encryptToLhpEnc(payload, password)
            val nowMs = System.currentTimeMillis()
            val fileName = withContext(Dispatchers.IO) {
                backupPreferences.writeRollingBackupToSafTree(encoded, nowMs)
            }
            dao.saveBackupManifest(
                BackupManifestEntity(
                    id = UUID.randomUUID().toString(),
                    createdAt = nowMs,
                    sha256 = envelope.sha256,
                    serverReceiptId = "saf-tree:$fileName",
                    status = "exported_lhpenc_rolling",
                ),
            )
            return fileName
        } finally {
            password.fill('\u0000')
        }
    }

    suspend fun restoreFromLhpEncUri(uri: Uri, password: CharArray): PlanIntegrationResult {
        try {
            val rawText = withContext(Dispatchers.IO) {
                backupPreferences.readTextFromUri(uri)
            }
            // Sandbox decrypt + schema/FK validation BEFORE touching Room (T14)
            val validated = BackupV2Codec.decryptAndValidateInSandbox(rawText, password)
            return restoreValidatedBundle(validated)
        } finally {
            password.fill('\u0000')
        }
    }

    suspend fun restoreValidatedBundle(bundle: ValidatedRestoreBundle): PlanIntegrationResult {
        val oldPlanItemIds = dao.getPlanItems().map { it.id }
        val oldCalendarLinks = dao.getCalendarLinks()
        database.withTransaction {
            // Clear Stage 2 + Stage 1 + legacy tables strictly child-before-parent
            dao.clearStepAnchors()
            dao.clearCalibrationStats()
            dao.clearDailyReviews()
            dao.clearHealthRecordsV2()
            dao.clearSyncOutbox()
            dao.clearActionReceipts()
            dao.clearCompletionLedger()
            dao.clearCommitments()
            dao.clearRoutineBusyTemplates()
            dao.clearAdHocBusyBlocks()
            dao.clearCheckIns()
            dao.clearPlanItems()
            dao.clearPlans()
            dao.clearGoals()
            dao.clearMedications()
            dao.clearHealthRecords()
            dao.clearConstraints()
            dao.clearRiskAlerts()
            dao.clearCalendarLinks()
            dao.clearConsentReceipts()
            dao.clearBackupManifests()
            dao.clearProfile()

            // Restore parents before children
            bundle.profile?.let { dao.saveProfile(it) }
            if (bundle.healthRecords.isNotEmpty()) dao.saveHealthRecords(bundle.healthRecords)
            if (bundle.healthRecordsV2.isNotEmpty()) dao.upsertHealthRecordsV2(bundle.healthRecordsV2)
            if (bundle.medications.isNotEmpty()) dao.saveMedications(bundle.medications)
            if (bundle.goals.isNotEmpty()) dao.saveGoals(bundle.goals)
            if (bundle.constraints.isNotEmpty()) dao.saveConstraints(bundle.constraints)
            if (bundle.plans.isNotEmpty()) dao.savePlans(bundle.plans)
            if (bundle.commitments.isNotEmpty()) dao.upsertCommitments(bundle.commitments)
            if (bundle.planItems.isNotEmpty()) dao.savePlanItems(bundle.planItems)
            if (bundle.completionLedger.isNotEmpty()) dao.insertCompletionLedgerEntries(bundle.completionLedger)
            if (bundle.routineBusyTemplates.isNotEmpty()) dao.upsertRoutineBusyTemplates(bundle.routineBusyTemplates)
            if (bundle.adHocBusyBlocks.isNotEmpty()) dao.upsertAdHocBusyBlocks(bundle.adHocBusyBlocks)
            if (bundle.actionReceipts.isNotEmpty()) dao.insertActionReceipts(bundle.actionReceipts)
            if (bundle.dailyReviews.isNotEmpty()) dao.upsertDailyReviews(bundle.dailyReviews)
            if (bundle.calibrationStats.isNotEmpty()) dao.upsertCalibrationStats(bundle.calibrationStats)
            if (bundle.checkIns.isNotEmpty()) dao.saveCheckIns(bundle.checkIns)
            if (bundle.riskAlerts.isNotEmpty()) dao.saveRiskAlerts(bundle.riskAlerts)
            if (bundle.consentReceipts.isNotEmpty()) dao.saveConsentReceipts(bundle.consentReceipts)
            if (bundle.backupManifests.isNotEmpty()) dao.saveBackupManifests(bundle.backupManifests)
        }
        backupPreferences.recordDataWrite()
        return reconcilePlanIntegrations(
            items = bundle.planItems,
            oldPlanItemIds = oldPlanItemIds,
            oldCalendarLinks = oldCalendarLinks,
            replaceStoredLinks = true,
        )
    }
    // endregion

    // region Health & Companion (Backwards Compatible)
    suspend fun saveManualHealth(kind: String, value: Double, unit: String) {
        saveManualHealthRecords(listOf(ManualHealthValue(kind, value, unit)))
    }

    suspend fun saveManualHealthRecords(
        values: List<ManualHealthValue>,
        source: String = "manual",
        logicalDate: LocalDate = LocalDate.now(),
    ) {
        require(values.isNotEmpty()) { "至少需要一项健康记录" }
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val observedAt = if (logicalDate == LocalDate.now(zone)) {
            nowMs
        } else {
            logicalDate.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
        }
        val records = values.map { value ->
            HealthRecordEntity(
                id = manualHealthRecordId(source, value.kind, observedAt),
                kind = value.kind,
                value = value.value,
                unit = value.unit,
                observedAt = observedAt,
                source = source,
            )
        }
        val dayStart = logicalDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = logicalDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        database.withTransaction {
            if (source == IQOO_WATCH_DAILY_SOURCE) {
                values.map(ManualHealthValue::kind).distinct().forEach { kind ->
                    dao.deleteHealthRecordsForDay(source, kind, dayStart, dayEnd)
                }
            }
            dao.saveHealthRecords(records)
        }
        // Mirror cleanly into authoritative `health_records_v2` with unit normalization & X6 overwrite semantics
        val granularity = if (source == IQOO_WATCH_DAILY_SOURCE) {
            HealthGranularity.DAILY_TOTAL
        } else {
            HealthGranularity.INSTANT
        }
        values.forEach { item ->
            saveHealthRecordV2(
                rawKind = item.kind,
                rawValue = item.value,
                rawUnit = item.unit,
                measurementContext = if (HealthMetricKind.normalizeKind(item.kind) == HealthMetricKind.RESTING_HEART_RATE) {
                    HealthMeasurementContext.RESTING
                } else {
                    HealthMeasurementContext.UNSPECIFIED
                },
                granularity = granularity,
                logicalDate = logicalDate,
                source = source,
            )
        }
    }

    suspend fun syncHealthConnect(): com.project011.lifehealthplanner.health.HealthSyncResult {
        val v2Result = healthConnect.readRecentV2()
        val existingAll = dao.getActiveHealthRecordsV2().map { it.toDomain() }
        val toSupersede = mutableListOf<String>()
        v2Result.v2Records.forEach { incoming ->
            toSupersede += HealthNormalizationPolicy.findRecordsToSupersede(existingAll, incoming.toDomain())
        }
        database.withTransaction {
            if (v2Result.legacyResult.records.isNotEmpty()) {
                dao.saveHealthRecords(v2Result.legacyResult.records)
            }
            if (toSupersede.isNotEmpty()) {
                dao.markHealthRecordsV2Superseded(toSupersede.distinct())
            }
            if (v2Result.v2Records.isNotEmpty()) {
                dao.upsertHealthRecordsV2(v2Result.v2Records)
            }
        }
        if (v2Result.v2Records.isNotEmpty()) backupPreferences.recordDataWrite()
        return v2Result.legacyResult
    }

    /**
     * Reads the phone's hardware step counter using `BOOT_COUNT` + [StepIntervalTracker] for
     * information-theoretically honest interval reporting (T9).
     */
    suspend fun readOnDeviceStepsWithTracker(): StepObservationOutcome {
        val snapshot = healthConnect.readOnDeviceSteps()
        val zone = ZoneId.systemDefault()
        val todayStr = Instant.ofEpochMilli(snapshot.observedAtEpochMillis).atZone(zone).toLocalDate().toString()
        val bootCount = healthConnect.currentBootCount()
        val todayAnchor = dao.getStepAnchorByDate(todayStr)?.toDomain()
        val previousAnchor = dao.getLatestStepAnchorBefore(todayStr)?.toDomain()
        val outcome = StepIntervalTracker.recordSample(
            currentCounter = snapshot.stepsSinceBoot,
            currentBootCount = bootCount,
            observedAtMs = snapshot.observedAtEpochMillis,
            existingTodayAnchor = todayAnchor,
            previousDayAnchor = previousAnchor,
            zoneId = zone,
        )
        database.withTransaction {
            dao.upsertStepAnchor(outcome.updatedAnchor.toEntity())
            dao.saveHealthRecords(
                listOf(
                    HealthRecordEntity(
                        id = ON_DEVICE_STEP_RECORD_ID,
                        kind = "steps",
                        value = snapshot.stepsSinceBoot.toDouble(),
                        unit = "步",
                        observedAt = snapshot.observedAtEpochMillis,
                        source = snapshot.source,
                    ),
                ),
            )
            dao.upsertHealthRecordV2(
                HealthRecordV2Entity(
                    id = "$ON_DEVICE_STEP_RECORD_ID-$todayStr",
                    kind = HealthMetricKind.STEPS,
                    rawValue = outcome.observedDeltaToday.toDouble(),
                    rawUnit = "步",
                    canonicalValue = outcome.observedDeltaToday.toDouble(),
                    canonicalUnit = "步",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.SINCE_BOOT_DELTA,
                    logicalDate = todayStr,
                    observedStartAt = outcome.updatedAnchor.firstObservedAt,
                    observedEndAt = outcome.updatedAnchor.lastObservedAt,
                    recordedAt = snapshot.observedAtEpochMillis,
                    timezone = zone.id,
                    source = snapshot.source,
                    verificationState = HealthVerificationState.CONFIRMED,
                    rawSourceExcerpt = outcome.honestSummary,
                ),
            )
        }
        return outcome
    }

    suspend fun readOnDeviceSteps(): OnDeviceStepSnapshot {
        val outcome = readOnDeviceStepsWithTracker()
        return OnDeviceStepSnapshot(
            stepsSinceBoot = outcome.updatedAnchor.lastCounter,
            observedAtEpochMillis = outcome.updatedAnchor.lastObservedAt,
        )
    }

    fun healthPermissions() = healthConnect.permissions

    fun healthPermissionContract() = healthConnect.permissionContract()

    fun healthSdkStatus() = healthConnect.sdkStatus()

    suspend fun healthGrantedPermissionCount() = healthConnect.grantedPermissionCount()

    fun healthOnDeviceStepCountingAvailable() = healthConnect.onDeviceStepCountingAvailable()

    fun healthOnDeviceStepPermissionGranted() = healthConnect.onDeviceStepPermissionGranted()

    fun openHealthConnectManagement() = healthConnect.openManagement()

    suspend fun pair(serverUrl: String, code: String, deviceName: String) {
        val normalizedServerUrl = PairingLinkParser.normalizeServerUrl(serverUrl)
            ?: error("电脑地址无效，只能连接 HTTPS 的 Tailscale（ts.net）地址")
        val deviceId = securePreferences.getOrCreateDeviceId()
        val response = CompanionClient.unauthenticated(normalizedServerUrl).pair(
            PairCompleteRequestDto(code, deviceId, deviceName),
        )
        securePreferences.saveCompanion(normalizedServerUrl, response.token)
    }

    fun isPaired(): Boolean = securePreferences.credentials() != null

    fun companionServer(): String = securePreferences.credentials()?.serverUrl.orEmpty()

    suspend fun companionStatus(): StatusDto {
        val credentials = securePreferences.credentials() ?: error("尚未配对电脑")
        return CompanionClient.authenticated(credentials).status()
    }

    fun clearPairing() = securePreferences.clearCompanion()

    suspend fun requestAiPlan(
        focus: String,
        start: Instant,
        end: Instant,
        expectedProviderId: String,
    ): Pair<PlanDraftDto, PlanValidationResult> {
        val userRisk = assessUserRisk(focus)
        require(userRisk.level != RiskLevel.URGENT) {
            "${userRisk.message}，已停止发送健康数据并暂停普通计划"
        }
        val credentials = securePreferences.credentials() ?: error("尚未配对电脑")
        val client = CompanionClient.authenticated(credentials)
        val status = client.status()
        require(expectedProviderId.isNotBlank() && status.activeProvider == expectedProviderId) {
            "AI 提供商已变化，请刷新状态并重新确认数据接收方"
        }
        require(status.aiConfigured) { "${status.providerDisplayName} API 密钥尚未配置" }
        val contextSnapshot = buildAiContext(start, end)
        recordConsent("/ai/plan@${status.activeProvider}", contextSnapshot)
        val request = PlanRequestDto(
            context = contextSnapshot,
            periodStart = start.toString(),
            periodEnd = end.toString(),
            focus = focus,
        )
        val draft = client.createPlan(expectedProviderId, request)
        val validation = PlanValidator.validate(
            draft,
            start,
            end,
            contextSnapshot.busyBlocks,
            contextSnapshot.weeklyBudget,
            contextSnapshot.healthConstraints,
        )
        return draft to validation.withUserRisk(assessUserRisk(focus))
    }

    suspend fun requestChat(
        message: String,
        localSummary: String,
        expectedProviderId: String,
    ): ChatReplyDto {
        val credentials = securePreferences.credentials() ?: error("尚未配对电脑")
        val client = CompanionClient.authenticated(credentials)
        val status = client.status()
        require(expectedProviderId.isNotBlank() && status.activeProvider == expectedProviderId) {
            "AI 提供商已变化，请刷新状态并重新确认数据接收方"
        }
        require(status.aiConfigured) { "${status.providerDisplayName} API 密钥尚未配置" }
        val start = Instant.now()
        val contextSnapshot = buildAiContext(start, start.plus(7, ChronoUnit.DAYS))
        recordConsent("/ai/chat@${status.activeProvider}", contextSnapshot)
        return client.chat(
            expectedProviderId,
            ChatRequestDto(contextSnapshot, message, localSummary),
        )
    }

    suspend fun createOfflinePlan(start: Instant, end: Instant): PlanDraftDto {
        val activeGoals = dao.getGoals().filter { it.status == "active" }.sortedByDescending { it.priority }
        val templates = buildList {
            add(Triple("health", "轻松步行", 30L))
            activeGoals.take(2).forEach { goal -> add(Triple(goal.domain, goal.title, 45L)) }
            add(Triple("learning", "本周复盘", 30L))
        }
        val slots = OfflinePlanSchedule.create(
            periodStart = start,
            periodEnd = end,
            durationsMinutes = templates.map { it.third },
            zoneId = ZoneId.systemDefault(),
        )
        val items = slots.map { slot ->
            val (domain, title, _) = templates[slot.itemIndex]
            PlanItemDto(
                id = "offline-${UUID.randomUUID()}",
                domain = domain,
                title = title,
                description = "离线基础计划，可在确认前调整。",
                startAt = slot.start.toString(),
                endAt = slot.end.toString(),
                priority = if (domain == "health") 5 else 4,
                energy = "medium",
                estimatedCost = 0.0,
                goalIds = activeGoals.filter { it.title == title }.map { it.id },
                reminderMinutes = listOf(15),
                safetyTags = emptyList(),
            )
        }
        return PlanDraftDto(
            title = "离线基础计划",
            summary = "电脑或 AI 不可用时生成的本地基础安排。",
            rationale = listOf("优先保留健康活动", "按当前高优先级目标安排短时段"),
            riskLevel = "normal",
            riskMessage = "",
            items = items,
            reviewQuestions = listOf("这些安排是否符合你本周的精力？"),
        )
    }

    suspend fun validateDraft(
        draft: PlanDraftDto,
        start: Instant,
        end: Instant,
    ): PlanValidationResult {
        val profile = dao.getProfile()
        val busy = calendar.readBusyBlocks(start, end)
        val validation = PlanValidator.validate(
            draft,
            start,
            end,
            busy,
            profile?.weeklyBudget,
            profile?.let { parseStrings(it.conditionsJson) }.orEmpty(),
        )
        return validation.withUserRisk(assessUserRisk(""))
    }

    suspend fun confirmPlan(draft: PlanDraftDto, start: Instant, end: Instant): PlanConfirmationResult {
        val validation = validateDraft(draft, start, end)
        require(validation.isValid) { validation.errors.joinToString("；") }
        val planId = UUID.randomUUID().toString()
        val plan = PlanEntity(
            id = planId,
            title = draft.title,
            periodStart = start.toEpochMilli(),
            periodEnd = end.toEpochMilli(),
            status = "confirmed",
            riskLevel = draft.riskLevel,
            riskMessage = draft.riskMessage,
            summary = draft.summary,
            rationaleJson = gson.toJson(draft.rationale),
            reviewQuestionsJson = gson.toJson(draft.reviewQuestions),
        )
        val items = draft.items.map { it.toEntity(planId) }
        database.withTransaction {
            dao.savePlan(plan)
            dao.savePlanItems(items)
        }
        val integrations = reconcilePlanIntegrations(items)
        return PlanConfirmationResult(
            planId = planId,
            itemCount = items.size,
            calendarCount = integrations.calendarCount,
            reminderCount = integrations.reminderCount,
            calendarPendingCount = integrations.calendarPendingCount,
            reminderFailureCount = integrations.reminderFailureCount,
        )
    }

    /**
     * Backwards-compatible legacy check-in entrypoint. New Stage 1 UI flows should use
     * [completePlanItemOneTap], [partialPlanItem], [skipPlanItem], or [postponePlanItem].
     */
    suspend fun checkIn(itemId: String, status: String, difficulty: Int, energy: Int, note: String) {
        val nowMs = System.currentTimeMillis()
        val existing = dao.getPlanItemById(itemId)
        val normalizedStatus = status.trim().lowercase()
        val safeDifficulty = difficulty.takeIf { it in 1..5 }
        val safeEnergy = energy.takeIf { it in 1..5 }
        if (existing != null) {
            when (normalizedStatus) {
                PlanItemStatus.COMPLETED -> {
                    commandExecutor.execute(
                        MutationCommand.CompletePlanItem(
                            itemId = itemId,
                            expectedVersion = existing.version,
                            difficulty = safeDifficulty,
                            energy = safeEnergy,
                            note = note,
                        ),
                    )
                }
                PlanItemStatus.SKIPPED -> {
                    commandExecutor.execute(
                        MutationCommand.SkipPlanItem(
                            itemId = itemId,
                            expectedVersion = existing.version,
                            note = note,
                        ),
                    )
                }
                else -> {
                    database.withTransaction {
                        dao.updatePlanItemStatusAndVersion(itemId, normalizedStatus, nowMs)
                    }
                    if (ReminderPolicy.shouldCancel(normalizedStatus)) {
                        ReminderWorker.cancel(context, itemId)
                    }
                }
            }
        } else {
            database.withTransaction {
                dao.updatePlanItemStatusAndVersion(itemId, normalizedStatus, nowMs)
            }
            if (ReminderPolicy.shouldCancel(normalizedStatus)) {
                ReminderWorker.cancel(context, itemId)
            }
        }
        // Keep legacy check_ins populated for existing Companion AI context compatibility.
        dao.saveCheckIn(
            CheckInEntity(
                id = UUID.randomUUID().toString(),
                planItemId = itemId,
                status = normalizedStatus,
                difficulty = difficulty.coerceIn(1, 5),
                energy = energy.coerceIn(1, 5),
                note = note,
                createdAt = nowMs,
            ),
        )
    }

    suspend fun uploadEncryptedBackup(password: CharArray): String {
        try {
            val credentials = securePreferences.credentials() ?: error("尚未配对电脑")
            val payloadJson = BackupV2Codec.encodePayloadV2(exportPayloadV2())
            val envelope = BackupCrypto.encrypt(payloadJson, password)
            val receipt = CompanionClient.authenticated(credentials)
                .uploadBackup(credentials.deviceId, envelope)
            val nowMs = System.currentTimeMillis()
            dao.saveBackupManifest(
                BackupManifestEntity(
                    id = UUID.randomUUID().toString(),
                    createdAt = nowMs,
                    sha256 = receipt.sha256,
                    serverReceiptId = receipt.backupId,
                    status = "uploaded",
                ),
            )
            backupPreferences.recordSuccessfulBackup(nowMs)
            return receipt.backupId
        } finally {
            password.fill('\u0000')
        }
    }

    suspend fun exportDataJson(): String = BackupV2Codec.encodePayloadV2(
        exportPayloadV2().copy(
            consentReceipts = emptyList(),
            backupManifests = emptyList(),
        ),
    )

    suspend fun restoreLatestBackup(password: CharArray): PlanIntegrationResult {
        try {
            val credentials = securePreferences.credentials() ?: error("尚未配对电脑")
            val envelope = CompanionClient.authenticated(credentials).latestBackup(credentials.deviceId)
            val validated = BackupV2Codec.decryptAndValidateInSandbox(gson.toJson(envelope), password)
            return restoreValidatedBundle(validated)
        } finally {
            password.fill('\u0000')
        }
    }

    suspend fun rebuildPlanIntegrations(): PlanIntegrationResult {
        val items = dao.getPlanItems()
        val result = reconcilePlanIntegrations(
            items = items,
            oldPlanItemIds = items.map { it.id },
            oldCalendarLinks = dao.getCalendarLinks(),
            replaceStoredLinks = true,
        )
        runCatching { outboxReconciler.reconcilePending(includePermissionRetries = true) }
        return result
    }
    // endregion

    // region Internal Helpers
    private suspend fun reconcilePlanIntegrations(
        items: List<PlanItemEntity>,
        oldPlanItemIds: List<String> = emptyList(),
        oldCalendarLinks: List<CalendarLinkEntity> = emptyList(),
        replaceStoredLinks: Boolean = false,
    ): PlanIntegrationResult {
        val actions = RestorePlanPolicy.actions(items, System.currentTimeMillis(), gson)
        val preferCalendarFallback = isCalendarFallbackPreferred()
        val deliveryMode = exactReminderScheduler.resolveDeliveryMode(preferCalendarFallback)
        val scheduledMinutesByItem = mutableMapOf<String, MutableList<Int>>()

        return RestorePlanReconciler.reconcile(
            oldPlanItemIds = oldPlanItemIds,
            oldCalendarLinks = oldCalendarLinks,
            actions = actions,
            replaceStoredLinks = replaceStoredLinks,
            effects = object : RestorePlanEffects {
                override fun cancelReminders(itemId: String) {
                    ReminderWorker.cancel(context, itemId)
                    exactReminderScheduler.cancelItem(itemId)
                }

                override fun deleteCalendarEvent(link: CalendarLinkEntity): Boolean =
                    calendar.deleteOwnedEvent(link)

                override suspend fun replaceCalendarLinks(links: List<CalendarLinkEntity>) {
                    database.withTransaction {
                        dao.clearCalendarLinks()
                        if (links.isNotEmpty()) dao.saveCalendarLinks(links)
                    }
                }

                override fun insertCalendarEvent(item: PlanItemEntity): CalendarLinkEntity? {
                    val minutes = ReminderPolicy.parseMinutes(item.reminderMinutesJson, gson)
                    val fallbackMinutes = ReminderChannelStrategy.calendarFallbackAlarmMinutes(
                        mode = deliveryMode,
                        reminderMinutes = minutes,
                    )
                    return calendar.upsertPlanItemIdempotent(
                        item = item,
                        maskSensitive = backupPreferences.isCalendarMaskSensitiveEnabled(),
                        fallbackCalendarAlarmMinutes = fallbackMinutes,
                    )
                }

                override suspend fun saveCalendarLink(link: CalendarLinkEntity) {
                    dao.saveCalendarLink(link)
                }

                override fun scheduleReminder(item: PlanItemEntity, reminderMinutes: Int) {
                    if (deliveryMode == ReminderDeliveryMode.CALENDAR_FALLBACK) {
                        exactReminderScheduler.cancelItem(item.id)
                        return
                    }
                    if (deliveryMode == ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE) {
                        error("未授予精确闹钟权限")
                    }
                    val minutesList = scheduledMinutesByItem.getOrPut(item.id) { mutableListOf() }
                    minutesList.add(reminderMinutes)
                    val result = exactReminderScheduler.scheduleForItem(
                        item = item,
                        reminderMinutes = minutesList,
                        userPreferCalendarFallback = false,
                    )
                    if (result.mode == ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE) {
                        error("精确闹钟权限不可用")
                    }
                }
            },
        )
    }

    private fun buildSafetyGate(
        assessment: com.project011.lifehealthplanner.domain.PlanningRiskAssessment,
        profile: UserProfileEntity?,
    ): PlannerSafetyGate {
        val plannerRiskLevel = when (assessment.level) {
            RiskLevel.URGENT -> PlannerRiskLevel.URGENT
            RiskLevel.CAUTION -> PlannerRiskLevel.CAUTION
            RiskLevel.NORMAL -> PlannerRiskLevel.NORMAL
        }
        val constraintsText = profile?.let { parseStrings(it.conditionsJson) }.orEmpty()
        return PlannerSafetyGate(
            level = plannerRiskLevel,
            message = assessment.message,
            contraindicatedTags = emptySet(),
            healthConstraintsText = constraintsText,
        )
    }

    private fun deriveSleepWindow(profile: UserProfileEntity?): SleepWindow {
        val sleepHours = (profile?.sleepHours ?: 8.0).coerceIn(5.0, 11.0)
        val sleepStartMin = 23 * 60
        val wakeEndMin = (sleepStartMin + (sleepHours * 60.0).toInt()) % MINUTES_PER_DAY
        return SleepWindow(sleepStartMin = sleepStartMin, wakeEndMin = wakeEndMin)
    }

    private fun localPlanIdForWeek(weekKey: String): String = "local-plan-$weekKey"

    private suspend fun buildAiContext(start: Instant, end: Instant): AiContextSnapshotDto {
        val profile = dao.getProfile() ?: error("请先完成个人画像")
        val todayStr = LocalDate.now().toString()
        val v2 = dao.getActiveHealthRecordsV2().map { it.toDomain() }
        val healthSummaryEntities = HealthNormalizationPolicy
            .resolveLatestSummaries(v2, todayStr)
            .map { s ->
                HealthRecordEntity(
                    id = "summary-${s.kind}-${s.logicalDate}",
                    kind = s.kind,
                    value = s.canonicalValue,
                    unit = s.canonicalUnit,
                    observedAt = s.observedEndAt,
                    source = s.source,
                )
            }
        val goals = dao.getGoals()
        val calibration = evaluateCalibration(persistStats = false)
        val feedback = buildList {
            calibration.durationEstimates.take(6).forEach { add("${it.categoryKey}: ${it.evidenceSummary}") }
            calibration.deferralAttributions.take(3).forEach { add("延期归因 ${it.label} (${it.count}次)") }
        }
        return AiContextMinimizer.build(
            profile = profile,
            health = healthSummaryEntities,
            goals = goals,
            busyBlocks = calendar.readBusyBlocks(start, end),
            recentFeedback = feedback,
            medications = dao.getMedications(),
            gson = gson,
        )
    }

    private suspend fun assessUserRisk(focus: String): com.project011.lifehealthplanner.domain.PlanningRiskAssessment {
        val profile = dao.getProfile()
        val profileText = profile?.let { "${it.conditionsJson}\n${it.allergiesJson}" }.orEmpty()
        val v2 = dao.getActiveHealthRecordsV2().map { it.toDomain() }
        return if (v2.isNotEmpty()) {
            RiskDetector.assessForPlanningV2(
                focus = focus,
                profileText = profileText,
                healthRecordsV2 = v2,
            )
        } else {
            RiskDetector.assessForPlanning(
                focus = focus,
                profileText = profileText,
                healthRecords = dao.getHealthRecords(),
            )
        }
    }

    private fun PlanValidationResult.withUserRisk(
        assessment: com.project011.lifehealthplanner.domain.PlanningRiskAssessment,
    ): PlanValidationResult {
        if (assessment.level != RiskLevel.URGENT) return this
        return PlanValidationResult(
            isValid = false,
            errors = (errors + assessment.message).distinct(),
        )
    }

    private suspend fun recordConsent(endpoint: String, contextSnapshot: AiContextSnapshotDto) {
        val fields = buildList {
            add("年龄段")
            add("地区与时区")
            if (contextSnapshot.healthConstraints.isNotEmpty()) add("健康约束")
            if (contextSnapshot.goals.isNotEmpty()) add("目标")
            if (contextSnapshot.metrics.isNotEmpty()) add("近期健康指标")
            if (contextSnapshot.busyBlocks.isNotEmpty()) add("匿名忙碌时段")
            if (contextSnapshot.recentFeedback.isNotEmpty()) add("执行反馈")
            if (contextSnapshot.weeklyBudget != null) add("周预算")
        }
        dao.saveConsentReceipt(
            AiConsentReceiptEntity(
                id = UUID.randomUUID().toString(),
                endpoint = endpoint,
                fieldSummaryJson = gson.toJson(fields),
            ),
        )
    }

    private suspend fun exportPayload() = BackupPayload(
        exportedAt = System.currentTimeMillis(),
        profile = dao.getProfile(),
        healthRecords = dao.getHealthRecords(),
        medications = dao.getMedications(),
        goals = dao.getGoals(),
        constraints = dao.getConstraints(),
        plans = dao.getPlans(),
        planItems = dao.getPlanItems(),
        checkIns = dao.getCheckIns(),
        riskAlerts = dao.getRiskAlerts(),
        calendarLinks = dao.getCalendarLinks(),
        consentReceipts = dao.getConsentReceipts(),
        backupManifests = dao.getBackupManifests(),
    )

    private fun parseStrings(json: String): List<String> = runCatching {
        gson.fromJson<List<String>>(json, object : TypeToken<List<String>>() {}.type)
    }.getOrDefault(emptyList())

    private fun PlanItemDto.toEntity(planId: String): PlanItemEntity {
        val startMs = Instant.parse(startAt).toEpochMilli()
        val endMs = Instant.parse(endAt).toEpochMilli()
        val inferredMinutes = maxOf(15, ((endMs - startMs) / 60_000L).toInt())
        return PlanItemEntity(
            id = PlanPersistence.itemId(planId, id),
            planId = planId,
            domain = domain,
            title = title,
            description = description,
            startAt = startMs,
            endAt = endMs,
            priority = priority,
            energy = energy,
            estimatedCost = estimatedCost,
            goalIdsJson = gson.toJson(goalIds),
            reminderMinutesJson = gson.toJson(reminderMinutes),
            safetyTagsJson = gson.toJson(safetyTags),
            estimatedMinutes = inferredMinutes,
            version = 1,
            updatedAt = System.currentTimeMillis(),
        )
    }
    // endregion

    companion object {
        const val QUICK_DAILY_HEALTH_SOURCE: String = "manual:quick_daily"
        private const val HOUSEKEEPING_PREFS_NAME: String = "lifecycle_housekeeping_meta"
        private const val KEY_LAST_ACTIVE_DATE: String = "last_active_date"
    }
}

private const val ON_DEVICE_STEP_RECORD_ID = "on-device-step-counter"
internal const val IQOO_WATCH_DAILY_SOURCE = "manual:iqoo_watch_gt_e2b"

data class ManualHealthValue(
    val kind: String,
    val value: Double,
    val unit: String,
)

data class TodayReplanPreview(
    val logicalDate: LocalDate,
    val planId: String,
    val outcome: PlanningOutcome,
    val allDayBanners: List<CalendarAllDayBanner>,
    val calendarStatus: CalendarReadStatus,
    val weekShortfalls: List<WeekCapacityShortfall>,
)

data class StartupHousekeepingResult(
    val today: LocalDate,
    val previousActiveDate: LocalDate?,
    val targetWeekKey: String,
    val rolledOverCommitments: List<CommitmentEntity>,
    val freshStart: FreshStartAssessment,
    val outboxSummary: OutboxReconcileSummary,
)

private fun manualHealthRecordId(source: String, kind: String, observedAt: Long): String {
    if (source != IQOO_WATCH_DAILY_SOURCE) return "manual-${UUID.randomUUID()}"
    val day = Instant.ofEpochMilli(observedAt).atZone(ZoneId.systemDefault()).toLocalDate()
    return "manual-iqoo-watch-$day-$kind"
}

data class PlanConfirmationResult(
    val planId: String,
    val itemCount: Int,
    val calendarCount: Int,
    val reminderCount: Int,
    val calendarPendingCount: Int = 0,
    val reminderFailureCount: Int = 0,
) {
    fun userMessage(): String = buildString {
        append("计划已确认，共 $itemCount 项")
        append("；写入专属日历 $calendarCount 项")
        append("；安排提醒 $reminderCount 个")
        if (calendarPendingCount > 0) append("；日历待补建 $calendarPendingCount 项")
        if (reminderFailureCount > 0) append("；提醒待重试 $reminderFailureCount 个")
    }
}
