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

    val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
        // Stage 2 trustworthy health, micro-review, Bayesian calibration, and step anchor tables.
        "CREATE TABLE IF NOT EXISTS `health_records_v2` (" +
            "`id` TEXT NOT NULL, " +
            "`kind` TEXT NOT NULL, " +
            "`measurementGroupId` TEXT, " +
            "`rawValue` REAL NOT NULL, " +
            "`rawUnit` TEXT NOT NULL, " +
            "`canonicalValue` REAL, " +
            "`canonicalUnit` TEXT NOT NULL, " +
            "`measurementContext` TEXT NOT NULL, " +
            "`granularity` TEXT NOT NULL, " +
            "`logicalDate` TEXT NOT NULL, " +
            "`observedStartAt` INTEGER NOT NULL, " +
            "`observedEndAt` INTEGER NOT NULL, " +
            "`recordedAt` INTEGER NOT NULL, " +
            "`timezone` TEXT NOT NULL, " +
            "`source` TEXT NOT NULL, " +
            "`verificationState` TEXT NOT NULL, " +
            "`rawSourceExcerpt` TEXT NOT NULL, " +
            "PRIMARY KEY(`id`)" +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_health_records_v2_kind` ON `health_records_v2` (`kind`)",
        "CREATE INDEX IF NOT EXISTS `index_health_records_v2_logicalDate` ON `health_records_v2` (`logicalDate`)",
        "CREATE INDEX IF NOT EXISTS `index_health_records_v2_measurementGroupId` ON `health_records_v2` (`measurementGroupId`)",
        "CREATE INDEX IF NOT EXISTS `index_health_records_v2_verificationState` ON `health_records_v2` (`verificationState`)",
        "CREATE INDEX IF NOT EXISTS `index_health_records_v2_observedEndAt` ON `health_records_v2` (`observedEndAt`)",
        "CREATE INDEX IF NOT EXISTS `index_health_records_v2_kind_logicalDate` ON `health_records_v2` (`kind`, `logicalDate`)",

        "CREATE TABLE IF NOT EXISTS `daily_reviews` (" +
            "`logicalDate` TEXT NOT NULL, " +
            "`overallEnergy` TEXT, " +
            "`regimeTag` TEXT NOT NULL, " +
            "`note` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`logicalDate`)" +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_daily_reviews_regimeTag` ON `daily_reviews` (`regimeTag`)",
        "CREATE INDEX IF NOT EXISTS `index_daily_reviews_updatedAt` ON `daily_reviews` (`updatedAt`)",

        "CREATE TABLE IF NOT EXISTS `calibration_stats` (" +
            "`statKey` TEXT NOT NULL, " +
            "`statType` TEXT NOT NULL, " +
            "`posteriorValue` REAL NOT NULL, " +
            "`effectiveSampleSize` REAL NOT NULL, " +
            "`censoredCount` INTEGER NOT NULL, " +
            "`lastComputedAt` INTEGER NOT NULL, " +
            "`isUserReset` INTEGER NOT NULL, " +
            "PRIMARY KEY(`statKey`)" +
            ")",
        "CREATE INDEX IF NOT EXISTS `index_calibration_stats_statType` ON `calibration_stats` (`statType`)",

        "CREATE TABLE IF NOT EXISTS `step_anchors` (" +
            "`logicalDate` TEXT NOT NULL, " +
            "`bootCount` INTEGER NOT NULL, " +
            "`baselineCounter` INTEGER NOT NULL, " +
            "`accumulatedBeforeReboot` INTEGER NOT NULL, " +
            "`lastCounter` INTEGER NOT NULL, " +
            "`firstObservedAt` INTEGER NOT NULL, " +
            "`lastObservedAt` INTEGER NOT NULL, " +
            "`coverageStatus` TEXT NOT NULL, " +
            "PRIMARY KEY(`logicalDate`)" +
            ")",

        // Lossless one-time copy & unit normalization from legacy `health_records` -> `health_records_v2`
        // (legacy `health_records` stays untouched as a safe read-only snapshot).
        "INSERT OR IGNORE INTO `health_records_v2` (" +
            "`id`, `kind`, `measurementGroupId`, `rawValue`, `rawUnit`, `canonicalValue`, `canonicalUnit`, " +
            "`measurementContext`, `granularity`, `logicalDate`, `observedStartAt`, `observedEndAt`, " +
            "`recordedAt`, `timezone`, `source`, `verificationState`, `rawSourceExcerpt`" +
            ") SELECT " +
            "`id`, " +
            "CASE LOWER(TRIM(`kind`)) " +
            "  WHEN 'oxygen_saturation' THEN 'spo2' " +
            "  WHEN 'blood_oxygen' THEN 'spo2' " +
            "  WHEN 'blood_pressure_systolic' THEN 'bp_systolic' " +
            "  WHEN 'systolic_bp' THEN 'bp_systolic' " +
            "  WHEN 'blood_pressure_diastolic' THEN 'bp_diastolic' " +
            "  WHEN 'diastolic_bp' THEN 'bp_diastolic' " +
            "  WHEN 'glucose' THEN 'blood_glucose' " +
            "  WHEN 'blood_sugar' THEN 'blood_glucose' " +
            "  ELSE LOWER(TRIM(`kind`)) END, " +
            "NULL, " +
            "`value`, " +
            "TRIM(`unit`), " +
            "CASE " +
            "  WHEN TRIM(`unit`) = '' THEN NULL " +
            "  WHEN LOWER(TRIM(`kind`)) IN ('blood_glucose', 'glucose', 'blood_sugar') AND LOWER(TRIM(`unit`)) IN ('mmol/l', 'mmol') THEN `value` " +
            "  WHEN LOWER(TRIM(`kind`)) IN ('blood_glucose', 'glucose', 'blood_sugar') AND LOWER(TRIM(`unit`)) IN ('mg/dl', 'mg%') THEN `value` / 18.0182 " +
            "  WHEN LOWER(TRIM(`kind`)) IN ('blood_glucose', 'glucose', 'blood_sugar') THEN NULL " +
            "  WHEN LOWER(TRIM(`kind`)) = 'weight' AND LOWER(TRIM(`unit`)) IN ('斤', 'jin', '市斤') THEN `value` / 2.0 " +
            "  WHEN LOWER(TRIM(`kind`)) = 'weight' AND LOWER(TRIM(`unit`)) IN ('kg', '公斤', '千克') THEN `value` " +
            "  WHEN LOWER(TRIM(`kind`)) = 'weight' THEN NULL " +
            "  WHEN LOWER(TRIM(`kind`)) = 'sleep' AND LOWER(TRIM(`unit`)) IN ('min', 'mins', 'minute', 'minutes', '分钟') THEN `value` / 60.0 " +
            "  WHEN LOWER(TRIM(`kind`)) = 'sleep' AND LOWER(TRIM(`unit`)) IN ('h', 'hr', 'hrs', 'hour', 'hours', '小时') THEN `value` " +
            "  WHEN LOWER(TRIM(`kind`)) = 'sleep' THEN NULL " +
            "  ELSE `value` END, " +
            "CASE LOWER(TRIM(`kind`)) " +
            "  WHEN 'steps' THEN '步' " +
            "  WHEN 'sleep' THEN 'h' " +
            "  WHEN 'weight' THEN 'kg' " +
            "  WHEN 'heart_rate' THEN 'bpm' " +
            "  WHEN 'resting_heart_rate' THEN 'bpm' " +
            "  WHEN 'blood_glucose' THEN 'mmol/L' " +
            "  WHEN 'glucose' THEN 'mmol/L' " +
            "  WHEN 'blood_sugar' THEN 'mmol/L' " +
            "  WHEN 'bp_systolic' THEN 'mmHg' " +
            "  WHEN 'blood_pressure_systolic' THEN 'mmHg' " +
            "  WHEN 'systolic_bp' THEN 'mmHg' " +
            "  WHEN 'bp_diastolic' THEN 'mmHg' " +
            "  WHEN 'blood_pressure_diastolic' THEN 'mmHg' " +
            "  WHEN 'diastolic_bp' THEN 'mmHg' " +
            "  WHEN 'spo2' THEN '%' " +
            "  WHEN 'oxygen_saturation' THEN '%' " +
            "  WHEN 'blood_oxygen' THEN '%' " +
            "  WHEN 'distance' THEN 'km' " +
            "  WHEN 'active_calories' THEN 'kcal' " +
            "  ELSE TRIM(`unit`) END, " +
            "CASE WHEN LOWER(TRIM(`kind`)) = 'resting_heart_rate' THEN 'resting' ELSE 'unspecified' END, " +
            "CASE " +
            "  WHEN `source` = 'on_device_sensor:type_step_counter' THEN 'SINCE_BOOT_DELTA' " +
            "  WHEN `source` = 'manual:iqoo_watch_gt_e2b' THEN 'DAILY_TOTAL' " +
            "  WHEN `source` LIKE 'health_connect:%' AND LOWER(TRIM(`kind`)) IN ('steps', 'distance', 'active_calories', 'sleep') THEN 'INTERVAL' " +
            "  ELSE 'INSTANT' END, " +
            "COALESCE(date(`observedAt` / 1000, 'unixepoch', 'localtime'), '1970-01-01'), " +
            "`observedAt`, " +
            "`observedAt`, " +
            "`observedAt`, " +
            "'Asia/Shanghai', " +
            "`source`, " +
            "CASE " +
            "  WHEN TRIM(`unit`) = '' THEN 'PENDING_UNIT' " +
            "  WHEN LOWER(TRIM(`kind`)) IN ('blood_glucose', 'glucose', 'blood_sugar') AND LOWER(TRIM(`unit`)) NOT IN ('mmol/l', 'mmol', 'mg/dl', 'mg%') THEN 'PENDING_UNIT' " +
            "  WHEN LOWER(TRIM(`kind`)) = 'weight' AND LOWER(TRIM(`unit`)) NOT IN ('kg', '公斤', '千克', '斤', 'jin', '市斤') THEN 'PENDING_UNIT' " +
            "  WHEN LOWER(TRIM(`kind`)) = 'sleep' AND LOWER(TRIM(`unit`)) NOT IN ('h', 'hr', 'hrs', 'hour', 'hours', '小时', 'min', 'mins', 'minute', 'minutes', '分钟') THEN 'PENDING_UNIT' " +
            "  ELSE 'CONFIRMED' END, " +
            "'' " +
            "FROM `health_records`",
    )

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_2_3_STATEMENTS.forEach(db::execSQL)
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}

