package com.project011.lifehealthplanner.backup

import com.google.gson.Gson
import com.project011.lifehealthplanner.data.BackupPayload
import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.data.local.LifeGoalEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.UserProfileEntity
import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthVerificationState
import com.project011.lifehealthplanner.health.OnDeviceStepSnapshot
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupV2AndRecoveryTest {

    // =========================================================================
    // 演练 C: V2 `.lhpenc` export -> clear -> sandboxed restore -> re-export
    //         100% business-fact identity, strips hardware step delta, zero API keys
    // =========================================================================
    @Test
    fun v2LhpEncRoundTripPreservesAllStage2BusinessFactsAndStripsDeviceSteps() {
        val ts = 1_797_480_000_000L
        val payload = sampleV2Payload(ts)

        val encPassword = "stage2-strong-password!".toCharArray()
        val (encodedFile, envelope) = BackupV2Codec.encryptToLhpEnc(payload, encPassword)
        assertTrue("Encrypt password must be wiped in finally", encPassword.all { it == '\u0000' })
        assertEquals(LhpEncFileEnvelope.MAGIC, envelope.magic)
        assertEquals(LhpEncFileEnvelope.FORMAT_VERSION, envelope.formatVersion)
        assertFalse("Encrypted .lhpenc must never expose plaintext", encodedFile.contains("测试用户"))

        val decPassword = "stage2-strong-password!".toCharArray()
        val restored = BackupV2Codec.decryptAndValidateInSandbox(encodedFile, decPassword)
        assertTrue("Decrypt password must be wiped in finally", decPassword.all { it == '\u0000' })

        assertEquals(2, restored.sourceVersion)
        assertEquals("测试用户", restored.profile?.displayName)
        assertEquals(1, restored.goals.size)
        assertEquals(1, restored.commitments.size)
        assertEquals(1, restored.plans.size)
        assertEquals(1, restored.planItems.size)
        assertEquals(1, restored.completionLedger.size)
        assertNull("T7: null energy survives .lhpenc round-trip", restored.completionLedger.single().energy)
        assertEquals(1, restored.dailyReviews.size)
        assertEquals("REST_DAY", restored.dailyReviews.single().regimeTag)
        assertEquals(1, restored.calibrationStats.size)

        // Device-specific hardware step delta must be stripped on restore, while confirmed sleep stays
        assertEquals(1, restored.healthRecordsV2.size)
        assertEquals("hr2-sleep", restored.healthRecordsV2.single().id)

        // Re-export and compare serialized business facts -> 100% deterministic identity
        val reExported = BackupPayloadV2(
            version = BackupPayloadV2.CURRENT_VERSION,
            exportedAt = restored.exportedAt,
            profile = restored.profile?.let(UserProfileSnapshot::from),
            healthRecords = restored.healthRecords.map(LegacyHealthRecordSnapshot::from),
            healthRecordsV2 = restored.healthRecordsV2.map(HealthRecordV2Snapshot::from),
            medications = restored.medications.map(MedicationSnapshot::from),
            goals = restored.goals.map(LifeGoalSnapshot::from),
            constraints = restored.constraints.map(ConstraintSnapshot::from),
            plans = restored.plans.map(PlanSnapshot::from),
            planItems = restored.planItems.map(PlanItemSnapshot::from),
            checkIns = restored.checkIns.map(CheckInSnapshot::from),
            riskAlerts = restored.riskAlerts.map(RiskAlertSnapshot::from),
            commitments = restored.commitments.map(CommitmentSnapshot::from),
            completionLedger = restored.completionLedger.map(CompletionLedgerSnapshot::from),
            routineBusyTemplates = restored.routineBusyTemplates.map(RoutineBusyTemplateSnapshot::from),
            adHocBusyBlocks = restored.adHocBusyBlocks.map(AdHocBusyBlockSnapshot::from),
            actionReceipts = restored.actionReceipts.map(ActionReceiptSnapshot::from),
            dailyReviews = restored.dailyReviews.map(DailyReviewSnapshot::from),
            calibrationStats = restored.calibrationStats.map(CalibrationStatSnapshotDto::from),
            consentReceipts = restored.consentReceipts.map(AiConsentReceiptSnapshot::from),
            backupManifests = restored.backupManifests.map(BackupManifestSnapshot::from),
        )
        val expectedNormalized = payload.copy(
            healthRecordsV2 = payload.healthRecordsV2.filterNot { it.granularity == HealthGranularity.SINCE_BOOT_DELTA },
        )
        assertEquals(
            BackupV2Codec.encodePayloadV2(expectedNormalized),
            BackupV2Codec.encodePayloadV2(reExported),
        )
    }

    // =========================================================================
    // T14: Wrong password, tampered ciphertext, corrupted envelope, and broken
    //      FKs are rejected inside the sandbox BEFORE touching Room (and wipe password)
    // =========================================================================
    @Test
    fun t14_wrongPasswordTamperedCiphertextAndBrokenForeignKeysFailInSandbox() {
        val ts = 1_797_480_000_000L
        val payload = sampleV2Payload(ts)
        val (encodedFile, envelope) = BackupV2Codec.encryptToLhpEnc(
            payload,
            "correct-password-123".toCharArray(),
        )

        // 1. Wrong password -> WRONG_PASSWORD_OR_CORRUPT + password array wiped
        val wrongPw = "wrong-password-99999".toCharArray()
        try {
            BackupV2Codec.decryptAndValidateInSandbox(encodedFile, wrongPw)
            fail("Expected BackupRestoreException for wrong password")
        } catch (ex: BackupRestoreException) {
            assertEquals(BackupRestoreErrorKind.WRONG_PASSWORD_OR_CORRUPT, ex.kind)
            assertTrue(ex.message.contains("原数据库完好无损"))
        } finally {
            assertTrue("Wrong password array must still be zeroed", wrongPw.all { it == '\u0000' })
        }

        // 2. Tampered ciphertext (SHA-256 mismatch) -> INTEGRITY_TAMPERED
        val flippedCipher = if (envelope.ciphertext.first() == 'A') "B" + envelope.ciphertext.drop(1)
        else "A" + envelope.ciphertext.drop(1)
        val tamperedShaFile = encodedFile.replace(envelope.ciphertext, flippedCipher)
        try {
            BackupV2Codec.decryptAndValidateInSandbox(tamperedShaFile, "correct-password-123".toCharArray())
            fail("Expected BackupRestoreException for SHA-256 tamper")
        } catch (ex: BackupRestoreException) {
            assertEquals(BackupRestoreErrorKind.INTEGRITY_TAMPERED, ex.kind)
        }

        // 3. Tampered ciphertext WITH recomputed SHA-256 -> AES-GCM authentication tag rejects it!
        val recomputedSha = MessageDigest.getInstance("SHA-256")
            .digest(flippedCipher.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val tamperedGcmFile = tamperedShaFile.replace(envelope.sha256, recomputedSha)
        try {
            BackupV2Codec.decryptAndValidateInSandbox(tamperedGcmFile, "correct-password-123".toCharArray())
            fail("Expected BackupRestoreException for AES-GCM auth failure")
        } catch (ex: BackupRestoreException) {
            assertEquals(BackupRestoreErrorKind.WRONG_PASSWORD_OR_CORRUPT, ex.kind)
        }

        // 4. Broken FK inside decrypted payload -> SCHEMA_OR_FK_INVALID inside sandbox
        val brokenFkPayload = payload.copy(
            planItems = listOf(payload.planItems.single().copy(planId = "missing-plan-id")),
        )
        val (brokenEncoded, _) = BackupV2Codec.encryptToLhpEnc(
            brokenFkPayload,
            "correct-password-123".toCharArray(),
        )
        try {
            BackupV2Codec.decryptAndValidateInSandbox(brokenEncoded, "correct-password-123".toCharArray())
            fail("Expected BackupRestoreException for broken FK")
        } catch (ex: BackupRestoreException) {
            assertEquals(BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID, ex.kind)
            assertTrue(ex.message.contains("外键"))
        }

        // 5. Confirmed health_records_v2 with missing canonicalValue -> SCHEMA_OR_FK_INVALID
        val badHealthPayload = payload.copy(
            healthRecordsV2 = listOf(
                payload.healthRecordsV2.first().copy(
                    canonicalValue = null,
                    verificationState = HealthVerificationState.CONFIRMED,
                ),
            ),
        )
        val (badHealthEncoded, _) = BackupV2Codec.encryptToLhpEnc(
            badHealthPayload,
            "correct-password-123".toCharArray(),
        )
        try {
            BackupV2Codec.decryptAndValidateInSandbox(badHealthEncoded, "correct-password-123".toCharArray())
            fail("Expected BackupRestoreException for unverified canonical value")
        } catch (ex: BackupRestoreException) {
            assertEquals(BackupRestoreErrorKind.SCHEMA_OR_FK_INVALID, ex.kind)
        }
    }

    @Test
    fun legacyV1EncryptedEnvelopeRestoresAndNormalizesHealthRecordsToV2() {
        val ts = 1_797_480_000_000L
        val v1Payload = BackupPayload(
            version = 1,
            exportedAt = ts,
            profile = UserProfileEntity(displayName = "旧版用户", region = "CN", emergencyNumber = "120", updatedAt = ts),
            healthRecords = listOf(
                HealthRecordEntity("hr-mgdl", "blood_glucose", 99.0, "mg/dL", ts, "manual"),
                HealthRecordEntity("hr-nounit", "blood_glucose", 5.5, "", ts, "manual"),
                HealthRecordEntity("hr-sensor", "steps", 8888.0, "步", ts, OnDeviceStepSnapshot.SOURCE),
            ),
            medications = emptyList(),
            goals = listOf(LifeGoalEntity("g1", "health", "规律睡眠", "7.5h", 5, createdAt = ts)),
            constraints = emptyList(),
            plans = listOf(PlanEntity("p1", "旧周计划", ts, ts + 86_400_000L, "confirmed", "normal", "", "", createdAt = ts)),
            planItems = listOf(PlanItemEntity("i1", "p1", "health", "散步", "", ts, ts + 1_800_000L, 4, "low", 0.0)),
            checkIns = emptyList(),
            riskAlerts = emptyList(),
            calendarLinks = emptyList(),
            consentReceipts = emptyList(),
            backupManifests = emptyList(),
        )
        val gson = Gson()
        val envelope = BackupCrypto.encrypt(gson.toJson(v1Payload), "legacy-v1-pass123".toCharArray())
        val restored = BackupV2Codec.decryptAndValidateInSandbox(
            gson.toJson(envelope),
            "legacy-v1-pass123".toCharArray(),
        )
        assertEquals(1, restored.sourceVersion)
        assertEquals(2, restored.healthRecordsV2.size) // sensor row stripped
        val mgdl = restored.healthRecordsV2.first { it.id == "hr-mgdl" }
        assertEquals(HealthVerificationState.CONFIRMED, mgdl.verificationState)
        assertEquals(5.494, mgdl.canonicalValue!!, 0.02)
        val noUnit = restored.healthRecordsV2.first { it.id == "hr-nounit" }
        assertEquals(HealthVerificationState.PENDING_UNIT, noUnit.verificationState)
        assertNull(noUnit.canonicalValue)
    }

    @Test
    fun f9_safBackupPolicyPrunesBeyondFiveRollingFilesAndRemindsAfterFourteenDays() {
        val files = listOf(
            "notes.txt",
            "life-health-backup-20261201-090000.lhpenc",
            "life-health-backup-20261203-090000.lhpenc",
            "life-health-backup-20261205-090000.lhpenc",
            "life-health-backup-20261207-090000.lhpenc",
            "life-health-backup-20261209-090000.lhpenc",
            "life-health-backup-20261211-090000.lhpenc",
            "life-health-backup-20261213-090000.lhpenc",
        )
        val toPrune = SafBackupPolicy.selectFilesToPrune(files, maxKeep = 5)
        assertEquals(
            listOf(
                "life-health-backup-20261201-090000.lhpenc",
                "life-health-backup-20261203-090000.lhpenc",
            ),
            toPrune,
        )

        val dayMs = 24L * 60L * 60L * 1000L
        val t0 = 1_790_000_000_000L
        // No reminder if no writes occurred after last backup
        assertFalse(SafBackupPolicy.shouldShowBackupReminder(t0, t0 - dayMs, t0 - 20 * dayMs, t0 + 15 * dayMs))
        // No reminder before 14 days
        assertFalse(SafBackupPolicy.shouldShowBackupReminder(t0, t0 + dayMs, t0 - dayMs, t0 + 13 * dayMs))
        // Reminder triggers at >= 14 days with newer writes
        assertTrue(SafBackupPolicy.shouldShowBackupReminder(t0, t0 + dayMs, t0 - dayMs, t0 + 14 * dayMs))
        val name = SafBackupPolicy.buildRollingFileName(t0, ZoneId.of("Asia/Shanghai"))
        assertTrue(name.startsWith(SafBackupPolicy.FILE_PREFIX) && name.endsWith(SafBackupPolicy.FILE_EXTENSION))
    }

    @Test
    fun stage2UiAndScopeGuardrailsAreEnforced() {
        val settingsSrc = locateFile("代码/android/app/src/main/java/com/project011/lifehealthplanner/ui/screens/SettingsScreen.kt").readText()
        assertTrue("SettingsScreen must be a full-screen Scaffold", settingsSrc.contains("Scaffold("))
        assertFalse("SettingsScreen must not hardcode legacy 0.1.4", settingsSrc.contains("0.1.4"))

        val healthSrc = locateFile("代码/android/app/src/main/java/com/project011/lifehealthplanner/ui/screens/HealthScreen.kt").readText()
        assertTrue("HealthScreen must render native Compose Canvas trend", healthSrc.contains("Canvas("))
        assertTrue("HealthScreen must expose 5-second sleep+steps quick entry", healthSrc.contains("昨晚睡眠"))

        val repoSrc = locateFile("代码/android/app/src/main/java/com/project011/lifehealthplanner/data/AppRepository.kt").readText()
        assertFalse("Legacy take(100) raw health dump must be removed", repoSrc.contains("dao.getHealthRecords().take(100)"))

        val gradleSrc = locateFile("代码/android/app/build.gradle.kts").readText()
        assertFalse("Unused zxing dependency must be removed", gradleSrc.contains("zxing-android-embedded"))
        assertTrue("kotlinx-serialization must be enabled", gradleSrc.contains("kotlinx-serialization-json"))
    }

    private fun sampleV2Payload(ts: Long) = BackupPayloadV2(
        version = BackupPayloadV2.CURRENT_VERSION,
        exportedAt = ts,
        profile = UserProfileSnapshot(
            id = 1,
            displayName = "测试用户",
            region = "CN",
            emergencyNumber = "120",
            sleepHours = 7.5,
            timezone = "Asia/Shanghai",
            onboardingComplete = true,
            updatedAt = ts,
        ),
        healthRecordsV2 = listOf(
            HealthRecordV2Snapshot(
                id = "hr2-sleep",
                kind = HealthMetricKind.SLEEP,
                rawValue = 7.5,
                rawUnit = "h",
                canonicalValue = 7.5,
                canonicalUnit = "h",
                measurementContext = HealthMeasurementContext.UNSPECIFIED,
                granularity = HealthGranularity.DAILY_TOTAL,
                logicalDate = "2026-12-17",
                observedStartAt = ts - 28_800_000L,
                observedEndAt = ts,
                recordedAt = ts,
                timezone = "Asia/Shanghai",
                source = "manual:quick_daily",
                verificationState = HealthVerificationState.CONFIRMED,
            ),
            HealthRecordV2Snapshot(
                id = "hr2-sensor-strip",
                kind = HealthMetricKind.STEPS,
                rawValue = 3200.0,
                rawUnit = "步",
                canonicalValue = 3200.0,
                canonicalUnit = "步",
                granularity = HealthGranularity.SINCE_BOOT_DELTA,
                logicalDate = "2026-12-17",
                observedStartAt = ts,
                observedEndAt = ts,
                recordedAt = ts,
                timezone = "Asia/Shanghai",
                source = OnDeviceStepSnapshot.SOURCE,
                verificationState = HealthVerificationState.CONFIRMED,
            ),
        ),
        goals = listOf(LifeGoalSnapshot("g1", "learning", "深度阅读", "每周 3 小时", 5, createdAt = ts)),
        commitments = listOf(
            CommitmentSnapshot(
                id = "c1", goalId = "g1", kind = "WEEKLY_QUOTA", unit = "MINUTES", targetAmount = 180,
                periodKey = "2026-W51", timezone = "Asia/Shanghai", domain = "learning", title = "阅读",
                createdAt = ts, updatedAt = ts,
            ),
        ),
        plans = listOf(PlanSnapshot("p1", "W51", ts, ts + 604_800_000L, "confirmed", "normal", "", "", createdAt = ts)),
        planItems = listOf(
            PlanItemSnapshot(
                id = "item1", planId = "p1", domain = "learning", title = "读 1 章", description = "",
                startAt = ts, endAt = ts + 3_600_000L, priority = 5, energy = "high", estimatedCost = 0.0,
                commitmentId = "c1", estimatedMinutes = 60, version = 1, updatedAt = ts,
            ),
        ),
        completionLedger = listOf(
            CompletionLedgerSnapshot(
                operationId = "op1", planItemId = "item1", commitmentId = "c1", actionType = "COMPLETE",
                actualMinutes = 65, effectiveDate = "2026-12-17", effectiveWeek = "2026-W51",
                originalCommitmentWeek = "2026-W51", difficulty = null, energy = null, createdAt = ts,
            ),
        ),
        dailyReviews = listOf(
            DailyReviewSnapshot("2026-12-17", overallEnergy = "MEDIUM", regimeTag = "REST_DAY", note = "轻松恢复", createdAt = ts, updatedAt = ts),
        ),
        calibrationStats = listOf(
            CalibrationStatSnapshotDto("dur:learning", "DURATION_RATIO", 1.12, 6.2, 1, ts, false),
        ),
    )

    private fun locateFile(repoRelativePath: String): File {
        val strippedAndroid = repoRelativePath.removePrefix("代码/android/")
        val strippedApp = strippedAndroid.removePrefix("app/")
        val candidates = listOf(strippedApp, strippedAndroid, repoRelativePath).distinct()
        var dir: File? = File(".").absoluteFile.normalize()
        while (dir != null) {
            for (c in candidates) {
                val f = File(dir, c)
                if (f.isFile) return f
            }
            dir = dir.parentFile
        }
        error("Unable to locate $repoRelativePath")
    }
}
