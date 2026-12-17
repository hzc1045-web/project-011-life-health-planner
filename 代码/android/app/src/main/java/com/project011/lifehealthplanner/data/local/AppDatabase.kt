package com.project011.lifehealthplanner.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        UserProfileEntity::class,
        HealthRecordEntity::class,
        MedicationEntity::class,
        LifeGoalEntity::class,
        ConstraintEntity::class,
        PlanEntity::class,
        PlanItemEntity::class,
        CheckInEntity::class,
        RiskAlertEntity::class,
        CalendarLinkEntity::class,
        AiConsentReceiptEntity::class,
        BackupManifestEntity::class,
        CommitmentEntity::class,
        CompletionLedgerEntity::class,
        RoutineBusyTemplateEntity::class,
        AdHocBusyBlockEntity::class,
        ActionReceiptEntity::class,
        SyncOutboxEntity::class,
        HealthRecordV2Entity::class,
        DailyReviewEntity::class,
        CalibrationStatEntity::class,
        StepAnchorEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AppDao

    companion object {
        const val DATABASE_NAME = "life-health.db"

        fun inspectDatabaseFile(context: Context): DatabaseFileSnapshot {
            val appContext = context.applicationContext ?: context
            val databaseFile = appContext.getDatabasePath(DATABASE_NAME)
            val exists = databaseFile.exists()
            return DatabaseFileSnapshot(
                exists = exists,
                sizeBytes = if (exists) databaseFile.length().coerceAtLeast(0L) else 0L,
            )
        }

        fun openVerified(context: Context): AppDatabase {
            val appContext = context.applicationContext ?: context
            System.loadLibrary("sqlcipher")
            val migrationPrefs = appContext.getSharedPreferences(
                DatabaseMigrationBackup.MIGRATION_PREFS_NAME,
                Context.MODE_PRIVATE,
            )
            val recordedSchemaVersion = migrationPrefs.getInt(
                DatabaseMigrationBackup.KEY_SCHEMA_VERSION,
                0,
            )
            val databaseFile = appContext.getDatabasePath(DATABASE_NAME)
            val v1BackupFile = DatabaseMigrationBackup.defaultV1BackupFile(databaseFile)
            val v2BackupFile = DatabaseMigrationBackup.defaultV2BackupFile(databaseFile)
            val passphrase = DatabaseKeyManager(appContext).getOrCreatePassphrase()
            var passphraseCopy: ByteArray? = null
            var database: AppDatabase? = null
            try {
                DatabaseMigrationBackup.backupBeforeV2MigrationIfNeeded(
                    databaseFile = databaseFile,
                    backupFile = v1BackupFile,
                    alreadyMigratedToV2 = recordedSchemaVersion >= DatabaseMigrationBackup.V2_SCHEMA_VERSION,
                )
                DatabaseMigrationBackup.backupBeforeV3MigrationIfNeeded(
                    databaseFile = databaseFile,
                    backupFile = v2BackupFile,
                    recordedSchemaVersion = recordedSchemaVersion,
                )
                passphraseCopy = passphrase.copyOf()
                database = Room.databaseBuilder(appContext, AppDatabase::class.java, DATABASE_NAME)
                    .openHelperFactory(SupportOpenHelperFactory(passphraseCopy))
                    .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                    .build()
                database.openHelper.writableDatabase
                if (recordedSchemaVersion < DatabaseMigrationBackup.TARGET_SCHEMA_VERSION) {
                    migrationPrefs.edit()
                        .putInt(
                            DatabaseMigrationBackup.KEY_SCHEMA_VERSION,
                            DatabaseMigrationBackup.TARGET_SCHEMA_VERSION,
                        )
                        .apply()
                }
                return database
            } catch (error: Throwable) {
                runCatching { database?.close() }
                passphraseCopy?.fill(0)
                throw error
            } finally {
                passphrase.fill(0)
            }
        }

        fun build(context: Context): AppDatabase = openVerified(context)
    }
}
