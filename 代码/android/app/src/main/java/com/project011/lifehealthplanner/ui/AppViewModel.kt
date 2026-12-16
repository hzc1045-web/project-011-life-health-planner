package com.project011.lifehealthplanner.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.project011.lifehealthplanner.LifeHealthApplication
import com.project011.lifehealthplanner.data.AppRepository
import com.project011.lifehealthplanner.data.IQOO_WATCH_DAILY_SOURCE
import com.project011.lifehealthplanner.data.ManualHealthValue
import com.project011.lifehealthplanner.data.local.DatabaseInitState
import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.data.local.LifeGoalEntity
import com.project011.lifehealthplanner.data.local.MedicationEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.UserProfileEntity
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
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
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
                combine(personalData, planningData) { personal, planning ->
                    RepositorySnapshot(
                        databaseState = dbState,
                        repository = repo,
                        profileLoaded = true,
                        personal = personal,
                        planning = planning,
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

    /** Reads the phone hardware counter; this remains usable without Health Connect. */
    fun readOnDeviceSteps() = launchAction(null) {
        val snapshot = requireRepository().readOnDeviceSteps()
        transient.update {
            it.copy(
                onDeviceStepPermissionGranted = true,
                message = "已读取本机步数 ${snapshot.stepsSinceBoot} 步（自最近一次开机累计；不含 vivo/iQOO 历史数据）",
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

    private data class RepositorySnapshot(
        val databaseState: DatabaseInitState<AppRepository>,
        val repository: AppRepository? = null,
        val profileLoaded: Boolean = false,
        val personal: PersonalData = PersonalData(),
        val planning: PlanningData = PlanningData(),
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
