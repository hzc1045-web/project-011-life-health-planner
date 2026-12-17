package com.project011.lifehealthplanner.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.project011.lifehealthplanner.LifeHealthApplication
import com.project011.lifehealthplanner.data.AppRepository
import com.project011.lifehealthplanner.data.IQOO_WATCH_DAILY_SOURCE
import com.project011.lifehealthplanner.data.ManualHealthValue
import com.project011.lifehealthplanner.data.command.CommandResult
import com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity
import com.project011.lifehealthplanner.data.local.CalibrationStatEntity
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.data.local.ConstraintEntity
import com.project011.lifehealthplanner.data.local.DailyReviewEntity
import com.project011.lifehealthplanner.data.local.DatabaseInitState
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
import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.ledger.CommitmentLedgerEngine
import com.project011.lifehealthplanner.domain.ledger.CommitmentProgress
import com.project011.lifehealthplanner.domain.planner.PlanOption
import com.project011.lifehealthplanner.domain.planner.PlanningOutcome
import com.project011.lifehealthplanner.domain.planner.RejectedAssignment
import com.project011.lifehealthplanner.domain.PlanPeriod
import com.project011.lifehealthplanner.domain.RiskDetector
import com.project011.lifehealthplanner.domain.RiskLevel
import com.project011.lifehealthplanner.health.HealthConnectAvailability
import com.project011.lifehealthplanner.health.HealthConnectUiStatus
import com.project011.lifehealthplanner.health.StepCounterTimeoutException
import com.project011.lifehealthplanner.health.StepCounterUnavailableException
import com.project011.lifehealthplanner.security.AppLockToggleDecision
import com.project011.lifehealthplanner.security.evaluateAppLockToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app: LifeHealthApplication = application as LifeHealthApplication
    private val appLockController = app.appLockController
    private val deviceCredentialChecker = app.deviceCredentialChecker
    private val healthConnect = app.healthConnectManager
    private val transient = MutableStateFlow(AppUiState())

    private val repositorySnapshot: Flow<RepositorySnapshot> = app.bootstrapState.flatMapLatest { dbState ->
        when (dbState) {
            is DatabaseInitState.Opening -> flowOf(RepositorySnapshot(databaseState = dbState))
            is DatabaseInitState.Failed -> flowOf(RepositorySnapshot(databaseState = dbState))
            is DatabaseInitState.Ready -> {
                val repo = dbState.value
                val personalData = combine(
                    repo.profile,
                    repo.goals,
                    repo.healthRecords,
                    repo.medications,
                ) { profile, goals, healthRecords, medications ->
                    PersonalData(profile, goals, healthRecords, medications)
                }
                val planningData = combine(repo.plans, repo.planItems) { plans, planItems ->
                    PlanningData(plans, planItems)
                }
                val commitmentData = combine(
                    repo.allGoals,
                    repo.commitments,
                    repo.completionLedger,
                ) { allGoals, commitments, ledger ->
                    CommitmentData(
                        allGoals = allGoals,
                        commitments = commitments,
                        ledger = ledger,
                        weekProgress = CommitmentLedgerEngine.computeProgress(
                            commitments = commitments,
                            ledger = ledger,
                            targetWeekKey = CommitmentLedgerEngine.weekKeyOf(LocalDate.now()),
                        ),
                    )
                }
                val busyData = combine(
                    repo.routineBusyTemplates,
                    repo.adHocBusyBlocks,
                    repo.syncOutbox,
                ) { routine, adHoc, outbox ->
                    BusyData(routine, adHoc, outbox)
                }
                val stage2Data = combine(
                    repo.constraints,
                    repo.healthRecordsV2,
                    repo.dailyReviews,
                    repo.calibrationStats,
                    repo.stepAnchors,
                ) { constraints, healthV2, reviews, calStats, anchors ->
                    Stage2Data(constraints, healthV2, reviews, calStats, anchors)
                }
                combine(personalData, planningData, commitmentData, busyData, stage2Data) { personal, planning, commitment, busy, stage2 ->
                    RepositorySnapshot(
                        databaseState = dbState,
                        repository = repo,
                        profileLoaded = true,
                        personal = personal,
                        planning = planning,
                        commitment = commitment,
                        busy = busy,
                        stage2 = stage2,
                    )
                }.onStart {
                    emit(
                        RepositorySnapshot(
                            databaseState = dbState,
                            repository = repo,
                            profileLoaded = false,
                        ),
                    )
                }
            }
        }
    }

    val state: StateFlow<AppUiState> = combine(
        repositorySnapshot,
        appLockController.sessionUnlocked,
        transient,
    ) { snapshot, sessionUnlocked, current ->
        val startupState = resolveAppStartupState(
            databaseState = snapshot.databaseState,
            profileLoaded = snapshot.profileLoaded,
            profile = snapshot.personal.profile,
        )
        val isAppLocked = startupState is AppStartupState.Ready &&
            startupState.appLockEnabled &&
            !sessionUnlocked
        val repo = snapshot.repository
        current.copy(
            startupState = startupState,
            isAppLocked = isAppLocked,
            profile = snapshot.personal.profile,
            goals = snapshot.personal.goals,
            healthRecords = snapshot.personal.healthRecords,
            medications = snapshot.personal.medications,
            plans = snapshot.planning.plans,
            planItems = snapshot.planning.planItems,
            allGoals = snapshot.commitment.allGoals,
            commitments = snapshot.commitment.commitments,
            completionLedger = snapshot.commitment.ledger,
            weekProgress = snapshot.commitment.weekProgress,
            routineBusyTemplates = snapshot.busy.routineBusyTemplates,
            adHocBusyBlocks = snapshot.busy.adHocBusyBlocks,
            syncOutbox = snapshot.busy.syncOutbox,
            constraints = snapshot.stage2.constraints,
            healthRecordsV2 = snapshot.stage2.healthRecordsV2,
            dailyReviews = snapshot.stage2.dailyReviews,
            calibrationStats = snapshot.stage2.calibrationStats,
            stepAnchors = snapshot.stage2.stepAnchors,
            paired = repo?.isPaired() == true,
            companionServer = repo?.companionServer().orEmpty(),
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppUiState())

    init {
        viewModelScope.launch {
            val repo = app.bootstrapState
                .filterIsInstance<DatabaseInitState.Ready<AppRepository>>()
                .first()
                .value
            refreshHealthConnectStatus(repo)
            refreshReminderMode()
            refreshStage2Diagnostics(repo)
            refreshCalibrationQuietly(repo)
            if (repo.isPaired()) {
                try {
                    updateCompanionStatus(repo)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Connection status is already reflected in transient state.
                }
            }
        }
    }

    fun clearMessage() = transient.update { it.copy(message = null) }

    fun onAppUnlocked() = appLockController.onAuthenticationSucceeded()

    fun retryDatabaseInit() = app.retryDatabaseInit()

    fun saveOnboarding(
        displayName: String,
        birthDate: String,
        ageBand: String,
        heightCm: Double?,
        weightKg: Double?,
        region: String,
        emergencyNumber: String,
        conditions: String,
        allergies: String,
        preferences: String,
        workSchedule: String,
        sleepHours: Double,
        weeklyBudget: Double?,
    ) = launchAction("个人画像已保存") {
        val gson = Gson()
        requireRepository().saveProfile(
            UserProfileEntity(
                displayName = displayName.trim(),
                birthDate = birthDate.trim(),
                ageBand = ageBand,
                heightCm = heightCm,
                weightKg = weightKg,
                region = region.trim(),
                emergencyNumber = emergencyNumber.trim(),
                conditionsJson = gson.toJson(splitList(conditions)),
                allergiesJson = gson.toJson(splitList(allergies)),
                preferencesJson = gson.toJson(splitList(preferences)),
                workSchedule = workSchedule.trim(),
                sleepHours = sleepHours,
                weeklyBudget = weeklyBudget,
                timezone = java.time.ZoneId.systemDefault().id,
                appLockEnabled = false,
                onboardingComplete = true,
            ),
        )
    }

    fun setAppLock(enabled: Boolean) {
        val profile = state.value.profile ?: return
        val decision = evaluateAppLockToggle(
            targetEnabled = enabled,
            hasDeviceCredential = if (enabled) deviceCredentialChecker.canAuthenticate() else false,
        )
        when (decision) {
            AppLockToggleDecision.REJECTED_NO_CREDENTIAL -> {
                transient.update {
                    it.copy(
                        message = "设备未设置可用的指纹、面容或锁屏凭据，请先在系统设置中启用后再开启应用锁",
                    )
                }
            }
            AppLockToggleDecision.ENABLED -> {
                launchAction("应用锁已开启") {
                    val repo = requireRepository()
                    appLockController.onAppLockEnabledInSession()
                    repo.saveProfile(
                        profile.copy(
                            appLockEnabled = true,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
            AppLockToggleDecision.DISABLED -> {
                launchAction("应用锁已关闭") {
                    val repo = requireRepository()
                    repo.saveProfile(
                        profile.copy(
                            appLockEnabled = false,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                    appLockController.onAppLockDisabled()
                }
            }
        }
    }

    fun addGoal(domain: String, title: String, target: String, priority: Int) =
        launchAction("目标已添加") {
            require(title.isNotBlank()) { "请输入目标名称" }
            requireRepository().saveGoal(
                LifeGoalEntity(
                    id = UUID.randomUUID().toString(),
                    domain = domain,
                    title = title.trim(),
                    target = target.trim(),
                    priority = priority.coerceIn(1, 5),
                ),
            )
        }

    fun addMedication(name: String, ingredient: String, dose: String, schedule: String) =
        launchAction("药物记录已保存") {
            require(name.isNotBlank()) { "请输入药物名称" }
            requireRepository().saveMedication(
                MedicationEntity(
                    id = UUID.randomUUID().toString(),
                    name = name.trim(),
                    activeIngredient = ingredient.trim(),
                    dose = dose.trim(),
                    schedule = schedule.trim(),
                ),
            )
        }

    fun addHealthRecord(kind: String, value: String, unit: String) = launchAction("健康记录已保存") {
        val parsed = value.toDoubleOrNull() ?: error("请输入有效数值")
        requireRepository().saveManualHealth(kind, parsed, unit)
    }

    fun addHealthDailyReport(entries: Map<String, String>) = launchAction("手环日报已保存") {
        val values = parseManualHealthDailyReport(entries)
        requireRepository().saveManualHealthRecords(
            values = values,
            source = IQOO_WATCH_DAILY_SOURCE,
        )
    }

    fun syncHealthConnect() = launchAction(null) {
        val result = requireRepository().syncHealthConnect()
        transient.update {
            it.copy(
                healthGrantedPermissionCount = result.grantedTypeCount,
                message = result.userMessage(),
            )
        }
    }

    /** Reads the phone hardware counter using BOOT_COUNT + StepIntervalTracker (T9 honest interval). */
    fun readOnDeviceSteps() = launchAction(null) {
        val outcome = requireRepository().readOnDeviceStepsWithTracker()
        transient.update {
            it.copy(
                onDeviceStepPermissionGranted = true,
                latestStepSummary = outcome.honestSummary,
                message = outcome.honestSummary,
            )
        }
    }

    fun onDeviceStepPermissionResult(granted: Boolean) {
        transient.update { it.copy(onDeviceStepPermissionGranted = granted) }
        if (granted) {
            readOnDeviceSteps()
        } else {
            transient.update { it.copy(message = "未授予“身体活动”权限，无法读取本机步数") }
        }
    }

    fun generatePlan(focus: String, useAi: Boolean, days: Int) = launchAction(null) {
        val repo = requireRepository()
        val snapshot = state.value
        val profileText = snapshot.profile?.let {
            // The profile is stored as JSON arrays; matching the serialized
            // text still catches explicit emergency phrases without exposing
            // any additional data to the remote service.
            "${it.conditionsJson}\n${it.allergiesJson}"
        }.orEmpty()
        val risk = RiskDetector.assessForPlanning(
            focus = focus,
            profileText = profileText,
            healthRecords = snapshot.healthRecords,
        )
        require(risk.level != RiskLevel.URGENT) {
            val emergencyNumber = state.value.profile?.emergencyNumber.orEmpty().ifBlank { "当地急救服务" }
            "${risk.message}，已停止生成普通计划，请立即联系 $emergencyNumber"
        }
        val period = PlanPeriod.forDays(Instant.now(), days)
        val start = period.start
        val end = period.end
        val draftAndValidation = if (useAi) {
            repo.requestAiPlan(focus, start, end, state.value.companionProviderId)
        } else {
            val draft = repo.createOfflinePlan(start, end)
            draft to repo.validateDraft(draft, start, end)
        }
        transient.update {
            it.copy(
                draft = draftAndValidation.first,
                draftValidation = draftAndValidation.second,
                draftPeriodStart = start.toEpochMilli(),
                draftPeriodEnd = end.toEpochMilli(),
                message = if (draftAndValidation.second.isValid) "计划草案已生成" else "草案需要调整",
            )
        }
    }

    fun confirmDraft() = launchAction(null) {
        val snapshot = state.value
        val draft = snapshot.draft ?: error("没有待确认计划")
        val startMillis = snapshot.draftPeriodStart ?: error("草案周期已失效，请重新生成")
        val endMillis = snapshot.draftPeriodEnd ?: error("草案周期已失效，请重新生成")
        val period = PlanPeriod.fromEpochMillis(startMillis, endMillis)
        val confirmation = requireRepository().confirmPlan(draft, period.start, period.end)
        transient.update {
            it.copy(
                draft = null,
                draftValidation = null,
                draftPeriodStart = null,
                draftPeriodEnd = null,
                message = confirmation.userMessage(),
            )
        }
    }

    fun checkIn(itemId: String, status: String, difficulty: Int, energy: Int, note: String) =
        launchAction("执行状态已更新") {
            requireRepository().checkIn(itemId, status, difficulty, energy, note)
        }

    fun prepareExport() = launchAction(null) {
        transient.update { it.copy(exportJson = requireRepository().exportDataJson()) }
    }

    fun exportHandled(success: Boolean) {
        transient.update {
            it.copy(
                exportJson = null,
                message = if (success) "数据已导出" else "数据导出已取消",
            )
        }
    }

    fun pair(serverUrl: String, code: String) = launchAction("电脑配对成功") {
        val repo = requireRepository()
        repo.pair(serverUrl.trim(), code.trim(), android.os.Build.MODEL)
        updateCompanionStatus(repo)
    }

    fun refreshCompanionStatus() = launchAction(null) {
        updateCompanionStatus(requireRepository())
        transient.update { it.copy(message = "AI 提供商状态已刷新") }
    }

    fun clearPairing() {
        val repo = currentRepositoryOrNull() ?: return
        repo.clearPairing()
        transient.update {
            it.copy(
                companionProviderId = "",
                companionProvider = "",
                companionProviderThirdParty = false,
                companionConnectionError = null,
                aiConfigured = false,
                message = "手机端配对信息已清除",
            )
        }
    }

    fun sendChat(message: String) = launchAction(null) {
        require(message.isNotBlank()) { "请输入内容" }
        transient.update { it.copy(chat = it.chat + ChatTurn(true, message.trim())) }
        val summary = state.value.chat.takeLast(6).joinToString("\n") { it.text.take(300) }
        val reply = requireRepository().requestChat(
            message.trim(),
            summary,
            state.value.companionProviderId,
        )
        transient.update {
            it.copy(chat = it.chat + ChatTurn(false, reply.reply, reply), message = null)
        }
    }

    fun backup(password: CharArray) = launchSensitiveAction(password) { repo ->
        val id = repo.uploadEncryptedBackup(password)
        transient.update { it.copy(message = "加密备份已保存：$id") }
    }

    fun restore(password: CharArray) = launchSensitiveAction(password) { repo ->
        val integrations = repo.restoreLatestBackup(password)
        transient.update {
            it.copy(message = "最新备份已恢复；${integrations.userMessage()}")
        }
    }

    fun onCalendarPermissionResult(granted: Boolean) {
        if (!granted) {
            transient.update { it.copy(message = "未取得完整日历权限；计划仍保存在应用内") }
            return
        }
        launchAction(null) {
            val integrations = requireRepository().rebuildPlanIntegrations()
            transient.update {
                it.copy(message = "日历权限已更新；${integrations.userMessage()}")
            }
        }
    }

    fun healthPermissionContract() =
        currentRepositoryOrNull()?.healthPermissionContract() ?: healthConnect.permissionContract()

    fun healthPermissions() =
        currentRepositoryOrNull()?.healthPermissions() ?: healthConnect.permissions

    fun refreshHealthConnectStatus() {
        val repo = currentRepositoryOrNull() ?: return
        refreshHealthConnectStatus(repo)
    }

    private fun refreshHealthConnectStatus(repo: AppRepository) {
        val devicePermissionGranted = repo.healthOnDeviceStepPermissionGranted()
        if (repo.healthSdkStatus() != androidx.health.connect.client.HealthConnectClient.SDK_AVAILABLE) {
            transient.update {
                it.copy(
                    healthGrantedPermissionCount = 0,
                    onDeviceStepPermissionGranted = devicePermissionGranted,
                )
            }
            return
        }
        viewModelScope.launch {
            try {
                val count = repo.healthGrantedPermissionCount()
                transient.update {
                    it.copy(
                        healthGrantedPermissionCount = count,
                        onDeviceStepPermissionGranted = devicePermissionGranted,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                transient.update {
                    it.copy(
                        healthGrantedPermissionCount = null,
                        onDeviceStepPermissionGranted = devicePermissionGranted,
                    )
                }
            }
        }
    }

    fun healthConnectUiStatus(): HealthConnectUiStatus {
        val repo = currentRepositoryOrNull()
        val sdkStatus = repo?.healthSdkStatus() ?: healthConnect.sdkStatus()
        val availability = when (sdkStatus) {
            androidx.health.connect.client.HealthConnectClient.SDK_AVAILABLE ->
                HealthConnectAvailability.AVAILABLE
            androidx.health.connect.client.HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                HealthConnectAvailability.UPDATE_REQUIRED
            else -> HealthConnectAvailability.UNAVAILABLE
        }
        return HealthConnectUiStatus(
            availability = availability,
            hasSyncedRecords = state.value.healthRecords.any { it.source.startsWith("health_connect:") },
            onDeviceStepCountingAvailable =
                repo?.healthOnDeviceStepCountingAvailable() ?: healthConnect.onDeviceStepCountingAvailable(),
            onDeviceStepPermissionGranted = state.value.onDeviceStepPermissionGranted,
            grantedPermissionCount = state.value.healthGrantedPermissionCount,
            requestedPermissionCount = (repo?.healthPermissions() ?: healthConnect.permissions).size,
        )
    }

    fun healthConnectAvailable() = healthConnectUiStatus().isAvailable

    fun healthConnectStatusMessage() = healthConnectUiStatus().statusMessage()

    fun healthConnectNeedsUpdate() = healthConnectUiStatus().needsUpdate

    fun openHealthConnectManagement() = launchAction(null) {
        requireRepository().openHealthConnectManagement()
    }

    // region Stage 1: lifecycle housekeeping (Monday rollover + Fresh Start + Outbox catch-up)
    private var housekeepingJob: Job? = null
    private var replanJob: Job? = null

    fun runStartupHousekeeping() {
        val repo = currentRepositoryOrNull() ?: return
        if (housekeepingJob?.isActive == true) return
        housekeepingJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { repo.runStartupHousekeeping() }
                val shortfalls = withContext(Dispatchers.IO) {
                    runCatching { repo.analyzeCurrentWeekShortfalls() }.getOrNull()
                }
                transient.update { current ->
                    val fresh = result.freshStart
                    current.copy(
                        freshStartAssessment = if (fresh.triggered) {
                            fresh
                        } else {
                            // Keep an already-shown welcome card for this session, but refresh
                            // the shelved box contents from the latest evaluation.
                            current.freshStartAssessment
                                ?.takeIf { it.triggered }
                                ?.copy(shelvedItems = fresh.shelvedItems)
                                ?: fresh
                        },
                        freshStartDismissed = if (fresh.triggered) false else current.freshStartDismissed,
                        rolledOverCommitmentCount = if (result.rolledOverCommitments.isNotEmpty()) {
                            result.rolledOverCommitments.size
                        } else {
                            current.rolledOverCommitmentCount
                        },
                        outboxSummary = result.outboxSummary,
                        weekShortfalls = shortfalls ?: current.weekShortfalls,
                    )
                }
                refreshReminderMode()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                transient.update { it.copy(message = userFacingMessage(error)) }
            }
        }
    }

    fun dismissFreshStart() = transient.update { it.copy(freshStartDismissed = true) }

    fun restoreShelvedPlanItem(itemId: String) = launchQuietAction {
        val restored = requireRepository().restoreShelvedPlanItem(itemId)
        transient.update { current ->
            current.copy(
                freshStartAssessment = current.freshStartAssessment?.let { assessment ->
                    assessment.copy(shelvedItems = assessment.shelvedItems.filterNot { it.id == itemId })
                },
                message = if (restored != null) "已拾回今日：${restored.title}" else "该事项已不在搁置盒中",
            )
        }
    }
    // endregion

    // region Stage 1: ad-hoc busy blocks & local replan (RH-CLPS)
    fun addBusyOneHourFromNow(label: String = TodayUiPolicy.DEFAULT_BUSY_LABEL) = launchQuietAction {
        val block = requireRepository().addBusyOneHourFromNow(label)
        transient.update {
            it.copy(
                message = "已标记 ${TodayUiPolicy.formatMinuteRange(block.startMin, block.endMin)} 忙碌，正在局部重排",
            )
        }
        recomputeReplan(resetRejections = false)
    }

    fun addAdHocBusyBlock(startMin: Int, endMin: Int, label: String) {
        when (val validation = TodayUiPolicy.validateBusyRange(startMin, endMin, label)) {
            is BusyRangeValidation.Invalid -> transient.update { it.copy(message = validation.message) }
            is BusyRangeValidation.Valid -> launchQuietAction {
                requireRepository().addAdHocBusyBlock(
                    logicalDate = LocalDate.now(),
                    startMin = validation.startMin,
                    endMin = validation.endMin,
                    label = validation.label,
                )
                transient.update {
                    it.copy(
                        message = "已划出 ${TodayUiPolicy.formatMinuteRange(validation.startMin, validation.endMin)}" +
                            " · ${validation.label}，正在局部重排",
                    )
                }
                recomputeReplan(resetRejections = false)
            }
        }
    }

    fun deleteAdHocBusyBlock(id: String) = launchQuietAction {
        requireRepository().deleteAdHocBusyBlock(id)
        if (transient.value.replanPreview != null) recomputeReplan(resetRejections = false)
    }

    fun previewReplanToday(userRestMode: Boolean = false) {
        transient.update { it.copy(replanUserRestMode = userRestMode) }
        launchQuietAction { recomputeReplan(resetRejections = transient.value.replanPreview == null) }
    }

    fun selectReplanOption(optionId: String) = transient.update { it.copy(selectedReplanOptionId = optionId) }

    /** Adds a veto (windowId == null means "今日不做") and immediately recomputes the options. */
    fun rejectReplanAssignment(taskId: String, windowId: String?) {
        transient.update {
            it.copy(rejectedReplanPairs = it.rejectedReplanPairs + RejectedAssignment(taskId, windowId))
        }
        launchQuietAction { recomputeReplan(resetRejections = false) }
    }

    fun dismissReplanPreview() {
        replanJob?.cancel()
        transient.update {
            it.copy(
                replanPreview = null,
                selectedReplanOptionId = null,
                rejectedReplanPairs = emptySet(),
                replanComputing = false,
                replanUserRestMode = false,
            )
        }
    }

    fun confirmReplanOption(option: PlanOption) = launchQuietAction {
        val preview = transient.value.replanPreview ?: error("重排预览已失效，请重新点「局部重排」")
        val ready = preview.outcome as? PlanningOutcome.Ready ?: error("当前处于安全暂停状态，无法采用方案")
        val operationId = UUID.randomUUID().toString()
        val result = withContext(Dispatchers.IO) {
            requireRepository().applyReplanOption(
                option = option,
                snapshot = ready.preReplanSnapshot,
                logicalDate = preview.logicalDate,
                planId = preview.planId,
                operationId = operationId,
            )
        }
        if (result is CommandResult.Applied) {
            transient.update {
                it.copy(
                    replanPreview = null,
                    selectedReplanOptionId = null,
                    rejectedReplanPairs = emptySet(),
                    replanUserRestMode = false,
                    lastReplanUndoOperationId = operationId,
                    undoBanner = TodayUiPolicy.replaceUndoBanner(
                        it.undoBanner,
                        UndoBannerState(
                            operationId = operationId,
                            message = "已采用「${option.label}」",
                            isReplan = true,
                            createdAtMs = System.currentTimeMillis(),
                        ),
                    ),
                )
            }
            refreshWeekShortfallsQuietly()
        } else {
            reportCommandProblem(result)
        }
    }

    fun addTodayManualTask(
        title: String,
        domain: String,
        startMin: Int,
        durationMinutes: Int,
        priority: Int = 3,
    ) = launchQuietAction {
        require(title.isNotBlank()) { "请输入事项标题" }
        require(startMin in 0 until 24 * 60) { "开始时间无效" }
        require(durationMinutes in 5..720) { "时长需在 5–720 分钟之间" }
        val zone = ZoneId.systemDefault()
        val startMs = LocalDate.now().atStartOfDay(zone).plusMinutes(startMin.toLong()).toInstant().toEpochMilli()
        val endMs = startMs + durationMinutes * 60_000L
        val item = requireRepository().createManualPlanItem(
            title = title,
            domain = domain,
            startAtEpochMs = startMs,
            endAtEpochMs = endMs,
            priority = priority,
        )
        transient.update { it.copy(message = "已添加今日安排：${item.title}") }
    }

    private suspend fun recomputeReplan(resetRejections: Boolean) {
        val repo = requireRepository()
        replanJob?.cancel()
        val job = viewModelScope.launch {
            if (resetRejections) transient.update { it.copy(rejectedReplanPairs = emptySet()) }
            transient.update { it.copy(replanComputing = true) }
            try {
                val snapshot = transient.value
                val preview = withContext(Dispatchers.IO) {
                    repo.previewReplanToday(
                        userRestMode = snapshot.replanUserRestMode,
                        rejectedPairs = transient.value.rejectedReplanPairs,
                    )
                }
                transient.update { current ->
                    val ready = preview.outcome as? PlanningOutcome.Ready
                    val optionIds = ready?.let { listOf(it.primaryOption) + it.alternatives }
                        ?.map(PlanOption::id)
                        .orEmpty()
                    current.copy(
                        replanPreview = preview,
                        selectedReplanOptionId = current.selectedReplanOptionId
                            ?.takeIf { it in optionIds }
                            ?: ready?.primaryOption?.id,
                        weekShortfalls = if (ready != null) preview.weekShortfalls else current.weekShortfalls,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                transient.update { it.copy(message = userFacingMessage(error)) }
            } finally {
                transient.update { it.copy(replanComputing = false) }
            }
        }
        replanJob = job
        job.join()
    }
    // endregion

    // region Stage 1: one-step execution & undo (zero dialogs, zero sliders)
    fun completePlanItemOneTap(item: PlanItemEntity) = launchQuietAction {
        val operationId = UUID.randomUUID().toString()
        val result = requireRepository().completePlanItemOneTap(
            itemId = item.id,
            expectedVersion = item.version,
            operationId = operationId,
        )
        handleUndoableResult(result, operationId, "已完成「${item.title}」")
    }

    fun partialPlanItem(item: PlanItemEntity, actualMinutes: Int) = launchQuietAction {
        require(actualMinutes > 0) { "请选择实际完成时长" }
        val operationId = UUID.randomUUID().toString()
        val result = requireRepository().partialPlanItem(
            itemId = item.id,
            expectedVersion = item.version,
            actualMinutes = actualMinutes,
            operationId = operationId,
        )
        handleUndoableResult(result, operationId, "已记录「${item.title}」部分完成 $actualMinutes 分钟")
    }

    fun skipPlanItem(item: PlanItemEntity) = launchQuietAction {
        val operationId = UUID.randomUUID().toString()
        val result = requireRepository().skipPlanItem(
            itemId = item.id,
            expectedVersion = item.version,
            operationId = operationId,
        )
        handleUndoableResult(result, operationId, "已跳过「${item.title}」，日历与提醒同步清理")
    }

    /** 1-tap postpone: applied immediately; the attribution chips are optional and non-blocking. */
    fun postponePlanItem(item: PlanItemEntity) = launchQuietAction {
        val operationId = UUID.randomUUID().toString()
        val result = requireRepository().postponePlanItem(
            itemId = item.id,
            expectedVersion = item.version,
            operationId = operationId,
        )
        if (result is CommandResult.Applied) {
            val nowMs = System.currentTimeMillis()
            transient.update {
                it.copy(
                    undoBanner = TodayUiPolicy.replaceUndoBanner(
                        it.undoBanner,
                        UndoBannerState(operationId, "已顺延「${item.title}」", isReplan = false, createdAtMs = nowMs),
                    ),
                    deferralBanner = DeferralBannerState(
                        ledgerOperationId = operationId,
                        itemTitle = item.title,
                        createdAtMs = nowMs,
                    ),
                )
            }
        } else {
            reportCommandProblem(result)
        }
    }

    fun attachDeferralReason(ledgerOperationId: String, reason: String?) {
        val banner = transient.value.deferralBanner
        val resolved = if (banner?.ledgerOperationId == ledgerOperationId) {
            TodayUiPolicy.resolveDeferralReason(banner, reason, System.currentTimeMillis())
        } else {
            reason
        }
        clearDeferralBanner(ledgerOperationId)
        if (resolved == null) return
        launchQuietAction {
            val result = requireRepository().attachDeferralReason(ledgerOperationId, resolved)
            if (result is CommandResult.Applied || result is CommandResult.AlreadyApplied) {
                transient.update {
                    it.copy(message = "已记下：${TodayUiPolicy.deferralReasonLabel(resolved) ?: resolved}")
                }
            } else {
                reportCommandProblem(result)
            }
        }
    }

    fun clearDeferralBanner(ledgerOperationId: String? = null) = transient.update { current ->
        if (ledgerOperationId == null || current.deferralBanner?.ledgerOperationId == ledgerOperationId) {
            current.copy(deferralBanner = null)
        } else {
            current
        }
    }

    fun clearUndoBanner(operationId: String? = null) = transient.update { current ->
        if (operationId == null || current.undoBanner?.operationId == operationId) {
            current.copy(undoBanner = null)
        } else {
            current
        }
    }

    fun undoAction(targetOperationId: String) = launchQuietAction {
        transient.update { current ->
            current.copy(
                undoBanner = current.undoBanner?.takeIf { it.operationId != targetOperationId },
                deferralBanner = current.deferralBanner?.takeIf { it.ledgerOperationId != targetOperationId },
            )
        }
        val result = withContext(Dispatchers.IO) { requireRepository().undoAction(targetOperationId) }
        when (result) {
            is CommandResult.Applied, is CommandResult.AlreadyApplied -> {
                transient.update { current ->
                    current.copy(
                        lastReplanUndoOperationId = current.lastReplanUndoOperationId
                            ?.takeIf { it != targetOperationId },
                        message = "已撤销",
                    )
                }
                refreshWeekShortfallsQuietly()
            }
            else -> reportCommandProblem(result)
        }
    }

    private fun handleUndoableResult(result: CommandResult, operationId: String, message: String) {
        if (result is CommandResult.Applied) {
            transient.update {
                it.copy(
                    undoBanner = TodayUiPolicy.replaceUndoBanner(
                        it.undoBanner,
                        UndoBannerState(operationId, message, isReplan = false, createdAtMs = System.currentTimeMillis()),
                    ),
                )
            }
        } else {
            reportCommandProblem(result)
        }
    }

    private fun reportCommandProblem(result: CommandResult) {
        val text = when (result) {
            is CommandResult.Applied -> return
            is CommandResult.AlreadyApplied -> "该操作已生效"
            is CommandResult.RejectedStale -> result.message
            is CommandResult.Failed -> result.message.ifBlank { "操作失败，请稍后重试" }
        }
        transient.update { it.copy(message = text) }
    }
    // endregion

    // region Stage 1: goals / commitments / routine busy templates CRUD
    fun upsertGoal(goal: LifeGoalEntity) = launchQuietAction {
        require(goal.title.isNotBlank()) { "请输入目标名称" }
        requireRepository().saveGoal(
            goal.copy(
                title = goal.title.trim(),
                target = goal.target.trim(),
                priority = goal.priority.coerceIn(1, 5),
            ),
        )
        transient.update { it.copy(message = "目标已保存") }
    }

    fun updateGoalStatus(goalId: String, status: String) = launchQuietAction {
        requireRepository().updateGoalStatus(goalId, status)
        transient.update { it.copy(message = "目标状态：${TodayUiPolicy.goalStatusLabel(status)}") }
    }

    fun deleteGoal(goalId: String) = launchQuietAction {
        requireRepository().deleteGoal(goalId)
        transient.update { it.copy(message = "目标已删除") }
    }

    fun upsertCommitment(commitment: CommitmentEntity) = launchQuietAction {
        require(commitment.title.isNotBlank()) { "请输入承诺名称" }
        require(commitment.targetAmount > 0) { "目标量需大于 0" }
        requireRepository().saveCommitment(commitment.copy(title = commitment.title.trim()))
        transient.update { it.copy(message = "承诺已保存") }
        refreshWeekShortfallsQuietly()
    }

    fun updateCommitmentStatus(commitmentId: String, status: String) = launchQuietAction {
        requireRepository().updateCommitmentStatus(commitmentId, status)
        transient.update { it.copy(message = "承诺状态：${TodayUiPolicy.commitmentStatusLabel(status)}") }
        refreshWeekShortfallsQuietly()
    }

    fun deleteCommitment(commitmentId: String) = launchQuietAction {
        requireRepository().deleteCommitment(commitmentId)
        transient.update { it.copy(message = "承诺已删除") }
        refreshWeekShortfallsQuietly()
    }

    fun upsertRoutineBusyTemplate(template: RoutineBusyTemplateEntity) {
        val validation = TodayUiPolicy.validateRoutineTemplate(
            dayOfWeekMask = template.dayOfWeekMask,
            startMin = template.startMin,
            endMin = template.endMin,
            label = template.label,
        )
        when (validation) {
            is BusyRangeValidation.Invalid -> transient.update { it.copy(message = validation.message) }
            is BusyRangeValidation.Valid -> launchQuietAction {
                requireRepository().saveRoutineBusyTemplate(
                    template.copy(
                        dayOfWeekMask = template.dayOfWeekMask and TodayUiPolicy.ALL_DAYS_MASK,
                        startMin = validation.startMin,
                        endMin = validation.endMin,
                        label = validation.label,
                    ),
                )
                transient.update { it.copy(message = "固定作息忙时已保存") }
                refreshWeekShortfallsQuietly()
            }
        }
    }

    fun toggleRoutineBusyTemplate(id: String, enabled: Boolean) = launchQuietAction {
        requireRepository().setRoutineBusyTemplateEnabled(id, enabled)
        refreshWeekShortfallsQuietly()
    }

    fun deleteRoutineBusyTemplate(id: String) = launchQuietAction {
        requireRepository().deleteRoutineBusyTemplate(id)
        transient.update { it.copy(message = "固定作息忙时已删除") }
        refreshWeekShortfallsQuietly()
    }

    private suspend fun refreshWeekShortfallsQuietly() {
        val repo = currentRepositoryOrNull() ?: return
        val shortfalls = withContext(Dispatchers.IO) {
            runCatching { repo.analyzeCurrentWeekShortfalls() }.getOrNull()
        } ?: return
        transient.update { it.copy(weekShortfalls = shortfalls) }
    }
    // endregion

    // region Stage 1: reminder dual insurance & outbox reconciliation
    fun refreshReminderMode() {
        val repo = currentRepositoryOrNull() ?: return
        val mode = runCatching { repo.reminderDeliveryMode() }.getOrNull() ?: return
        val fallback = runCatching { repo.isCalendarFallbackPreferred() }.getOrDefault(false)
        transient.update { it.copy(reminderDeliveryMode = mode, calendarFallbackPreferred = fallback) }
    }

    fun setCalendarFallbackPreferred(enabled: Boolean) = launchQuietAction {
        val summary = withContext(Dispatchers.IO) { requireRepository().setCalendarFallbackPreferred(enabled) }
        transient.update {
            it.copy(
                outboxSummary = summary,
                message = if (enabled) {
                    "已切换日历兜底提醒，本地闹钟已全部撤销（零双响）"
                } else {
                    "已切回应用精确提醒"
                },
            )
        }
        refreshReminderMode()
    }

    fun retryOutboxReconciliation() = launchQuietAction {
        val summary = withContext(Dispatchers.IO) { requireRepository().retryOutboxReconciliation() }
        transient.update {
            it.copy(
                outboxSummary = summary,
                message = if (summary.hasIssues) {
                    "仍有 ${summary.needsPermissionCount + summary.failedCount} 项待同步" +
                        (summary.lastError?.let { error -> "：$error" } ?: "")
                } else {
                    "同步完成（${summary.syncedCount} 项）"
                },
            )
        }
        refreshReminderMode()
    }

    fun createExactAlarmSettingsIntent(): Intent? =
        currentRepositoryOrNull()?.let { repo -> runCatching { repo.createExactAlarmSettingsIntent() }.getOrNull() }
    // endregion

    // region Stage 2: Profile & Constraint Editing, Trustworthy Health V2, Daily Micro-Review, Calibration & SAF Backup
    fun updateProfileInSettings(
        displayName: String,
        birthDate: String,
        ageBand: String,
        heightCm: Double?,
        weightKg: Double?,
        region: String,
        emergencyNumber: String,
        conditions: String,
        allergies: String,
        preferences: String,
        workSchedule: String,
        sleepHours: Double,
        weeklyBudget: Double?,
    ) = launchAction("个人画像与约束已更新") {
        val repo = requireRepository()
        val existing = state.value.profile
        val gson = Gson()
        val updated = (existing ?: UserProfileEntity()).copy(
            id = 1,
            displayName = displayName.trim(),
            birthDate = birthDate.trim(),
            ageBand = ageBand,
            heightCm = heightCm,
            weightKg = weightKg,
            region = region.trim(),
            emergencyNumber = emergencyNumber.trim(),
            conditionsJson = gson.toJson(splitList(conditions)),
            allergiesJson = gson.toJson(splitList(allergies)),
            preferencesJson = gson.toJson(splitList(preferences)),
            workSchedule = workSchedule.trim(),
            sleepHours = sleepHours.coerceIn(4.0, 14.0),
            weeklyBudget = weeklyBudget,
            timezone = existing?.timezone?.ifBlank { ZoneId.systemDefault().id } ?: ZoneId.systemDefault().id,
            onboardingComplete = true,
            updatedAt = System.currentTimeMillis(),
        )
        repo.saveProfile(updated)
        refreshStage2Diagnostics(repo)
    }

    fun upsertConstraint(
        id: String? = null,
        kind: String,
        details: String,
        isHard: Boolean,
    ) = launchAction("约束已保存") {
        require(details.isNotBlank()) { "请填写约束内容" }
        val repo = requireRepository()
        repo.saveConstraint(
            ConstraintEntity(
                id = id ?: "con-${UUID.randomUUID()}",
                kind = kind.trim().ifBlank { "schedule" },
                details = details.trim(),
                isHard = isHard,
                createdAt = System.currentTimeMillis(),
            ),
        )
        refreshStage2Diagnostics(repo)
    }

    fun deleteConstraint(id: String) = launchAction("约束已删除") {
        val repo = requireRepository()
        repo.deleteConstraint(id)
        refreshStage2Diagnostics(repo)
    }

    fun deleteMedication(id: String) = launchAction("用药记录已删除") {
        val repo = requireRepository()
        repo.deleteMedication(id)
        refreshStage2Diagnostics(repo)
    }

    fun saveQuickSleepAndSteps(
        logicalDate: LocalDate,
        sleepText: String,
        stepsText: String,
    ) = launchAction(null) {
        val sleepVal = sleepText.trim().takeIf(String::isNotEmpty)?.let {
            it.toDoubleOrNull() ?: error("睡眠时长必须是有效数字")
        }
        val stepsVal = stepsText.trim().takeIf(String::isNotEmpty)?.let {
            it.toDoubleOrNull() ?: error("步数必须是有效数字")
        }
        require(sleepVal != null || stepsVal != null) { "请至少填写昨晚睡眠或今日步数之一" }
        val repo = requireRepository()
        val warnings = repo.saveQuickSleepAndSteps(
            logicalDate = logicalDate,
            sleepHours = sleepVal,
            steps = stepsVal,
        )
        refreshCalibrationQuietly(repo)
        refreshStage2Diagnostics(repo)
        val msg = if (warnings.isEmpty()) {
            "已保存 $logicalDate 的健康快录"
        } else {
            warnings.joinToString("；")
        }
        transient.update { it.copy(message = msg) }
    }

    fun saveHealthRecordV2(
        kind: String,
        rawValueText: String,
        rawUnit: String,
        measurementContext: String = HealthMeasurementContext.UNSPECIFIED,
        granularity: String = HealthGranularity.INSTANT,
        logicalDate: LocalDate = LocalDate.now(),
    ) = launchAction(null) {
        val value = rawValueText.trim().toDoubleOrNull() ?: error("请输入有效数值")
        val repo = requireRepository()
        val (_, warning) = repo.saveHealthRecordV2(
            rawKind = kind,
            rawValue = value,
            rawUnit = rawUnit,
            measurementContext = measurementContext,
            granularity = granularity,
            logicalDate = logicalDate,
        )
        refreshCalibrationQuietly(repo)
        refreshStage2Diagnostics(repo)
        transient.update { it.copy(message = warning ?: "健康记录已保存") }
    }

    fun saveBloodPressurePair(
        systolicText: String,
        diastolicText: String,
        logicalDate: LocalDate = LocalDate.now(),
        measurementContext: String = HealthMeasurementContext.RESTING,
    ) = launchAction(null) {
        val sys = systolicText.trim().toDoubleOrNull() ?: error("请输入有效收缩压")
        val dia = diastolicText.trim().toDoubleOrNull() ?: error("请输入有效舒张压")
        val repo = requireRepository()
        val warnings = repo.saveBloodPressurePair(sys, dia, logicalDate, measurementContext)
        refreshStage2Diagnostics(repo)
        transient.update { it.copy(message = warnings.firstOrNull() ?: "血压记录已成组保存") }
    }

    fun confirmHealthRecordV2Unit(recordId: String, unit: String) = launchAction(null) {
        val repo = requireRepository()
        val warn = repo.confirmHealthRecordV2Unit(recordId, unit)
        transient.update { it.copy(message = warn ?: "已确认单位并完成标准化换算") }
    }

    fun confirmHealthRecordV2Outlier(recordId: String) = launchAction("已确认该条健康记录") {
        requireRepository().confirmHealthRecordV2Outlier(recordId)
    }

    fun updateHealthRecordV2(
        recordId: String,
        rawValueText: String,
        rawUnit: String,
        context: String,
        logicalDate: LocalDate,
    ) = launchAction(null) {
        val value = rawValueText.trim().toDoubleOrNull() ?: error("请输入有效数值")
        val repo = requireRepository()
        val warn = repo.updateHealthRecordV2(recordId, value, rawUnit, context, logicalDate)
        refreshCalibrationQuietly(repo)
        transient.update { it.copy(message = warn ?: "健康记录已更新") }
    }

    fun deleteHealthRecordV2(recordId: String) = launchAction("健康记录已删除") {
        val repo = requireRepository()
        repo.deleteHealthRecordV2(recordId)
        refreshCalibrationQuietly(repo)
    }

    fun saveDailyMicroReview(
        logicalDate: LocalDate = LocalDate.now(),
        overallEnergy: String?,
        regimeTag: String,
        note: String,
    ) = launchAction("晚间微复盘已保存") {
        val repo = requireRepository()
        repo.saveDailyReview(logicalDate, overallEnergy, regimeTag, note)
        refreshCalibrationQuietly(repo)
        refreshStage2Diagnostics(repo)
    }

    fun markAnomalyPeriod(startDate: LocalDate, endDate: LocalDate, regimeTag: String) =
        launchAction("已隔离异常周期，不拉低常态校准") {
            val repo = requireRepository()
            repo.markAnomalyRegimeRange(startDate, endDate, regimeTag)
            transient.update { it.copy(anomalyPromptDismissed = true) }
            refreshCalibrationQuietly(repo)
        }

    fun dismissAnomalyPrompt() = transient.update { it.copy(anomalyPromptDismissed = true) }

    fun dismissBackupReminder() = transient.update { it.copy(backupReminderDismissed = true) }

    fun refreshCalibration() = launchQuietAction {
        val repo = currentRepositoryOrNull() ?: return@launchQuietAction
        refreshCalibrationQuietly(repo)
    }

    fun resetCalibrationCategory(statKey: String, statType: String) =
        launchAction("已重置该类校准参数，将重新从冷启动积累") {
            val repo = requireRepository()
            repo.resetCalibrationCategory(statKey, statType)
            refreshCalibrationQuietly(repo)
        }

    fun setCalendarMaskSensitive(enabled: Boolean) = launchQuietAction {
        val repo = currentRepositoryOrNull() ?: return@launchQuietAction
        repo.setCalendarMaskSensitiveEnabled(enabled)
        transient.update {
            it.copy(
                calendarMaskSensitive = enabled,
                message = if (enabled) {
                    "日历脱敏已开启：健康/用药事项写入系统日历将显示为「个人安排」"
                } else {
                    "日历脱敏已关闭：写入专属日历将显示原始标题"
                },
            )
        }
    }

    fun saveSafBackupTree(uri: Uri) = launchAction("已记住 SAF 加密备份目录（将自动滚动保留最近 5 份 .lhpenc）") {
        val repo = requireRepository()
        repo.saveSafBackupTree(uri)
        refreshStage2Diagnostics(repo)
    }

    fun clearSafBackupTree() = launchAction("已清除默认 SAF 备份目录") {
        val repo = requireRepository()
        repo.clearSafBackupTree()
        refreshStage2Diagnostics(repo)
    }

    fun exportLhpEncToUri(uri: Uri, password: CharArray) = launchSensitiveAction(password) { repo ->
        repo.exportEncryptedLhpEncToUri(uri, password)
        refreshStage2Diagnostics(repo)
        transient.update {
            it.copy(
                backupReminderDismissed = true,
                message = "本地 .lhpenc 加密备份导出成功（AES-256-GCM）",
            )
        }
    }

    fun exportLhpEncToSafTree(password: CharArray) = launchSensitiveAction(password) { repo ->
        val fileName = repo.exportEncryptedLhpEncToSafTree(password)
        refreshStage2Diagnostics(repo)
        transient.update {
            it.copy(
                backupReminderDismissed = true,
                message = "已一键落盘 $fileName（自动保留最近 5 份滚动加密包）",
            )
        }
    }

    fun restoreFromLhpEncUri(uri: Uri, password: CharArray) = launchSensitiveAction(password) { repo ->
        val result = repo.restoreFromLhpEncUri(uri, password)
        refreshCalibrationQuietly(repo)
        refreshStage2Diagnostics(repo)
        transient.update { it.copy(message = "已从本地加密备份恢复 · ${result.userMessage()}") }
    }

    /** Emergency recovery from `.lhpenc` when DB failed to open (called from DatabaseRecoveryScreen). */
    fun recoverDatabaseFromLhpEnc(uri: Uri, password: CharArray) {
        viewModelScope.launch {
            transient.update { it.copy(loading = true, message = null) }
            try {
                val summary = app.recoverDatabaseFromLhpEnc(uri, password)
                transient.update { it.copy(message = summary) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                transient.update { it.copy(message = userFacingMessage(error)) }
            } finally {
                password.fill('\u0000')
                transient.update { it.copy(loading = false) }
            }
        }
    }

    fun refreshOriginOsDiagnostics() = launchQuietAction {
        val repo = currentRepositoryOrNull() ?: return@launchQuietAction
        refreshStage2Diagnostics(repo)
    }

    fun createBatteryOptimizationSettingsIntent(): Intent? =
        currentRepositoryOrNull()?.createBatteryOptimizationSettingsIntent()

    fun createAppDetailsSettingsIntent(): Intent? =
        currentRepositoryOrNull()?.createAppDetailsSettingsIntent()

    private suspend fun refreshCalibrationQuietly(repo: AppRepository) {
        runCatching {
            val report = withContext(Dispatchers.Default) {
                repo.evaluateCalibration(today = LocalDate.now(), persistStats = true)
            }
            transient.update { it.copy(calibrationReport = report) }
        }
    }

    private fun refreshStage2Diagnostics(repo: AppRepository) {
        transient.update {
            it.copy(
                safBackupState = repo.readSafBackupState(),
                calendarMaskSensitive = repo.isCalendarMaskSensitiveEnabled(),
                originOsDiagnostics = repo.collectOriginOsDiagnostics(),
            )
        }
    }
    // endregion

    private fun launchQuietAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                transient.update { state -> state.copy(message = userFacingMessage(error)) }
            }
        }
    }

    private fun currentRepositoryOrNull(): AppRepository? =
        (app.bootstrapState.value as? DatabaseInitState.Ready)?.value

    private fun requireRepository(): AppRepository =
        currentRepositoryOrNull() ?: error("本地数据库尚未就绪，请稍候重试")

    private suspend fun updateCompanionStatus(repo: AppRepository) {
        try {
            val status = repo.companionStatus()
            transient.update {
                it.copy(
                    companionProviderId = status.activeProvider,
                    companionProvider = status.providerDisplayName,
                    companionProviderThirdParty = status.providerIsThirdParty,
                    companionConnectionError = null,
                    aiConfigured = status.aiConfigured,
                )
            }
        } catch (error: Exception) {
            transient.update {
                it.copy(
                    companionConnectionError = "电脑中转暂时离线",
                    aiConfigured = false,
                )
            }
            throw error
        }
    }

    private fun launchSensitiveAction(
        secret: CharArray,
        action: suspend (AppRepository) -> Unit,
    ) {
        var job: Job? = null
        try {
            job = viewModelScope.launch {
                transient.update { it.copy(loading = true, message = null) }
                try {
                    action(requireRepository())
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    transient.update { state ->
                        state.copy(message = userFacingMessage(error))
                    }
                } finally {
                    secret.fill('\u0000')
                    transient.update { it.copy(loading = false) }
                }
            }
            job.invokeOnCompletion {
                secret.fill('\u0000')
            }
        } finally {
            if (job == null) {
                secret.fill('\u0000')
            }
        }
    }

    private fun launchAction(success: String?, action: suspend () -> Unit) {
        viewModelScope.launch {
            transient.update { it.copy(loading = true, message = null) }
            try {
                action()
                if (success != null) transient.update { state -> state.copy(message = success) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                transient.update { state ->
                    state.copy(message = userFacingMessage(error))
                }
            } finally {
                transient.update { it.copy(loading = false) }
            }
        }
    }

    private fun userFacingMessage(error: Throwable): String {
        if (error is HttpException) {
            val detail = runCatching {
                @Suppress("UNCHECKED_CAST")
                (Gson().fromJson(error.response()?.errorBody()?.string(), Map::class.java)["detail"] as? String)
            }.getOrNull()
            return detail ?: "电脑中转请求失败（${error.code()}）"
        }
        return when (error) {
            is StepCounterTimeoutException ->
                "暂未读取到本机计步器数据，请保持应用打开并走动几步后重试"
            is StepCounterUnavailableException ->
                "本机没有可用的硬件计步器，请使用 Health Connect 或手工记录"
            is SocketTimeoutException -> "连接超时，请确认电脑中转和 Tailscale 在线"
            is IOException -> "无法连接电脑中转，请确认电脑和 Tailscale 在线"
            else -> error.message ?: "操作失败，请稍后重试"
        }
    }

    private fun splitList(value: String): List<String> = value
        .split(',', '，', '\n')
        .map(String::trim)
        .filter(String::isNotBlank)

    private data class PersonalData(
        val profile: UserProfileEntity? = null,
        val goals: List<LifeGoalEntity> = emptyList(),
        val healthRecords: List<HealthRecordEntity> = emptyList(),
        val medications: List<MedicationEntity> = emptyList(),
    )

    private data class PlanningData(
        val plans: List<PlanEntity> = emptyList(),
        val planItems: List<PlanItemEntity> = emptyList(),
    )

    private data class CommitmentData(
        val allGoals: List<LifeGoalEntity> = emptyList(),
        val commitments: List<CommitmentEntity> = emptyList(),
        val ledger: List<CompletionLedgerEntity> = emptyList(),
        val weekProgress: Map<String, CommitmentProgress> = emptyMap(),
    )

    private data class BusyData(
        val routineBusyTemplates: List<RoutineBusyTemplateEntity> = emptyList(),
        val adHocBusyBlocks: List<AdHocBusyBlockEntity> = emptyList(),
        val syncOutbox: List<SyncOutboxEntity> = emptyList(),
    )

    private data class Stage2Data(
        val constraints: List<ConstraintEntity> = emptyList(),
        val healthRecordsV2: List<HealthRecordV2Entity> = emptyList(),
        val dailyReviews: List<DailyReviewEntity> = emptyList(),
        val calibrationStats: List<CalibrationStatEntity> = emptyList(),
        val stepAnchors: List<StepAnchorEntity> = emptyList(),
    )

    private data class RepositorySnapshot(
        val databaseState: DatabaseInitState<AppRepository>,
        val repository: AppRepository? = null,
        val profileLoaded: Boolean = false,
        val personal: PersonalData = PersonalData(),
        val planning: PlanningData = PlanningData(),
        val commitment: CommitmentData = CommitmentData(),
        val busy: BusyData = BusyData(),
        val stage2: Stage2Data = Stage2Data(),
    )
}

/**
 * Converts the optional daily report fields into records while rejecting any
 * non-empty value that cannot be parsed. Blank fields are intentionally
 * allowed so users can enter only the metrics available in vivo Health.
 */
internal fun parseManualHealthDailyReport(entries: Map<String, String>): List<ManualHealthValue> {
    val values = entries.mapNotNull { (kind, rawValue) ->
        val normalized = rawValue.trim()
        if (normalized.isBlank()) return@mapNotNull null
        val value = normalized.toDoubleOrNull()
            ?: error("手环数据“${manualHealthLabel(kind)}”必须是有效数值")
        ManualHealthValue(kind, value, manualHealthUnit(kind))
    }
    require(values.isNotEmpty()) { "请至少填写一项手环数据" }
    require(values.all { it.value.isFinite() && it.value >= 0.0 }) {
        "手环数据必须是非负数值"
    }
    return values
}

private fun manualHealthUnit(kind: String): String = when (kind) {
    "weight" -> "kg"
    "sleep" -> "小时"
    "heart_rate", "resting_heart_rate" -> "bpm"
    "steps" -> "步"
    "distance" -> "km"
    "active_calories" -> "kcal"
    else -> ""
}

private fun manualHealthLabel(kind: String): String = when (kind) {
    "weight" -> "体重"
    "sleep" -> "睡眠"
    "heart_rate" -> "心率"
    "resting_heart_rate" -> "静息心率"
    "steps" -> "步数"
    "distance" -> "距离"
    "active_calories" -> "活动热量"
    else -> kind
}
