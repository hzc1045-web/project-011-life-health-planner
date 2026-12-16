package com.project011.lifehealthplanner.data.local

import java.nio.file.Files
import java.security.KeyStoreException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseBootstrapControllerTest {
    @Test
    fun startsInOpeningAndTransitionsToReadyOnAsyncOpenSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val openGate = CompletableDeferred<String>()
        val controller = DatabaseBootstrapController(
            scope = this,
            ioDispatcher = dispatcher,
            inspectDatabaseFile = { DatabaseFileSnapshot(exists = true, sizeBytes = 4096L) },
            open = { openGate.await() },
        )

        assertEquals(DatabaseInitState.Opening, controller.state.value)

        controller.startIfNeeded()
        runCurrent()
        assertEquals(DatabaseInitState.Opening, controller.state.value)

        openGate.complete("db-instance")
        advanceUntilIdle()
        assertEquals(DatabaseInitState.Ready("db-instance"), controller.state.value)
    }

    @Test
    fun keystoreUnavailablePreservesOriginalDatabaseFileOnDisk() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tempDbFile = Files.createTempFile("life-health-keystore-test", ".db").toFile()
        val originalBytes = byteArrayOf(0x53, 0x51, 0x4C, 0x43, 0x11, 0x22, 0x33, 0x44)
        tempDbFile.writeBytes(originalBytes)

        try {
            val controller = DatabaseBootstrapController<String>(
                scope = this,
                ioDispatcher = dispatcher,
                inspectDatabaseFile = {
                    DatabaseFileSnapshot(
                        exists = tempDbFile.exists(),
                        sizeBytes = if (tempDbFile.exists()) tempDbFile.length() else 0L,
                    )
                },
                open = {
                    throw DatabaseKeyUnavailableException(
                        "检测到现有加密数据库，但本地 Keystore 包装密钥缺失，已原地保留原数据库",
                    )
                },
            )

            controller.startIfNeeded()
            advanceUntilIdle()

            val failed = controller.state.value as DatabaseInitState.Failed
            assertEquals(DatabaseFailureKind.KEYSTORE_UNAVAILABLE, failed.info.kind)
            assertTrue(failed.info.originalDatabasePreserved)
            assertTrue(failed.info.databaseFileExists)
            assertEquals(originalBytes.size.toLong(), failed.info.databaseFileSizeBytes)
            assertTrue(tempDbFile.exists())
            assertArrayEquals(originalBytes, tempDbFile.readBytes())
        } finally {
            tempDbFile.delete()
        }
    }

    @Test
    fun nestedAeadBadTagAndKeyStoreExceptionClassifyAsKeystoreUnavailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tempDbFile = Files.createTempFile("life-health-aead-test", ".db").toFile()
        val originalBytes = "encrypted-sqlcipher-header".toByteArray(Charsets.UTF_8)
        tempDbFile.writeBytes(originalBytes)

        try {
            val controller = DatabaseBootstrapController<String>(
                scope = this,
                ioDispatcher = dispatcher,
                inspectDatabaseFile = {
                    DatabaseFileSnapshot(exists = tempDbFile.exists(), sizeBytes = tempDbFile.length())
                },
                open = {
                    throw RuntimeException("wrap", AEADBadTagException("Tag mismatch"))
                },
            )

            controller.startIfNeeded()
            advanceUntilIdle()

            val failed = controller.state.value as DatabaseInitState.Failed
            assertEquals(DatabaseFailureKind.KEYSTORE_UNAVAILABLE, failed.info.kind)
            assertTrue(failed.info.originalDatabasePreserved)
            assertTrue(failed.info.technicalSummary.contains("AEADBadTagException"))
            assertTrue(tempDbFile.exists())
            assertArrayEquals(originalBytes, tempDbFile.readBytes())

            val keyStoreInfo = DatabaseInitFailureClassifier.classify(
                IllegalStateException("outer", KeyStoreException("AndroidKeyStore unavailable")),
                DatabaseFileSnapshot(exists = true, sizeBytes = 128L),
            )
            assertEquals(DatabaseFailureKind.KEYSTORE_UNAVAILABLE, keyStoreInfo.kind)
            assertTrue(keyStoreInfo.originalDatabasePreserved)
        } finally {
            tempDbFile.delete()
        }
    }

    @Test
    fun genericOpenOrMigrationExceptionClassifiesAsOpenFailedAndPreservesDatabaseFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tempDbFile = Files.createTempFile("life-health-sqlite-test", ".db").toFile()
        val originalBytes = ByteArray(512) { index -> (index % 127).toByte() }
        tempDbFile.writeBytes(originalBytes)

        try {
            val controller = DatabaseBootstrapController<String>(
                scope = this,
                ioDispatcher = dispatcher,
                inspectDatabaseFile = {
                    DatabaseFileSnapshot(exists = tempDbFile.exists(), sizeBytes = tempDbFile.length())
                },
                open = {
                    throw IllegalStateException("SQLite migration verification failed")
                },
            )

            controller.startIfNeeded()
            advanceUntilIdle()

            val failed = controller.state.value as DatabaseInitState.Failed
            assertEquals(DatabaseFailureKind.OPEN_OR_MIGRATION_FAILED, failed.info.kind)
            assertTrue(failed.info.originalDatabasePreserved)
            assertTrue(failed.info.databaseFileExists)
            assertEquals(originalBytes.size.toLong(), failed.info.databaseFileSizeBytes)
            assertTrue(failed.info.technicalSummary.contains("IllegalStateException"))
            assertTrue(tempDbFile.exists())
            assertArrayEquals(originalBytes, tempDbFile.readBytes())
        } finally {
            tempDbFile.delete()
        }
    }

    @Test
    fun retryAfterFailureReturnsToOpeningAndRecoversToReady() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val attempts = AtomicInteger(0)
        val secondAttemptGate = CompletableDeferred<String>()
        val controller = DatabaseBootstrapController(
            scope = this,
            ioDispatcher = dispatcher,
            inspectDatabaseFile = { DatabaseFileSnapshot(exists = true, sizeBytes = 2048L) },
            open = {
                if (attempts.incrementAndGet() == 1) {
                    throw DatabaseKeyUnavailableException("keystore temporarily locked")
                }
                secondAttemptGate.await()
            },
        )

        controller.startIfNeeded()
        advanceUntilIdle()
        assertTrue(controller.state.value is DatabaseInitState.Failed)
        assertEquals(1, attempts.get())

        controller.retry()
        assertEquals(DatabaseInitState.Opening, controller.state.value)
        runCurrent()
        assertEquals(2, attempts.get())

        // Calling retry while an open attempt is already in flight must not trigger a duplicate open.
        controller.retry()
        runCurrent()
        assertEquals(2, attempts.get())

        secondAttemptGate.complete("recovered-db")
        advanceUntilIdle()
        assertEquals(DatabaseInitState.Ready("recovered-db"), controller.state.value)

        // Calling retry after Ready must be a no-op.
        controller.retry()
        advanceUntilIdle()
        assertEquals(2, attempts.get())
        assertEquals(DatabaseInitState.Ready("recovered-db"), controller.state.value)
    }

    @Test
    fun startIfNeededIsIdempotentAndDoesNotInvokeOpenMultipleTimes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val openCalls = AtomicInteger(0)
        val gate = CompletableDeferred<String>()
        val controller = DatabaseBootstrapController(
            scope = this,
            ioDispatcher = dispatcher,
            inspectDatabaseFile = { DatabaseFileSnapshot(exists = false, sizeBytes = 0L) },
            open = {
                openCalls.incrementAndGet()
                gate.await()
            },
        )

        controller.startIfNeeded()
        controller.startIfNeeded()
        controller.startIfNeeded()
        runCurrent()
        assertEquals(1, openCalls.get())

        gate.complete("single-open")
        advanceUntilIdle()

        controller.startIfNeeded()
        advanceUntilIdle()
        assertEquals(1, openCalls.get())
        assertEquals(DatabaseInitState.Ready("single-open"), controller.state.value)
    }

    @Test
    fun cancellationExceptionIsPropagatedInsteadOfClassifiedAsFailed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = DatabaseBootstrapController<String>(
            scope = this,
            ioDispatcher = dispatcher,
            inspectDatabaseFile = { DatabaseFileSnapshot(exists = true, sizeBytes = 1024L) },
            open = { throw CancellationException("cancelled by caller") },
        )

        controller.startIfNeeded()
        advanceUntilIdle()

        assertFalse(controller.state.value is DatabaseInitState.Failed)
        assertEquals(DatabaseInitState.Opening, controller.state.value)
    }

    @Test
    fun diagnosticReportContainsExpectedFieldsWithoutNullPointerException() {
        val info = DatabaseInitFailureClassifier.classify(
            DatabaseKeyUnavailableException("keystore unavailable", AEADBadTagException("Tag mismatch")),
            DatabaseFileSnapshot(exists = true, sizeBytes = 8192L),
        )

        val report = info.diagnosticReport(appVersion = "0.1.4", sdkInt = 35)
        assertTrue(report.contains("0.1.4"))
        assertTrue(report.contains("35"))
        assertTrue(report.contains("KEYSTORE_UNAVAILABLE"))
        assertTrue(report.contains("original_database_preserved: true"))
        assertTrue(report.contains("8192"))
        assertTrue(report.contains("life-health.db"))
        assertTrue(report.contains("AEADBadTagException"))

        val blankInputInfo = DatabaseFailureInfo(
            kind = DatabaseFailureKind.OPEN_OR_MIGRATION_FAILED,
            title = "title",
            userMessage = "message",
            technicalSummary = "",
            databaseFileExists = false,
            databaseFileSizeBytes = -10L,
            originalDatabasePreserved = true,
        )
        val blankReport = blankInputInfo.diagnosticReport(appVersion = "", sdkInt = 29)
        assertTrue(blankReport.contains("unknown"))
        assertTrue(blankReport.contains("29"))
        assertTrue(blankReport.contains("OPEN_OR_MIGRATION_FAILED"))
        assertTrue(blankReport.contains("original_database_preserved: true"))
        assertTrue(blankReport.contains("database_file_size_bytes: 0"))
        assertTrue(blankReport.contains("technical_summary: none"))
    }
}
