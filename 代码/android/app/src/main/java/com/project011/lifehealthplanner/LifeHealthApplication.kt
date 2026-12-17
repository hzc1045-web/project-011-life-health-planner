package com.project011.lifehealthplanner

import android.app.Application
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

class LifeHealthApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val appLockController: AppLockController = AppLockController()
    val deviceCredentialChecker: DeviceCredentialChecker = AndroidDeviceCredentialChecker(this)
    val healthConnectManager: HealthConnectManager by lazy { HealthConnectManager(this) }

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
}