object DatabaseMigrationBackup {
    const val MIGRATION_PREFS_NAME = "database_migration_state"
    const val KEY_SCHEMA_VERSION = "schema_version"
    const val V2_SCHEMA_VERSION = 2
    const val TARGET_SCHEMA_VERSION = 3
    const val V1_BACKUP_SUFFIX = ".v1.bak"
    const val V2_BACKUP_SUFFIX = ".v2.bak"
    const val V1_BACKUP_FILE_NAME = "${AppDatabase.DATABASE_NAME}$V1_BACKUP_SUFFIX"
    const val V2_BACKUP_FILE_NAME = "${AppDatabase.DATABASE_NAME}$V2_BACKUP_SUFFIX"

    private const val COPY_BUFFER_BYTES = 64 * 1024
    private val BACKUP_LOCK = Any()

    fun defaultV1BackupFile(databaseFile: File): File =
        File(databaseFile.parentFile, "${databaseFile.name}$V1_BACKUP_SUFFIX")

    fun defaultV2BackupFile(databaseFile: File): File =
        File(databaseFile.parentFile, "${databaseFile.name}$V2_BACKUP_SUFFIX")

    /**
     * Preserves an immutable pre-v2 cold snapshot (`life-health.db.v1.bak`) before Room executes
     * `MIGRATION_1_2`. Never modifies or deletes the original database file, and skips idempotently
     * once migrated or once the initial v1 snapshot already exists.
     */
    fun backupBeforeV2MigrationIfNeeded(
        databaseFile: File,
        backupFile: File = defaultV1BackupFile(databaseFile),
        alreadyMigratedToV2: Boolean,
    ): Boolean = backupColdSnapshotIfNeeded(
        databaseFile = databaseFile,
        backupFile = backupFile,
        skip = alreadyMigratedToV2,
    )

    /**
     * Preserves an immutable pre-v3 cold snapshot (`life-health.db.v2.bak`) before Room executes
     * `MIGRATION_2_3` on an existing v2 database.
     */
    fun backupBeforeV3MigrationIfNeeded(
        databaseFile: File,
        backupFile: File = defaultV2BackupFile(databaseFile),
        recordedSchemaVersion: Int,
    ): Boolean = backupColdSnapshotIfNeeded(
        databaseFile = databaseFile,
        backupFile = backupFile,
        skip = recordedSchemaVersion < V2_SCHEMA_VERSION || recordedSchemaVersion >= TARGET_SCHEMA_VERSION,
    )

    private fun backupColdSnapshotIfNeeded(
        databaseFile: File,
        backupFile: File,
        skip: Boolean,
    ): Boolean = synchronized(BACKUP_LOCK) {
        if (skip) return false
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
