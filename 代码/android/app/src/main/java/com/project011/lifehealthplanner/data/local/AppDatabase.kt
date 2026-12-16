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
    ],
    version = 1,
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
            val passphrase = DatabaseKeyManager(appContext).getOrCreatePassphrase()
            var passphraseCopy: ByteArray? = null
            var database: AppDatabase? = null
            try {
                passphraseCopy = passphrase.copyOf()
                database = Room.databaseBuilder(appContext, AppDatabase::class.java, DATABASE_NAME)
                    .openHelperFactory(SupportOpenHelperFactory(passphraseCopy))
                    .build()
                database.openHelper.writableDatabase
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
