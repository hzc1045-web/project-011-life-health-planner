package com.project011.lifehealthplanner

import android.app.Application
import android.net.Uri
import com.project011.lifehealthplanner.backup.BackupV2Codec
import com.project011.lifehealthplanner.backup.LocalBackupPreferences
import com.project011.lifehealthplanner.calendar.CalendarManager
import com.project011.lifehealthplanner.data.AppRepository
import com.project011.lifehealthplanner.data.local.AppDatabase
import com.project011.lifehealthplanner.data.local.DatabaseBootstrapController
import com.project011.lifehealthplanner.data.local.DatabaseInitState
import com.project011.lifehealthplanner.health.HealthConnectManager
import com.project011.lifehealthplanner.notifications.ReminderRescheduleHook
import com.project011.lifehealthplanner.notifications.ReminderWorker
import com.project011.lifehealthplanner.security.AndroidDeviceCredentialChecker
import com.project011.lifehealthplanner.security.AppLockController
import com.project011.lifehealthplanner.security.DeviceCredentialChecker
import com.project011.lifehealthplanner.security.SecurePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class LifeHealthApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val appLockController: AppLockController = AppLockController()
    val deviceCredentialChecker: DeviceCredentialChecker = AndroidDeviceCredentialChecker(this)
    val healthConnectManager: HealthConnectManager by lazy { HealthConnectManager(this) }
    val localBackupPreferences: LocalBackupPreferences by lazy { LocalBackupPreferences(this) }

    private val databaseBootstrapController: DatabaseBootstrapController<AppRepository> by lazy {
        DatabaseBootstrapController(
            scope = applicationScope,
            ioDispatcher = Dispatchers.IO,
            inspectDatabaseFile = { AppDatabase.inspectDatabaseFile(this) },
            open = {
                val database = AppDatabase.openVerified(this)
                AppRepository(
                    context = this,
                    database = database,
                    securePreferences = SecurePreferences(this),
                    healthConnect = healthConnectManager,
                    calendar = CalendarManager(this),
                    backupPreferences = localBackupPreferences,
                )
            },
        )
    }

    val bootstrapState: StateFlow<DatabaseInitState<AppRepository>>
        get() = databaseBootstrapController.state

    override fun onCreate() {
        super.onCreate()
        appLockController.attachToProcessLifecycle()
        ReminderRescheduleHook.register { _, _ ->
            databaseBootstrapController.startIfNeeded()
            val terminalState = bootstrapState.first { it !is DatabaseInitState.Opening }
            if (terminalState is DatabaseInitState.Ready) {
                terminalState.value.rescheduleExactRemindersAfterSystemEvent()
            }
        }
        databaseBootstrapController.startIfNeeded()
        runCatching { ReminderWorker.createChannel(this) }
        runCatching { ReminderWorker.scheduleDailyReview(this) }
    }

    fun retryDatabaseInit() {
        databaseBootstrapController.retry()
    }

    /**
     * Disaster recovery from a local `.lhpenc` backup when Keystore or DB open fails (T14):
     * 1. Decrypts and validates the entire backup in memory sandbox FIRST (if password is wrong or
     *    file is tampered, throws immediately with ZERO change to the preserved DB file!).
     * 2. Archives the unreadable `life-health.db` to `life-health.db.corrupt.<ts>.bak` (never deletes).
     * 3. Re-initializes a fresh encrypted DB via [DatabaseBootstrapController] and atomically restores
     *    the validated bundle.
     */
    suspend fun recoverDatabaseFromLhpEnc(uri: Uri, password: CharArray): String {
        return try {
            withContext(Dispatchers.IO) {
                val rawText = localBackupPreferences.readTextFromUri(uri)
                val validated = BackupV2Codec.decryptAndValidateInSandbox(rawText, password)
                val archived = localBackupPreferences.preserveCorruptDbAndPrepareFreshRecovery()
                databaseBootstrapController.retry()
                val terminal = bootstrapState.first { it !is DatabaseInitState.Opening }
                when (terminal) {
                    is DatabaseInitState.Ready -> {
                        val result = terminal.value.restoreValidatedBundle(validated)
                        val archiveNote = archived?.let { "（原库已保留为 ${it.name}）" }.orEmpty()
                        "已从 .lhpenc 加密备份安全恢复数据$archiveNote · ${result.userMessage()}"
                    }
                    is DatabaseInitState.Failed -> {
                        error("新建数据库失败：${terminal.info.userMessage}")
                    }
                    DatabaseInitState.Opening -> error("数据库仍在初始化中")
                }
            }
        } finally {
            password.fill('\u0000')
        }
    }
}
