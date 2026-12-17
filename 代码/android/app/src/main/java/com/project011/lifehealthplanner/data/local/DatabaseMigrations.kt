package com.project011.lifehealthplanner.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DatabaseMigrations {
    val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
        // 1. Safe non-destructive extension of plan_items (12 incremental columns + commitmentId index).
        "ALTER TABLE `plan_items` ADD COLUMN `commitmentId` TEXT",
        "ALTER TABLE `plan_items` ADD COLUMN `estimatedMinutes` INTEGER NOT NULL DEFAULT 30",
        "ALTER TABLE `plan_items` ADD COLUMN `intensityLevel` TEXT NOT NULL DEFAULT 'light'",
        "ALTER TABLE `plan_items` ADD COLUMN `splittable` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `plan_items` ADD COLUMN `minChunkMinutes` INTEGER NOT NULL DEFAULT 25",
        "ALTER TABLE `plan_items` ADD COLUMN `setupCommuteMinutes` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `plan_items` ADD COLUMN `recoveryMinutes` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `plan_items` ADD COLUMN `isLocked` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `plan_items` ADD COLUMN `postponeCount` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `plan_items` ADD COLUMN `dependsOnJson` TEXT NOT NULL DEFAULT '[]'",
        "ALTER TABLE `plan_items` ADD COLUMN `version` INTEGER NOT NULL DEFAULT 1",
        "ALTER TABLE `plan_items` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0",
        "UPDATE `plan_items` SET " +
            "`estimatedMinutes` = MAX(15, CAST((`endAt` - `startAt`) / 60000 AS INTEGER)), " +
            "`updatedAt` = COALESCE(" +
            "(SELECT `plans`.`createdAt` FROM `plans` WHERE `plans`.`id` = `plan_items`.`planId`), " +
            "CASE WHEN `startAt` > 0 THEN `startAt` ELSE 0 END" +
            ") " +
            "WHERE `updatedAt` = 0",
        "CREATE INDEX IF NOT EXISTS `index_plan_items_commitmentId` ON `plan_items` (`commitmentId`)",

        // 2. Stage 1 core tables (commitments, completion_ledger, busy blocks, receipts, sync_outbox).
        "CREATE TABLE IF NOT EXISTS `commitments` (" +
            "`id` TEXT NOT NULL, " +
            "`goalId` TEXT, " +
            "`kind` TEXT NOT NULL, " +
            "`unit` TEXT NOT NULL, " +
            "`targetAmount` INTEGER NOT NULL, " +
            "`minSessionMinutes` INTEGER NOT NULL, " +
            "`periodKey` TEXT NOT NULL, " +
            "`timezone` TEXT NOT NULL, " +
            "`domain` TEXT NOT NULL, " +
            "`title` TEXT NOT NULL, " +
            "`priority` INTEGER NOT NULL, " +
            "`splittable` INTEGER NOT NULL, " +
            "`minChunkMinutes` INTEGER NOT NULL, " +
            "`defaultDurationMinutes` INTEGER NOT NULL, " +
            "`energyDemand` TEXT NOT NULL, " +
            "`intensityLevel` TEXT NOT NULL, " +
            "`deadlineAt` INTEGER, " +
            "`status` TEXT NOT NULL, " +
            "`version` INTEGER NOT NULL, " +
            "`changeReason` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`), " +
            "FOREIGN KEY(`goalId`) REFERENCES `life_goals`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL " +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_commitments_goalId` ON `commitments` (`goalId`)",
        "CREATE INDEX IF NOT EXISTS `index_commitments_periodKey` ON `commitments` (`periodKey`)",
        "CREATE INDEX IF NOT EXISTS `index_commitments_status` ON `commitments` (`status`)",
        "CREATE INDEX IF NOT EXISTS `index_commitments_kind` ON `commitments` (`kind`)",

        "CREATE TABLE IF NOT EXISTS `completion_ledger` (" +
            "`operationId` TEXT NOT NULL, " +
            "`planItemId` TEXT NOT NULL, " +
            "`commitmentId` TEXT, " +
            "`actionType` TEXT NOT NULL, " +
            "`actualMinutes` INTEGER, " +
            "`isEstimated` INTEGER NOT NULL, " +
            "`countsAsSession` INTEGER NOT NULL, " +
            "`effectiveDate` TEXT NOT NULL, " +
            "`effectiveWeek` TEXT NOT NULL, " +
            "`originalCommitmentWeek` TEXT NOT NULL, " +
            "`deferralReason` TEXT, " +
            "`difficulty` INTEGER, " +
            "`energy` INTEGER, " +
            "`revokedByOperationId` TEXT, " +
            "`note` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`operationId`), " +
            "FOREIGN KEY(`planItemId`) REFERENCES `plan_items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
            "FOREIGN KEY(`commitmentId`) REFERENCES `commitments`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL " +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_completion_ledger_planItemId` ON `completion_ledger` (`planItemId`)",
        "CREATE INDEX IF NOT EXISTS `index_completion_ledger_commitmentId` ON `completion_ledger` (`commitmentId`)",
        "CREATE INDEX IF NOT EXISTS `index_completion_ledger_effectiveWeek` ON `completion_ledger` (`effectiveWeek`)",
        "CREATE INDEX IF NOT EXISTS `index_completion_ledger_originalCommitmentWeek` ON `completion_ledger` (`originalCommitmentWeek`)",
        "CREATE INDEX IF NOT EXISTS `index_completion_ledger_createdAt` ON `completion_ledger` (`createdAt`)",

        "CREATE TABLE IF NOT EXISTS `routine_busy_templates` (" +
            "`id` TEXT NOT NULL, " +
            "`dayOfWeekMask` INTEGER NOT NULL, " +
            "`startMin` INTEGER NOT NULL, " +
            "`endMin` INTEGER NOT NULL, " +
            "`label` TEXT NOT NULL, " +
            "`enabled` INTEGER NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`)" +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_routine_busy_templates_enabled` ON `routine_busy_templates` (`enabled`)",

        "CREATE TABLE IF NOT EXISTS `ad_hoc_busy_blocks` (" +
            "`id` TEXT NOT NULL, " +
            "`logicalDate` TEXT NOT NULL, " +
            "`startMin` INTEGER NOT NULL, " +
            "`endMin` INTEGER NOT NULL, " +
            "`label` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`)" +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_ad_hoc_busy_blocks_logicalDate` ON `ad_hoc_busy_blocks` (`logicalDate`)",

        "CREATE TABLE IF NOT EXISTS `action_receipts` (" +
            "`operationId` TEXT NOT NULL, " +
            "`commandType` TEXT NOT NULL, " +
            "`targetId` TEXT NOT NULL, " +
            "`expectedVersion` INTEGER NOT NULL, " +
            "`status` TEXT NOT NULL, " +
            "`reversePayloadJson` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`operationId`)" +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_action_receipts_targetId` ON `action_receipts` (`targetId`)",
        "CREATE INDEX IF NOT EXISTS `index_action_receipts_createdAt` ON `action_receipts` (`createdAt`)",

        "CREATE TABLE IF NOT EXISTS `sync_outbox` (" +
            "`outboxId` TEXT NOT NULL, " +
            "`targetType` TEXT NOT NULL, " +
            "`planItemId` TEXT NOT NULL, " +
            "`itemVersion` INTEGER NOT NULL, " +
            "`desiredAction` TEXT NOT NULL, " +
            "`syncStatus` TEXT NOT NULL, " +
            "`retryCount` INTEGER NOT NULL, " +
            "`lastError` TEXT NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`outboxId`), " +
            "FOREIGN KEY(`planItemId`) REFERENCES `plan_items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE " +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_sync_outbox_planItemId` ON `sync_outbox` (`planItemId`)",
        "CREATE INDEX IF NOT EXISTS `index_sync_outbox_syncStatus` ON `sync_outbox` (`syncStatus`)",
        "CREATE INDEX IF NOT EXISTS `index_sync_outbox_targetType` ON `sync_outbox` (`targetType`)",
        "CREATE INDEX IF NOT EXISTS `index_sync_outbox_updatedAt` ON `sync_outbox` (`updatedAt`)",
    )

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_1_2_STATEMENTS.forEach(db::execSQL)
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)
}

object DatabaseMigrationBackup {
    const val MIGRATION_PREFS_NAME = "database_migration_state"
    const val KEY_SCHEMA_VERSION = "schema_version"
    const val TARGET_SCHEMA_VERSION = 2
    const val V1_BACKUP_SUFFIX = ".v1.bak"
    const val V1_BACKUP_FILE_NAME = "${AppDatabase.DATABASE_NAME}$V1_BACKUP_SUFFIX"

    private const val COPY_BUFFER_BYTES = 64 * 1024
    private val BACKUP_LOCK = Any()

    fun defaultV1BackupFile(databaseFile: File): File =
        File(databaseFile.parentFile, "${databaseFile.name}$V1_BACKUP_SUFFIX")

    /**
     * Preserves an immutable pre-v2 cold snapshot (`life-health.db.v1.bak`) before Room executes
     * `MIGRATION_1_2`. Never modifies or deletes the original database file, and skips idempotently
     * once migrated or once the initial v1 snapshot already exists.
     */
    fun backupBeforeV2MigrationIfNeeded(
        databaseFile: File,
        backupFile: File = defaultV1BackupFile(databaseFile),
        alreadyMigratedToV2: Boolean,
    ): Boolean = synchronized(BACKUP_LOCK) {
        if (alreadyMigratedToV2) return false
        if (!databaseFile.exists() || !databaseFile.isFile || databaseFile.length() <= 0L) return false
        if (backupFile.exists()) return false

        val parentDir = backupFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }

        copyAtomicallyIfAbsent(source = databaseFile, destination = backupFile)

        // Best-effort companion WAL/SHM cold snapshots alongside the primary DB file.
        listOf("-wal", "-shm").forEach { suffix ->
            val companionSource = File(databaseFile.parentFile, "${databaseFile.name}$suffix")
            val companionBackup = File(backupFile.parentFile, "${backupFile.name}$suffix")
            if (companionSource.exists() &&
                companionSource.isFile &&
                companionSource.length() > 0L &&
                !companionBackup.exists()
            ) {
                runCatching {
                    copyAtomicallyIfAbsent(source = companionSource, destination = companionBackup)
                }
            }
        }
        true
    }

    private fun copyAtomicallyIfAbsent(source: File, destination: File) {
        val dir = destination.parentFile ?: File(".")
        val tempFile = File.createTempFile("${destination.name}.", ".tmp", dir)
        var moved = false
        try {
            FileInputStream(source).use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output, bufferSize = COPY_BUFFER_BYTES)
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
            if (destination.exists()) return
            try {
                Files.move(
                    tempFile.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                )
                moved = true
            } catch (_: AtomicMoveNotSupportedException) {
                moveNonAtomic(tempFile, destination)
                moved = true
            } catch (_: UnsupportedOperationException) {
                moveNonAtomic(tempFile, destination)
                moved = true
            }
        } finally {
            if (!moved && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun moveNonAtomic(tempFile: File, destination: File) {
        if (destination.exists()) return
        if (!tempFile.renameTo(destination)) {
            throw IOException("Failed to move v1 migration backup into place: ${destination.path}")
        }
    }
}
