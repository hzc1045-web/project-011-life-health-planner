package com.project011.lifehealthplanner.data.local

import com.google.gson.JsonParser
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DatabaseMigrationAndForeignKeyTest {

    @Test
    fun migration1To2PreservesAllTwelveV1TablesBackfillsPlanItemsAndEnforcesForeignKeys() {
        val ts = 1_760_000_000_000L
        val planCreatedAt = ts - 3_600_000L

        openV1DatabaseFromSchema().use { conn ->
            seedAllTwelveV1Tables(conn, ts = ts, planCreatedAt = planCreatedAt)

            runMigration1To2(conn)

            assertNoForeignKeyViolations(conn)

            // Verify all 12 v1 tables preserved 100% of their rows losslessly.
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM user_profile WHERE id = 1 AND displayName = '测试用户'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM health_records WHERE id = 'hr-1' AND kind = 'sleep'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM medications WHERE id = 'med-1' AND name = '维生素D3'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM life_goals WHERE id = 'goal-1' AND title = '保持有氧习惯'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM constraints WHERE id = 'con-1' AND isHard = 1"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM plans WHERE id = 'plan-1' AND title = '第42周计划'"))
            assertEquals(2, queryInt(conn, "SELECT COUNT(*) FROM plan_items WHERE planId = 'plan-1'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM check_ins WHERE id = 'ci-1' AND planItemId = 'item-45m'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM risk_alerts WHERE id = 'alert-1' AND level = 'caution'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM calendar_links WHERE planItemId = 'item-45m' AND eventId = 1001"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM ai_consent_receipts WHERE id = 'consent-1'"))
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM backup_manifests WHERE id = 'manifest-1'"))

            // Verify plan_items 12 incremental columns + historical backfill values.
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, commitmentId, estimatedMinutes, intensityLevel, splittable, " +
                        "minChunkMinutes, setupCommuteMinutes, recoveryMinutes, isLocked, " +
                        "postponeCount, dependsOnJson, version, updatedAt " +
                        "FROM plan_items ORDER BY id",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("item-45m", rs.getString("id"))
                    assertNull(rs.getObject("commitmentId"))
                    assertEquals(45, rs.getInt("estimatedMinutes"))
                    assertEquals("light", rs.getString("intensityLevel"))
                    assertEquals(0, rs.getInt("splittable"))
                    assertEquals(25, rs.getInt("minChunkMinutes"))
                    assertEquals(0, rs.getInt("setupCommuteMinutes"))
                    assertEquals(0, rs.getInt("recoveryMinutes"))
                    assertEquals(0, rs.getInt("isLocked"))
                    assertEquals(0, rs.getInt("postponeCount"))
                    assertEquals("[]", rs.getString("dependsOnJson"))
                    assertEquals(1, rs.getInt("version"))
                    assertEquals(planCreatedAt, rs.getLong("updatedAt"))

                    assertTrue(rs.next())
                    assertEquals("item-5m", rs.getString("id"))
                    // Clamped to minimum 15 minutes when (endAt - startAt) < 15 minutes.
                    assertEquals(15, rs.getInt("estimatedMinutes"))
                    assertEquals(planCreatedAt, rs.getLong("updatedAt"))
                    assertFalse(rs.next())
                }
            }

            // Stage 2-3 tables must NOT exist in Stage 1 schema v2.
            val allTables = queryStringSet(
                conn,
                "SELECT name FROM sqlite_master WHERE type = 'table'",
            )
            val forbiddenStage2And3Tables = listOf(
                "health_records_v2",
                "daily_reviews",
                "calibration_stats",
                "step_anchors",
                "user_memories",
                "chat_sessions",
                "chat_messages",
            )
            forbiddenStage2And3Tables.forEach { forbidden ->
                assertFalse("Stage 2-3 table must not exist in Stage 1: $forbidden", forbidden in allTables)
            }

            // Verify CRUD + FK enforcement across all 6 newly created Stage 1 tables.
            exec(
                conn,
                "INSERT INTO commitments (" +
                    "id, goalId, kind, unit, targetAmount, minSessionMinutes, periodKey, timezone, " +
                    "domain, title, priority, splittable, minChunkMinutes, defaultDurationMinutes, " +
                    "energyDemand, intensityLevel, deadlineAt, status, version, changeReason, createdAt, updatedAt" +
                    ") VALUES (" +
                    "'comm-1', 'goal-1', 'WEEKLY_QUOTA', 'MINUTES', 180, 15, '2026-W50', 'Asia/Shanghai', " +
                    "'health', '每周快走 180 分钟', 5, 1, 25, 30, 'medium', 'moderate', NULL, 'active', 1, '', $ts, $ts" +
                    ")",
            )

            // Invalid FK on commitments.goalId must fail under PRAGMA foreign_keys = ON.
            assertThrowsSqlException {
                exec(
                    conn,
                    "INSERT INTO commitments (" +
                        "id, goalId, kind, unit, targetAmount, minSessionMinutes, periodKey, timezone, " +
                        "domain, title, priority, splittable, minChunkMinutes, defaultDurationMinutes, " +
                        "energyDemand, intensityLevel, deadlineAt, status, version, changeReason, createdAt, updatedAt" +
                        ") VALUES (" +
                        "'comm-bad-fk', 'missing-goal', 'WEEKLY_QUOTA', 'MINUTES', 60, 15, '2026-W50', 'Asia/Shanghai', " +
                        "'health', '无效外键', 3, 0, 25, 30, 'medium', 'light', NULL, 'active', 1, '', $ts, $ts" +
                        ")",
                )
            }

            // Insert into completion_ledger with difficulty=NULL and energy=NULL.
            exec(
                conn,
                "INSERT INTO completion_ledger (" +
                    "operationId, planItemId, commitmentId, actionType, actualMinutes, isEstimated, " +
                    "countsAsSession, effectiveDate, effectiveWeek, originalCommitmentWeek, deferralReason, " +
                    "difficulty, energy, revokedByOperationId, note, createdAt" +
                    ") VALUES (" +
                    "'op-complete-1', 'item-45m', 'comm-1', 'COMPLETE', 45, 0, 1, " +
                    "'2026-12-16', '2026-W50', '2026-W50', NULL, NULL, NULL, NULL, '', $ts" +
                    ")",
            )
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT difficulty, energy FROM completion_ledger WHERE operationId = 'op-complete-1'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertNull("difficulty must remain SQL NULL", rs.getObject("difficulty"))
                    assertNull("energy must remain SQL NULL", rs.getObject("energy"))
                }
            }

            // Invalid FK on completion_ledger.planItemId must fail.
            assertThrowsSqlException {
                exec(
                    conn,
                    "INSERT INTO completion_ledger (" +
                        "operationId, planItemId, commitmentId, actionType, actualMinutes, isEstimated, " +
                        "countsAsSession, effectiveDate, effectiveWeek, originalCommitmentWeek, deferralReason, " +
                        "difficulty, energy, revokedByOperationId, note, createdAt" +
                        ") VALUES (" +
                        "'op-bad-item', 'missing-item', 'comm-1', 'COMPLETE', 30, 0, 1, " +
                        "'2026-12-16', '2026-W50', '2026-W50', NULL, NULL, NULL, NULL, '', $ts" +
                        ")",
                )
            }

            // Insert routine_busy_templates, ad_hoc_busy_blocks, action_receipts, sync_outbox.
            exec(
                conn,
                "INSERT INTO routine_busy_templates (id, dayOfWeekMask, startMin, endMin, label, enabled, createdAt, updatedAt) " +
                    "VALUES ('rt-1', 31, 570, 1110, '工作日上班', 1, $ts, $ts)",
            )
            exec(
                conn,
                "INSERT INTO ad_hoc_busy_blocks (id, logicalDate, startMin, endMin, label, createdAt) " +
                    "VALUES ('adhoc-1', '2026-12-16', 840, 960, '临时评审会', $ts)",
            )
            exec(
                conn,
                "INSERT INTO action_receipts (operationId, commandType, targetId, expectedVersion, status, reversePayloadJson, createdAt) " +
                    "VALUES ('op-complete-1', 'COMPLETE_PLAN_ITEM', 'item-45m', 1, 'APPLIED', '{}', $ts)",
            )
            // Duplicate operationId on action_receipts must fail (ABORT idempotency invariant).
            assertThrowsSqlException {
                exec(
                    conn,
                    "INSERT INTO action_receipts (operationId, commandType, targetId, expectedVersion, status, reversePayloadJson, createdAt) " +
                        "VALUES ('op-complete-1', 'COMPLETE_PLAN_ITEM', 'item-45m', 1, 'APPLIED', '{}', $ts)",
                )
            }
            exec(
                conn,
                "INSERT INTO sync_outbox (outboxId, targetType, planItemId, itemVersion, desiredAction, syncStatus, retryCount, lastError, updatedAt) " +
                    "VALUES ('outbox-1', 'CALENDAR', 'item-45m', 1, 'UPSERT', 'PENDING', 0, '', $ts)",
            )
            // Invalid FK on sync_outbox.planItemId must fail.
            assertThrowsSqlException {
                exec(
                    conn,
                    "INSERT INTO sync_outbox (outboxId, targetType, planItemId, itemVersion, desiredAction, syncStatus, retryCount, lastError, updatedAt) " +
                        "VALUES ('outbox-bad', 'CALENDAR', 'missing-item', 1, 'UPSERT', 'PENDING', 0, '', $ts)",
                )
            }

            // Deleting parent life_goal sets commitments.goalId to NULL (ON DELETE SET NULL).
            exec(conn, "DELETE FROM life_goals WHERE id = 'goal-1'")
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT goalId FROM commitments WHERE id = 'comm-1'").use { rs ->
                    assertTrue(rs.next())
                    assertNull(rs.getObject("goalId"))
                }
            }

            // Deleting parent commitment sets completion_ledger.commitmentId to NULL (ON DELETE SET NULL).
            exec(conn, "DELETE FROM commitments WHERE id = 'comm-1'")
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT commitmentId FROM completion_ledger WHERE operationId = 'op-complete-1'").use { rs ->
                    assertTrue(rs.next())
                    assertNull(rs.getObject("commitmentId"))
                }
            }

            // Deleting parent plan_item cascades to completion_ledger and sync_outbox (ON DELETE CASCADE).
            exec(conn, "DELETE FROM plan_items WHERE id = 'item-45m'")
            assertEquals(0, queryInt(conn, "SELECT COUNT(*) FROM completion_ledger WHERE planItemId = 'item-45m'"))
            assertEquals(0, queryInt(conn, "SELECT COUNT(*) FROM sync_outbox WHERE planItemId = 'item-45m'"))
            assertNoForeignKeyViolations(conn)
        }
    }

    @Test
    fun migration1To2MatchesRoomEntityColumnsTypesNullabilityIndicesAndForeignKeys() {
        openV1DatabaseFromSchema().use { conn ->
            runMigration1To2(conn)

            // Guard against forbidden completedCount field on CommitmentEntity & SQL table.
            val commitmentFieldNames = entityBackingFields(CommitmentEntity::class.java).map { it.name }.toSet()
            assertFalse("CommitmentEntity must NOT contain completedCount", "completedCount" in commitmentFieldNames)
            assertFalse(
                "commitments table must NOT contain completedCount",
                "completedCount" in readTableColumns(conn, "commitments").keys,
            )

            // Guard that CompletionLedgerEntity difficulty & energy are strictly nullable Int? (boxed Integer).
            val ledgerFieldsByName = entityBackingFields(CompletionLedgerEntity::class.java).associateBy { it.name }
            assertEquals(Int::class.javaObjectType, ledgerFieldsByName.getValue("difficulty").type)
            assertEquals(Int::class.javaObjectType, ledgerFieldsByName.getValue("energy").type)

            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "plan_items",
                entityClass = PlanItemEntity::class.java,
                nullableColumns = setOf("commitmentId"),
                expectedIndices = setOf(
                    "index_plan_items_planId",
                    "index_plan_items_startAt",
                    "index_plan_items_status",
                    "index_plan_items_commitmentId",
                ),
                expectedForeignKeys = setOf(
                    ForeignKeySpec(table = "plans", from = "planId", to = "id", onUpdate = "NO ACTION", onDelete = "CASCADE"),
                ),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "commitments",
                entityClass = CommitmentEntity::class.java,
                nullableColumns = setOf("goalId", "deadlineAt"),
                expectedIndices = setOf(
                    "index_commitments_goalId",
                    "index_commitments_periodKey",
                    "index_commitments_status",
                    "index_commitments_kind",
                ),
                expectedForeignKeys = setOf(
                    ForeignKeySpec(table = "life_goals", from = "goalId", to = "id", onUpdate = "NO ACTION", onDelete = "SET NULL"),
                ),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "completion_ledger",
                entityClass = CompletionLedgerEntity::class.java,
                nullableColumns = setOf(
                    "commitmentId",
                    "actualMinutes",
                    "deferralReason",
                    "difficulty",
                    "energy",
                    "revokedByOperationId",
                ),
                expectedIndices = setOf(
                    "index_completion_ledger_planItemId",
                    "index_completion_ledger_commitmentId",
                    "index_completion_ledger_effectiveWeek",
                    "index_completion_ledger_originalCommitmentWeek",
                    "index_completion_ledger_createdAt",
                ),
                expectedForeignKeys = setOf(
                    ForeignKeySpec(table = "plan_items", from = "planItemId", to = "id", onUpdate = "NO ACTION", onDelete = "CASCADE"),
                    ForeignKeySpec(table = "commitments", from = "commitmentId", to = "id", onUpdate = "NO ACTION", onDelete = "SET NULL"),
                ),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "routine_busy_templates",
                entityClass = RoutineBusyTemplateEntity::class.java,
                nullableColumns = emptySet(),
                expectedIndices = setOf("index_routine_busy_templates_enabled"),
                expectedForeignKeys = emptySet(),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "ad_hoc_busy_blocks",
                entityClass = AdHocBusyBlockEntity::class.java,
                nullableColumns = emptySet(),
                expectedIndices = setOf("index_ad_hoc_busy_blocks_logicalDate"),
                expectedForeignKeys = emptySet(),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "action_receipts",
                entityClass = ActionReceiptEntity::class.java,
                nullableColumns = emptySet(),
                expectedIndices = setOf(
                    "index_action_receipts_targetId",
                    "index_action_receipts_createdAt",
                ),
                expectedForeignKeys = emptySet(),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "sync_outbox",
                entityClass = SyncOutboxEntity::class.java,
                nullableColumns = emptySet(),
                expectedIndices = setOf(
                    "index_sync_outbox_planItemId",
                    "index_sync_outbox_syncStatus",
                    "index_sync_outbox_targetType",
                    "index_sync_outbox_updatedAt",
                ),
                expectedForeignKeys = setOf(
                    ForeignKeySpec(table = "plan_items", from = "planItemId", to = "id", onUpdate = "NO ACTION", onDelete = "CASCADE"),
                ),
            )
        }
    }

    @Test
    fun databaseMigrationBackupCreatesColdSnapshotIdempotentlyAndNeverTouchesOriginal() {
        val tempDir = Files.createTempDirectory("lhp-migration-backup-test").toFile()
        try {
            val dbFile = File(tempDir, AppDatabase.DATABASE_NAME)
            val walFile = File(tempDir, "${AppDatabase.DATABASE_NAME}-wal")
            val backupFile = DatabaseMigrationBackup.defaultV1BackupFile(dbFile)
            val walBackupFile = File(tempDir, "${backupFile.name}-wal")

            // Case 1: Original database does not exist -> no empty backup created.
            assertFalse(
                DatabaseMigrationBackup.backupBeforeV2MigrationIfNeeded(
                    databaseFile = dbFile,
                    backupFile = backupFile,
                    alreadyMigratedToV2 = false,
                ),
            )
            assertFalse(backupFile.exists())

            // Case 2: Original database is 0 bytes -> no empty backup created.
            dbFile.writeBytes(ByteArray(0))
            assertFalse(
                DatabaseMigrationBackup.backupBeforeV2MigrationIfNeeded(
                    databaseFile = dbFile,
                    backupFile = backupFile,
                    alreadyMigratedToV2 = false,
                ),
            )
            assertFalse(backupFile.exists())

            // Case 3: Original v1 DB exists -> atomic cold snapshot created byte-for-byte.
            val v1Bytes = byteArrayOf(0x53, 0x51, 0x4C, 0x69, 0x74, 0x65, 0x01, 0x02, 0x03, 0x7F)
            val v1WalBytes = "v1-wal-frame-bytes".toByteArray(Charsets.UTF_8)
            dbFile.writeBytes(v1Bytes)
            walFile.writeBytes(v1WalBytes)

            assertTrue(
                DatabaseMigrationBackup.backupBeforeV2MigrationIfNeeded(
                    databaseFile = dbFile,
                    backupFile = backupFile,
                    alreadyMigratedToV2 = false,
                ),
            )
            assertTrue(backupFile.exists())
            assertEquals(DatabaseMigrationBackup.V1_BACKUP_FILE_NAME, backupFile.name)
            assertArrayEquals(v1Bytes, backupFile.readBytes())
            assertArrayEquals(v1Bytes, dbFile.readBytes())
            assertTrue(walBackupFile.exists())
            assertArrayEquals(v1WalBytes, walBackupFile.readBytes())

            // Case 4: Second run after mutating DB -> idempotently skips and preserves initial v1 snapshot.
            val mutatedBytes = "migrated-v2-content".toByteArray(Charsets.UTF_8)
            dbFile.writeBytes(mutatedBytes)
            assertFalse(
                DatabaseMigrationBackup.backupBeforeV2MigrationIfNeeded(
                    databaseFile = dbFile,
                    backupFile = backupFile,
                    alreadyMigratedToV2 = false,
                ),
            )
            assertArrayEquals(v1Bytes, backupFile.readBytes())
            assertArrayEquals(mutatedBytes, dbFile.readBytes())

            // Case 5: Already migrated to v2 -> does not create backup even if .v1.bak is absent.
            val secondDir = File(tempDir, "already-v2").apply { mkdirs() }
            val v2DbFile = File(secondDir, AppDatabase.DATABASE_NAME)
            val v2BackupFile = DatabaseMigrationBackup.defaultV1BackupFile(v2DbFile)
            v2DbFile.writeBytes(mutatedBytes)
            assertFalse(
                DatabaseMigrationBackup.backupBeforeV2MigrationIfNeeded(
                    databaseFile = v2DbFile,
                    backupFile = v2BackupFile,
                    alreadyMigratedToV2 = true,
                ),
            )
            assertFalse(v2BackupFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun t5ParentUpsertPreservesChildrenWhereasReplaceTriggersCascadeDelete() {
        val ts = 1_760_000_000_000L
        openV1DatabaseFromSchema().use { conn ->
            seedAllTwelveV1Tables(conn, ts = ts, planCreatedAt = ts - 3_600_000L)
            runMigration1To2(conn)

            exec(
                conn,
                "INSERT INTO commitments (" +
                    "id, goalId, kind, unit, targetAmount, minSessionMinutes, periodKey, timezone, " +
                    "domain, title, priority, splittable, minChunkMinutes, defaultDurationMinutes, " +
                    "energyDemand, intensityLevel, deadlineAt, status, version, changeReason, createdAt, updatedAt" +
                    ") VALUES (" +
                    "'comm-t5', 'goal-1', 'WEEKLY_QUOTA', 'SESSIONS', 3, 20, '2026-W50', 'Asia/Shanghai', " +
                    "'health', '原承诺标题', 5, 0, 25, 30, 'medium', 'moderate', NULL, 'active', 1, '', $ts, $ts" +
                    ")",
            )
            exec(
                conn,
                "INSERT INTO completion_ledger (" +
                    "operationId, planItemId, commitmentId, actionType, actualMinutes, isEstimated, " +
                    "countsAsSession, effectiveDate, effectiveWeek, originalCommitmentWeek, deferralReason, " +
                    "difficulty, energy, revokedByOperationId, note, createdAt" +
                    ") VALUES (" +
                    "'op-t5', 'item-45m', 'comm-t5', 'COMPLETE', 45, 0, 1, " +
                    "'2026-12-16', '2026-W50', '2026-W50', NULL, NULL, NULL, NULL, '', $ts" +
                    ")",
            )

            // Upsert (INSERT ... ON CONFLICT DO UPDATE) on plans updates title without deleting child plan_items.
            exec(
                conn,
                "INSERT INTO plans (id, title, periodStart, periodEnd, status, riskLevel, riskMessage, summary, rationaleJson, reviewQuestionsJson, createdAt) " +
                    "VALUES ('plan-1', '更新后的周计划标题', $ts, ${ts + 604_800_000L}, 'confirmed', 'normal', '', 'summary', '[]', '[]', $ts) " +
                    "ON CONFLICT(id) DO UPDATE SET title = excluded.title",
            )
            assertEquals("更新后的周计划标题", queryString(conn, "SELECT title FROM plans WHERE id = 'plan-1'"))
            assertEquals(2, queryInt(conn, "SELECT COUNT(*) FROM plan_items WHERE planId = 'plan-1'"))
            assertEquals(
                setOf("item-45m", "item-5m"),
                queryStringSet(conn, "SELECT id FROM plan_items WHERE planId = 'plan-1'"),
            )

            // Upsert (INSERT ... ON CONFLICT DO UPDATE) on commitments updates title without clearing child FK.
            exec(
                conn,
                "INSERT INTO commitments (" +
                    "id, goalId, kind, unit, targetAmount, minSessionMinutes, periodKey, timezone, " +
                    "domain, title, priority, splittable, minChunkMinutes, defaultDurationMinutes, " +
                    "energyDemand, intensityLevel, deadlineAt, status, version, changeReason, createdAt, updatedAt" +
                    ") VALUES (" +
                    "'comm-t5', 'goal-1', 'WEEKLY_QUOTA', 'SESSIONS', 3, 20, '2026-W50', 'Asia/Shanghai', " +
                    "'health', '更新后的承诺标题', 5, 0, 25, 30, 'medium', 'moderate', NULL, 'active', 2, '微调', $ts, ${ts + 1000L}" +
                    ") ON CONFLICT(id) DO UPDATE SET title = excluded.title, version = excluded.version, updatedAt = excluded.updatedAt",
            )
            assertEquals("更新后的承诺标题", queryString(conn, "SELECT title FROM commitments WHERE id = 'comm-t5'"))
            assertEquals("comm-t5", queryString(conn, "SELECT commitmentId FROM completion_ledger WHERE operationId = 'op-t5'"))

            // Control demonstration: legacy INSERT OR REPLACE on plans DOES trigger ON DELETE CASCADE.
            exec(
                conn,
                "INSERT INTO plans (id, title, periodStart, periodEnd, status, riskLevel, riskMessage, summary, rationaleJson, reviewQuestionsJson, createdAt) " +
                    "VALUES ('plan-replace-control', '旧计划', $ts, ${ts + 604_800_000L}, 'confirmed', 'normal', '', '', '[]', '[]', $ts)",
            )
            exec(
                conn,
                "INSERT INTO plan_items (" +
                    "id, planId, domain, title, description, startAt, endAt, priority, energy, estimatedCost, " +
                    "goalIdsJson, reminderMinutesJson, safetyTagsJson, status, commitmentId, estimatedMinutes, " +
                    "intensityLevel, splittable, minChunkMinutes, setupCommuteMinutes, recoveryMinutes, " +
                    "isLocked, postponeCount, dependsOnJson, version, updatedAt" +
                    ") VALUES (" +
                    "'item-replace-control', 'plan-replace-control', 'health', '会被级联删除的子项', '', $ts, ${ts + 1_800_000L}, " +
                    "4, 'medium', 0.0, '[]', '[]', '[]', 'planned', NULL, 30, 'light', 0, 25, 0, 0, 0, 0, '[]', 1, $ts" +
                    ")",
            )
            assertEquals(1, queryInt(conn, "SELECT COUNT(*) FROM plan_items WHERE planId = 'plan-replace-control'"))

            exec(
                conn,
                "INSERT OR REPLACE INTO plans (id, title, periodStart, periodEnd, status, riskLevel, riskMessage, summary, rationaleJson, reviewQuestionsJson, createdAt) " +
                    "VALUES ('plan-replace-control', 'REPLACE 覆写标题', $ts, ${ts + 604_800_000L}, 'confirmed', 'normal', '', '', '[]', '[]', $ts)",
            )
            assertEquals(
                "Control proof failed: INSERT OR REPLACE should cascade-delete child plan_items when foreign_keys=ON",
                0,
                queryInt(conn, "SELECT COUNT(*) FROM plan_items WHERE planId = 'plan-replace-control'"),
            )
        }
    }

    @Test
    fun t5AppDaoForbidsOnConflictReplaceOnForeignKeyParentAndAppendOnlyTables() {
        val daoFile = locateSourceFile("代码/android/app/src/main/java/com/project011/lifehealthplanner/data/local/AppDao.kt")
        val methods = parseDaoMethods(daoFile.readText(Charsets.UTF_8))

        val protectedEntityTypes = listOf(
            "PlanEntity",
            "LifeGoalEntity",
            "CommitmentEntity",
            "PlanItemEntity",
            "CompletionLedgerEntity",
            "ActionReceiptEntity",
        )

        val violatingMethods = methods.filter { method ->
            protectedEntityTypes.any { entity -> method.signature.contains(entity) } &&
                method.annotations.contains("OnConflictStrategy.REPLACE")
        }
        assertTrue(
            "Found forbidden OnConflictStrategy.REPLACE on parent/append-only DAO methods: " +
                violatingMethods.joinToString { it.name },
            violatingMethods.isEmpty(),
        )

        val methodsByName = methods.associateBy { it.name }
        val expectedUpsertMethods = listOf(
            "saveGoal",
            "saveGoals",
            "savePlan",
            "savePlans",
            "savePlanItems",
            "upsertPlanItem",
            "upsertPlanItems",
            "upsertCommitment",
            "upsertCommitments",
        )
        expectedUpsertMethods.forEach { methodName ->
            val parsed = methodsByName[methodName]
            assertNotNull("Expected AppDao method $methodName to exist", parsed)
            assertTrue(
                "Expected @Upsert on AppDao.$methodName, found annotations: ${parsed?.annotations}",
                parsed!!.annotations.contains("@Upsert"),
            )
        }

        val expectedAbortInsertMethods = listOf(
            "insertGoal",
            "insertPlan",
            "insertPlanItem",
            "insertCommitment",
            "insertCompletionLedgerEntry",
            "insertCompletionLedgerEntries",
            "insertActionReceipt",
            "insertActionReceipts",
        )
        expectedAbortInsertMethods.forEach { methodName ->
            val parsed = methodsByName[methodName]
            assertNotNull("Expected AppDao method $methodName to exist", parsed)
            assertTrue(
                "Expected OnConflictStrategy.ABORT on AppDao.$methodName, found annotations: ${parsed?.annotations}",
                parsed!!.annotations.contains("OnConflictStrategy.ABORT"),
            )
        }

        // Cross-check compiled AppDao interface actually exposes these methods.
        val compiledMethodNames = AppDao::class.java.declaredMethods.map { it.name }.toSet()
        (expectedUpsertMethods + expectedAbortInsertMethods).forEach { methodName ->
            assertTrue("Compiled AppDao missing method $methodName", methodName in compiledMethodNames)
        }
    }

    private fun openV1DatabaseFromSchema(): Connection {
        val schemaFile = locateSourceFile(
            "代码/android/app/schemas/com.project011.lifehealthplanner.data.local.AppDatabase/1.json",
        )
        val root = JsonParser.parseString(schemaFile.readText(Charsets.UTF_8)).asJsonObject
        val database = root.getAsJsonObject("database")
        val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        exec(conn, "PRAGMA foreign_keys = ON")
        assertEquals(1, queryInt(conn, "PRAGMA foreign_keys"))

        database.getAsJsonArray("entities").forEach { entityElement ->
            val entityObj = entityElement.asJsonObject
            val tableName = entityObj.get("tableName").asString
            val createSql = entityObj.get("createSql").asString.replace("\${TABLE_NAME}", tableName)
            exec(conn, createSql)
            if (entityObj.has("indices")) {
                entityObj.getAsJsonArray("indices").forEach { indexElement ->
                    val indexSql = indexElement.asJsonObject
                        .get("createSql")
                        .asString
                        .replace("\${TABLE_NAME}", tableName)
                    exec(conn, indexSql)
                }
            }
        }
        database.getAsJsonArray("setupQueries").forEach { queryElement ->
            exec(conn, queryElement.asString)
        }
        return conn
    }

    private fun seedAllTwelveV1Tables(conn: Connection, ts: Long, planCreatedAt: Long) {
        exec(
            conn,
            "INSERT INTO user_profile (" +
                "id, displayName, birthDate, ageBand, heightCm, weightKg, region, emergencyNumber, " +
                "conditionsJson, allergiesJson, preferencesJson, workSchedule, sleepHours, weeklyBudget, " +
                "timezone, appLockEnabled, onboardingComplete, updatedAt" +
                ") VALUES (" +
                "1, '测试用户', '1995-06-15', '30-39', 173.0, 66.5, 'CN-BJ', '120', " +
                "'[]', '[]', '[]', '09:30-18:30', 7.5, 500.0, 'Asia/Shanghai', 1, 1, $ts" +
                ")",
        )
        exec(
            conn,
            "INSERT INTO health_records (id, kind, value, unit, observedAt, source) " +
                "VALUES ('hr-1', 'sleep', 7.5, 'h', $ts, 'manual')",
        )
        exec(
            conn,
            "INSERT INTO medications (id, name, activeIngredient, dose, schedule, contraindications, createdAt) " +
                "VALUES ('med-1', '维生素D3', 'cholecalciferol', '1000 IU', '早餐后', '', $ts)",
        )
        exec(
            conn,
            "INSERT INTO life_goals (id, domain, title, target, priority, targetDate, status, createdAt) " +
                "VALUES ('goal-1', 'health', '保持有氧习惯', '每周3次快走', 5, ${ts + 2_592_000_000L}, 'active', $ts)",
        )
        exec(
            conn,
            "INSERT INTO constraints (id, kind, details, isHard, createdAt) " +
                "VALUES ('con-1', 'sleep', '23:00后不排高强度任务', 1, $ts)",
        )
        exec(
            conn,
            "INSERT INTO plans (id, title, periodStart, periodEnd, status, riskLevel, riskMessage, summary, rationaleJson, reviewQuestionsJson, createdAt) " +
                "VALUES ('plan-1', '第42周计划', $ts, ${ts + 604_800_000L}, 'confirmed', 'normal', '', '均衡作息', '[]', '[]', $planCreatedAt)",
        )
        exec(
            conn,
            "INSERT INTO plan_items (id, planId, domain, title, description, startAt, endAt, priority, energy, estimatedCost, goalIdsJson, reminderMinutesJson, safetyTagsJson, status) " +
                "VALUES ('item-45m', 'plan-1', 'health', '晚饭后快走', '中等强度', $ts, ${ts + 45 * 60_000L}, 4, 'medium', 0.0, '[\"goal-1\"]', '[15]', '[]', 'planned')",
        )
        exec(
            conn,
            "INSERT INTO plan_items (id, planId, domain, title, description, startAt, endAt, priority, energy, estimatedCost, goalIdsJson, reminderMinutesJson, safetyTagsJson, status) " +
                "VALUES ('item-5m', 'plan-1', 'life', '快速喝水拉伸', '', ${ts + 3_600_000L}, ${ts + 3_600_000L + 5 * 60_000L}, 3, 'low', 0.0, '[]', '[]', '[]', 'planned')",
        )
        exec(
            conn,
            "INSERT INTO check_ins (id, planItemId, status, difficulty, energy, note, createdAt) " +
                "VALUES ('ci-1', 'item-45m', 'completed', 2, 4, '不错', $ts)",
        )
        exec(
            conn,
            "INSERT INTO risk_alerts (id, level, message, source, createdAt, resolvedAt) " +
                "VALUES ('alert-1', 'caution', '睡眠略少', 'risk_detector', $ts, NULL)",
        )
        exec(
            conn,
            "INSERT INTO calendar_links (planItemId, eventId, calendarId) " +
                "VALUES ('item-45m', 1001, 42)",
        )
        exec(
            conn,
            "INSERT INTO ai_consent_receipts (id, endpoint, fieldSummaryJson, createdAt) " +
                "VALUES ('consent-1', '/v1/plan', '[\"目标\"]', $ts)",
        )
        exec(
            conn,
            "INSERT INTO backup_manifests (id, createdAt, sha256, serverReceiptId, status) " +
                "VALUES ('manifest-1', $ts, 'abc123', 'bkp-1', 'uploaded')",
        )
    }

    @Test
    fun migration2To3PreservesLegacyHealthNormalizesV2MatchesSchema3AndExcludesStage3() {
        val ts = 1_760_000_000_000L
        openV1DatabaseFromSchema().use { conn ->
            seedAllTwelveV1Tables(conn, ts = ts, planCreatedAt = ts - 3_600_000L)
            runMigration1To2(conn)
            // Verify Stage 2 migration 2 -> 3 builds all 4 Stage 2 tables, losslessly migrates
            // health_records -> health_records_v2 with unit normalization, and keeps Stage 3 excluded.
            exec(
                conn,
                "INSERT INTO health_records (id, kind, value, unit, observedAt, source) VALUES " +
                    "('hr-mgdl', 'blood_glucose', 99.0, 'mg/dL', $ts, 'manual'), " +
                    "('hr-nounit', 'blood_glucose', 5.5, '', $ts, 'manual'), " +
                    "('hr-jin', 'weight', 130.0, '斤', $ts, 'manual'), " +
                    "('hr-rhr', 'resting_heart_rate', 58.0, 'bpm', $ts, 'manual:iqoo_watch_gt_e2b')",
            )
            runMigration2To3(conn)
            assertNoForeignKeyViolations(conn)

            val v3Tables = queryStringSet(conn, "SELECT name FROM sqlite_master WHERE type = 'table'")
            listOf("health_records_v2", "daily_reviews", "calibration_stats", "step_anchors").forEach { expected ->
                assertTrue("Stage 2 table must exist after MIGRATION_2_3: $expected", expected in v3Tables)
            }
            // Stage 3 tables must STILL NOT exist in Stage 2 schema v3.
            listOf("user_memories", "chat_sessions", "chat_messages").forEach { forbidden ->
                assertFalse("Stage 3 table must not exist in Stage 2: $forbidden", forbidden in v3Tables)
            }

            // Legacy health_records table stays intact while health_records_v2 has normalized copies.
            assertEquals(5, queryInt(conn, "SELECT COUNT(*) FROM health_records"))
            assertEquals(5, queryInt(conn, "SELECT COUNT(*) FROM health_records_v2"))
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT canonicalValue, canonicalUnit, verificationState FROM health_records_v2 WHERE id = 'hr-mgdl'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(99.0 / 18.0182, rs.getDouble("canonicalValue"), 0.01)
                    assertEquals("mmol/L", rs.getString("canonicalUnit"))
                    assertEquals("CONFIRMED", rs.getString("verificationState"))
                }
                stmt.executeQuery(
                    "SELECT canonicalValue, verificationState FROM health_records_v2 WHERE id = 'hr-nounit'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertNull("Missing unit must migrate with NULL canonicalValue", rs.getObject("canonicalValue"))
                    assertEquals("PENDING_UNIT", rs.getString("verificationState"))
                }
                stmt.executeQuery(
                    "SELECT canonicalValue, canonicalUnit FROM health_records_v2 WHERE id = 'hr-jin'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(65.0, rs.getDouble("canonicalValue"), 0.01)
                    assertEquals("kg", rs.getString("canonicalUnit"))
                }
                stmt.executeQuery(
                    "SELECT measurementContext, granularity FROM health_records_v2 WHERE id = 'hr-rhr'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("resting", rs.getString("measurementContext"))
                    assertEquals("DAILY_TOTAL", rs.getString("granularity"))
                }
            }

            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "health_records_v2",
                entityClass = HealthRecordV2Entity::class.java,
                nullableColumns = setOf("measurementGroupId", "canonicalValue"),
                expectedIndices = setOf(
                    "index_health_records_v2_kind",
                    "index_health_records_v2_logicalDate",
                    "index_health_records_v2_measurementGroupId",
                    "index_health_records_v2_verificationState",
                    "index_health_records_v2_observedEndAt",
                    "index_health_records_v2_kind_logicalDate",
                ),
                expectedForeignKeys = emptySet(),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "daily_reviews",
                entityClass = DailyReviewEntity::class.java,
                nullableColumns = setOf("overallEnergy"),
                expectedIndices = setOf(
                    "index_daily_reviews_regimeTag",
                    "index_daily_reviews_updatedAt",
                ),
                expectedForeignKeys = emptySet(),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "calibration_stats",
                entityClass = CalibrationStatEntity::class.java,
                nullableColumns = emptySet(),
                expectedIndices = setOf("index_calibration_stats_statType"),
                expectedForeignKeys = emptySet(),
            )
            assertEntityMatchesMigratedTable(
                conn = conn,
                tableName = "step_anchors",
                entityClass = StepAnchorEntity::class.java,
                nullableColumns = emptySet(),
                expectedIndices = emptySet(),
                expectedForeignKeys = emptySet(),
            )

            // Verify Room-exported 3.json matches every single table in the migrated v1->v2->v3 DB!
            val schema3File = locateSourceFile(
                "代码/android/app/schemas/com.project011.lifehealthplanner.data.local.AppDatabase/3.json",
            )
            val schema3Tables = JsonParser.parseString(schema3File.readText(Charsets.UTF_8))
                .asJsonObject
                .getAsJsonObject("database")
                .getAsJsonArray("entities")
                .map { it.asJsonObject.get("tableName").asString }
                .toSet()
            assertEquals(22, schema3Tables.size)
            schema3Tables.forEach { tbl ->
                assertTrue("Table '$tbl' in Room 3.json missing from migrated DB", tbl in v3Tables)
            }
        }
    }

    @Test
    fun backupBeforeV3MigrationCreatesImmutableV2ColdSnapshotIdempotently() {
        val tempDir = Files.createTempDirectory("lhp-v2-backup-test").toFile()
        try {
            val dbFile = File(tempDir, AppDatabase.DATABASE_NAME)
            val v2Backup = DatabaseMigrationBackup.defaultV2BackupFile(dbFile)
            val v2Bytes = "encrypted-v2-db-payload".toByteArray(Charsets.UTF_8)
            dbFile.writeBytes(v2Bytes)

            // Skips when recorded schema < 2 or already >= 3
            assertFalse(DatabaseMigrationBackup.backupBeforeV3MigrationIfNeeded(dbFile, v2Backup, recordedSchemaVersion = 1))
            assertFalse(DatabaseMigrationBackup.backupBeforeV3MigrationIfNeeded(dbFile, v2Backup, recordedSchemaVersion = 3))
            assertFalse(v2Backup.exists())

            // Creates immutable .v2.bak when upgrading 2 -> 3
            assertTrue(DatabaseMigrationBackup.backupBeforeV3MigrationIfNeeded(dbFile, v2Backup, recordedSchemaVersion = 2))
            assertEquals(DatabaseMigrationBackup.V2_BACKUP_FILE_NAME, v2Backup.name)
            assertArrayEquals(v2Bytes, v2Backup.readBytes())

            // Idempotent on second call
            assertFalse(DatabaseMigrationBackup.backupBeforeV3MigrationIfNeeded(dbFile, v2Backup, recordedSchemaVersion = 2))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun runMigration2To3(conn: Connection) {
        conn.autoCommit = false
        try {
            DatabaseMigrations.MIGRATION_2_3_STATEMENTS.forEach { sql ->
                exec(conn, sql)
            }
            conn.commit()
        } catch (error: Throwable) {
            runCatching { conn.rollback() }
            throw error
        } finally {
            conn.autoCommit = true
        }
    }

    private fun runMigration1To2(conn: Connection) {
        conn.autoCommit = false
        try {
            DatabaseMigrations.MIGRATION_1_2_STATEMENTS.forEach { sql ->
                exec(conn, sql)
            }
            conn.commit()
        } catch (error: Throwable) {
            runCatching { conn.rollback() }
            throw error
        } finally {
            conn.autoCommit = true
        }
    }

    private fun assertEntityMatchesMigratedTable(
        conn: Connection,
        tableName: String,
        entityClass: Class<*>,
        nullableColumns: Set<String>,
        expectedIndices: Set<String>,
        expectedForeignKeys: Set<ForeignKeySpec>,
    ) {
        val dbColumns = readTableColumns(conn, tableName)
        val fields = entityBackingFields(entityClass)
        assertEquals(
            "Column set mismatch on table '$tableName'",
            fields.map { it.name }.toSet(),
            dbColumns.keys,
        )
        fields.forEach { field ->
            val col = dbColumns.getValue(field.name)
            val expectedAffinity = sqliteAffinityFor(field.type)
            val expectedNotNull = field.name !in nullableColumns
            assertEquals("Affinity mismatch for $tableName.${field.name}", expectedAffinity, col.type)
            assertEquals("NOT NULL mismatch for $tableName.${field.name}", expectedNotNull, col.notNull)
        }

        val actualIndices = queryStringSet(
            conn,
            "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = '$tableName' AND name NOT LIKE 'sqlite_autoindex_%'",
        )
        assertEquals("Index set mismatch on table '$tableName'", expectedIndices, actualIndices)

        val actualForeignKeys = readForeignKeys(conn, tableName)
        assertEquals("Foreign keys mismatch on table '$tableName'", expectedForeignKeys, actualForeignKeys)
    }

    private fun entityBackingFields(entityClass: Class<*>) =
        entityClass.declaredFields.filter { field ->
            !field.isSynthetic && !Modifier.isStatic(field.modifiers)
        }

    private fun sqliteAffinityFor(javaType: Class<*>): String = when (javaType) {
        String::class.java -> "TEXT"
        Int::class.javaPrimitiveType,
        Int::class.javaObjectType,
        Long::class.javaPrimitiveType,
        Long::class.javaObjectType,
        Boolean::class.javaPrimitiveType,
        Boolean::class.javaObjectType,
        -> "INTEGER"
        Double::class.javaPrimitiveType,
        Double::class.javaObjectType,
        -> "REAL"
        else -> error("Unsupported entity field type: ${javaType.name}")
    }

    private fun readTableColumns(conn: Connection, tableName: String): Map<String, ColumnSpec> {
        val columns = linkedMapOf<String, ColumnSpec>()
        conn.createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA table_info(`$tableName`)").use { rs ->
                while (rs.next()) {
                    val name = rs.getString("name")
                    columns[name] = ColumnSpec(
                        name = name,
                        type = rs.getString("type").uppercase(),
                        notNull = rs.getInt("notnull") == 1,
                    )
                }
            }
        }
        return columns
    }

    private fun readForeignKeys(conn: Connection, tableName: String): Set<ForeignKeySpec> {
        val foreignKeys = mutableSetOf<ForeignKeySpec>()
        conn.createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA foreign_key_list(`$tableName`)").use { rs ->
                while (rs.next()) {
                    foreignKeys += ForeignKeySpec(
                        table = rs.getString("table"),
                        from = rs.getString("from"),
                        to = rs.getString("to"),
                        onUpdate = rs.getString("on_update").uppercase(),
                        onDelete = rs.getString("on_delete").uppercase(),
                    )
                }
            }
        }
        return foreignKeys
    }

    private fun assertNoForeignKeyViolations(conn: Connection) {
        val violations = mutableListOf<String>()
        conn.createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA foreign_key_check").use { rs ->
                while (rs.next()) {
                    violations += "${rs.getString(1)} rowid=${rs.getObject(2)} parent=${rs.getString(3)}"
                }
            }
        }
        assertTrue("Foreign key violations detected: $violations", violations.isEmpty())
    }

    private fun parseDaoMethods(source: String): List<ParsedDaoMethod> {
        val methods = mutableListOf<ParsedDaoMethod>()
        val annotationLines = mutableListOf<String>()
        val lines = source.lines()
        var index = 0
        while (index < lines.size) {
            val trimmed = lines[index].trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("package ") ||
                trimmed.startsWith("import ") || trimmed.startsWith("interface ") || trimmed == "}"
            ) {
                if (trimmed.startsWith("//")) {
                    annotationLines.clear()
                }
                index += 1
                continue
            }
            if (trimmed.startsWith("suspend fun ") || trimmed.startsWith("fun ")) {
                val signatureBuilder = StringBuilder(trimmed)
                var parenDepth = trimmed.count { it == '(' } - trimmed.count { it == ')' }
                while (parenDepth > 0 && index + 1 < lines.size) {
                    index += 1
                    val nextLine = lines[index].trim()
                    signatureBuilder.append(' ').append(nextLine)
                    parenDepth += nextLine.count { it == '(' } - nextLine.count { it == ')' }
                }
                val signature = signatureBuilder.toString()
                val name = Regex("""fun\s+([A-Za-z0-9_]+)\s*\(""").find(signature)?.groupValues?.get(1)
                    ?: error("Could not parse method name from: $signature")
                methods += ParsedDaoMethod(
                    name = name,
                    annotations = annotationLines.joinToString("\n"),
                    signature = signature,
                )
                annotationLines.clear()
            } else {
                annotationLines += trimmed
            }
            index += 1
        }
        return methods
    }

    private fun exec(conn: Connection, sql: String) {
        conn.createStatement().use { stmt -> stmt.execute(sql) }
    }

    private fun queryInt(conn: Connection, sql: String): Int =
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                assertTrue("Expected scalar result for: $sql", rs.next())
                rs.getInt(1)
            }
        }

    private fun queryString(conn: Connection, sql: String): String =
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                assertTrue("Expected scalar result for: $sql", rs.next())
                rs.getString(1)
            }
        }

    private fun queryStringSet(conn: Connection, sql: String): Set<String> =
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                buildSet {
                    while (rs.next()) add(rs.getString(1))
                }
            }
        }

    private fun assertThrowsSqlException(block: () -> Unit) {
        try {
            block()
            fail("Expected SQLException due to SQLite constraint, but statement succeeded")
        } catch (_: SQLException) {
            // Expected.
        }
    }

    private fun locateSourceFile(repoRelativePath: String): File {
        val strippedAndroidPrefix = repoRelativePath.removePrefix("代码/android/")
        val strippedAppPrefix = strippedAndroidPrefix.removePrefix("app/")
        val relativeCandidates = listOf(strippedAppPrefix, strippedAndroidPrefix, repoRelativePath).distinct()

        var dir: File? = File(".").absoluteFile.normalize()
        while (dir != null) {
            for (candidate in relativeCandidates) {
                val file = File(dir, candidate)
                if (file.isFile) return file
            }
            dir = dir.parentFile
        }
        error("Unable to locate '$repoRelativePath' from ${File(".").absolutePath}")
    }

    private data class ColumnSpec(
        val name: String,
        val type: String,
        val notNull: Boolean,
    )

    private data class ForeignKeySpec(
        val table: String,
        val from: String,
        val to: String,
        val onUpdate: String,
        val onDelete: String,
    )

    private data class ParsedDaoMethod(
        val name: String,
        val annotations: String,
        val signature: String,
    )
}
