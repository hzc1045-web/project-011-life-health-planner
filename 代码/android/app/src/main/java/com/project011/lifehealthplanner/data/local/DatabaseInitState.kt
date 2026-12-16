package com.project011.lifehealthplanner.data.local

import java.security.GeneralSecurityException
import java.security.KeyStoreException
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class DatabaseFailureKind {
    KEYSTORE_UNAVAILABLE,
    OPEN_OR_MIGRATION_FAILED,
}

data class DatabaseFailureInfo(
    val kind: DatabaseFailureKind,
    val title: String,
    val userMessage: String,
    val technicalSummary: String,
    val databaseFileExists: Boolean,
    val databaseFileSizeBytes: Long,
    val originalDatabasePreserved: Boolean = true,
) {
    fun diagnosticReport(appVersion: String, sdkInt: Int): String {
        val safeVersion = appVersion.trim().ifEmpty { "unknown" }
        val safeSummary = technicalSummary
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .trim()
            .ifEmpty { "none" }
        val safeSizeBytes = if (databaseFileExists) databaseFileSizeBytes.coerceAtLeast(0L) else 0L
        val fileStatus = if (databaseFileExists) {
            "exists ($safeSizeBytes bytes)"
        } else {
            "not_created (0 bytes)"
        }
        return buildString {
            appendLine("LifeHealthPlanner Database Diagnostic Report")
            appendLine("app_version: $safeVersion")
            appendLine("android_sdk_int: $sdkInt")
            appendLine("failure_kind: ${kind.name}")
            appendLine("original_database_preserved: $originalDatabasePreserved")
            appendLine("database_file_name: ${AppDatabase.DATABASE_NAME}")
            appendLine("database_file_exists: $databaseFileExists")
            appendLine("database_file_size_bytes: $safeSizeBytes")
            appendLine("database_file_status: $fileStatus")
            append("technical_summary: $safeSummary")
        }
    }
}

sealed interface DatabaseInitState<out T> {
    data object Opening : DatabaseInitState<Nothing>
    data class Ready<T>(val value: T) : DatabaseInitState<T>
    data class Failed(val info: DatabaseFailureInfo) : DatabaseInitState<Nothing>
}

class DatabaseKeyUnavailableException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class DatabaseFileSnapshot(
    val exists: Boolean,
    val sizeBytes: Long,
)

object DatabaseInitFailureClassifier {
    private const val MAX_SUMMARY_DETAIL_LENGTH = 240

    fun classify(error: Throwable, fileSnapshot: DatabaseFileSnapshot): DatabaseFailureInfo {
        val causeChain = collectCauseChain(error)
        val isKeystoreFailure = causeChain.any(::isKeystoreCause)
        val kind = if (isKeystoreFailure) {
            DatabaseFailureKind.KEYSTORE_UNAVAILABLE
        } else {
            DatabaseFailureKind.OPEN_OR_MIGRATION_FAILED
        }
        val safeSizeBytes = if (fileSnapshot.exists) fileSnapshot.sizeBytes.coerceAtLeast(0L) else 0L
        val title = when (kind) {
            DatabaseFailureKind.KEYSTORE_UNAVAILABLE -> "本地安全密钥暂不可用"
            DatabaseFailureKind.OPEN_OR_MIGRATION_FAILED -> "本地数据库暂时无法打开"
        }
        val userMessage = when (kind) {
            DatabaseFailureKind.KEYSTORE_UNAVAILABLE ->
                "无法通过系统 Keystore 解锁本地加密数据库。原加密数据库文件（${AppDatabase.DATABASE_NAME}）已原地保留，不会被自动清空或覆盖。"
            DatabaseFailureKind.OPEN_OR_MIGRATION_FAILED ->
                "打开或校验本地加密数据库时发生异常。原加密数据库文件（${AppDatabase.DATABASE_NAME}）已原地保留，不会被自动清空或覆盖。"
        }
        return DatabaseFailureInfo(
            kind = kind,
            title = title,
            userMessage = userMessage,
            technicalSummary = buildTechnicalSummary(causeChain),
            databaseFileExists = fileSnapshot.exists,
            databaseFileSizeBytes = safeSizeBytes,
            originalDatabasePreserved = true,
        )
    }

    private fun collectCauseChain(error: Throwable): List<Throwable> {
        val chain = mutableListOf<Throwable>()
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        while (current != null && visited.add(current)) {
            chain.add(current)
            current = current.cause
        }
        return chain
    }

    private fun isKeystoreCause(cause: Throwable): Boolean =
        cause is DatabaseKeyUnavailableException ||
            cause is GeneralSecurityException ||
            cause is KeyStoreException ||
            cause.javaClass.name == "android.security.KeyStoreException"

    private fun buildTechnicalSummary(causeChain: List<Throwable>): String {
        val typeChain = causeChain
            .map { cause -> cause.javaClass.simpleName.ifBlank { cause.javaClass.name } }
            .distinct()
            .joinToString(" -> ")
            .ifBlank { "UnknownError" }
        val detail = causeChain
            .asReversed()
            .firstNotNullOfOrNull { cause ->
                cause.message
                    ?.replace(Regex("[\\r\\n\\t]+"), " ")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
            ?.take(MAX_SUMMARY_DETAIL_LENGTH)
        return if (detail != null) "$typeChain: $detail" else typeChain
    }
}

class DatabaseBootstrapController<T>(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val inspectDatabaseFile: () -> DatabaseFileSnapshot,
    private val open: suspend () -> T,
) {
    private val lock = Any()
    private val _state = MutableStateFlow<DatabaseInitState<T>>(DatabaseInitState.Opening)
    val state: StateFlow<DatabaseInitState<T>> = _state.asStateFlow()

    private var started = false
    private var inFlight = false
    private var activeJob: Job? = null

    fun startIfNeeded() {
        val jobToStart = synchronized(lock) {
            if (started) return
            started = true
            createOpenJobLocked()
        }
        jobToStart.start()
    }

    fun retry() {
        val jobToStart = synchronized(lock) {
            if (_state.value is DatabaseInitState.Ready || inFlight) return
            started = true
            _state.value = DatabaseInitState.Opening
            createOpenJobLocked()
        }
        jobToStart.start()
    }

    private fun createOpenJobLocked(): Job {
        inFlight = true
        lateinit var job: Job
        job = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            val outcome: DatabaseInitState<T> = try {
                DatabaseInitState.Ready(open())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val snapshot = try {
                    inspectDatabaseFile()
                } catch (_: Throwable) {
                    DatabaseFileSnapshot(exists = false, sizeBytes = 0L)
                }
                DatabaseInitState.Failed(DatabaseInitFailureClassifier.classify(error, snapshot))
            }
            synchronized(lock) {
                if (activeJob === job) {
                    _state.value = outcome
                    inFlight = false
                    activeJob = null
                }
            }
        }
        activeJob = job
        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeJob === job) {
                    inFlight = false
                    activeJob = null
                }
            }
        }
        return job
    }
}
