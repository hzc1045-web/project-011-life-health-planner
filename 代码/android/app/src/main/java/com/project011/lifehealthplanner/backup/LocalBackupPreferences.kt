package com.project011.lifehealthplanner.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.documentfile.provider.DocumentFile
import com.project011.lifehealthplanner.data.local.AppDatabase
import java.io.File

data class SafBackupTreeState(
    val treeUriString: String?,
    val displayLabel: String?,
    val lastBackupAtMs: Long,
    val lastDataWriteAtMs: Long,
    val firstDataWriteAtMs: Long,
)

data class OriginOsHealthDiagnostics(
    val ignoringBatteryOptimizations: Boolean,
    val exactAlarmAllowed: Boolean,
    val calendarPermissionGranted: Boolean,
    val notificationPermissionGranted: Boolean,
    val deviceManufacturer: String,
)

class LocalBackupPreferences(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun readSafState(): SafBackupTreeState = SafBackupTreeState(
        treeUriString = prefs.getString(KEY_SAF_TREE_URI, null),
        displayLabel = prefs.getString(KEY_SAF_TREE_LABEL, null),
        lastBackupAtMs = prefs.getLong(KEY_LAST_BACKUP_AT, 0L),
        lastDataWriteAtMs = prefs.getLong(KEY_LAST_DATA_WRITE_AT, 0L),
        firstDataWriteAtMs = prefs.getLong(KEY_FIRST_DATA_WRITE_AT, 0L),
    )

    fun saveSafTreeUri(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { appContext.contentResolver.takePersistableUriPermission(uri, flags) }
        val doc = runCatching { DocumentFile.fromTreeUri(appContext, uri) }.getOrNull()
        val label = doc?.name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "已授权目录"
        prefs.edit()
            .putString(KEY_SAF_TREE_URI, uri.toString())
            .putString(KEY_SAF_TREE_LABEL, label)
            .apply()
    }

    fun clearSafTreeUri() {
        prefs.edit()
            .remove(KEY_SAF_TREE_URI)
            .remove(KEY_SAF_TREE_LABEL)
            .apply()
    }

    fun recordSuccessfulBackup(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_BACKUP_AT, nowMs).apply()
    }

    fun recordDataWrite(nowMs: Long = System.currentTimeMillis()) {
        val editor = prefs.edit().putLong(KEY_LAST_DATA_WRITE_AT, nowMs)
        if (prefs.getLong(KEY_FIRST_DATA_WRITE_AT, 0L) <= 0L) {
            editor.putLong(KEY_FIRST_DATA_WRITE_AT, nowMs)
        }
        editor.apply()
    }

    fun isCalendarMaskSensitiveEnabled(): Boolean =
        prefs.getBoolean(KEY_CALENDAR_MASK_SENSITIVE, true)

    fun setCalendarMaskSensitiveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CALENDAR_MASK_SENSITIVE, enabled).apply()
    }

    fun writeTextToUri(uri: Uri, content: String) {
        appContext.contentResolver.openOutputStream(uri, "wt")
            ?.bufferedWriter(Charsets.UTF_8)
            ?.use { it.write(content) }
            ?: error("无法写入目标备份文件")
    }

    fun readTextFromUri(uri: Uri): String =
        appContext.contentResolver.openInputStream(uri)
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: error("无法读取所选备份文件")

    /**
     * Writes a timestamped `.lhpenc` file to the persisted SAF folder and prunes older rolling
     * files beyond [SafBackupPolicy.MAX_ROLLING_FILES] (default 5).
     */
    fun writeRollingBackupToSafTree(
        content: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val uriString = prefs.getString(KEY_SAF_TREE_URI, null)
            ?: error("尚未授权 SAF 备份目录")
        val treeUri = Uri.parse(uriString)
        val root = DocumentFile.fromTreeUri(appContext, treeUri)
            ?.takeIf { it.exists() && it.canWrite() }
            ?: error("已授权的 SAF 目录不可写，请重新选择备份目录")

        val fileName = SafBackupPolicy.buildRollingFileName(nowMs)
        val target = root.createFile("application/octet-stream", fileName)
            ?: error("无法在所选目录创建备份文件 $fileName")
        writeTextToUri(target.uri, content)

        // Prune oldest rolling files beyond maxKeep=5
        val existingFiles = root.listFiles().filter { it.isFile && it.name != null }
        val toPrune = SafBackupPolicy.selectFilesToPrune(
            existingFileNames = existingFiles.mapNotNull { it.name },
            maxKeep = SafBackupPolicy.MAX_ROLLING_FILES,
        ).toSet()
        existingFiles.forEach { file ->
            if (file.name in toPrune) {
                runCatching { file.delete() }
            }
        }
        recordSuccessfulBackup(nowMs)
        return fileName
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(appContext.packageName) }.getOrDefault(false)
    }

    fun createBatteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun createAppDetailsSettingsIntent(): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", appContext.packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun preserveCorruptDbAndPrepareFreshRecovery(nowMs: Long = System.currentTimeMillis()): File? {
        val dbFile = appContext.getDatabasePath(AppDatabase.DATABASE_NAME)
        var preserved: File? = null
        if (dbFile.exists() && dbFile.length() > 0L) {
            val archive = File(dbFile.parentFile, "${dbFile.name}.corrupt.$nowMs.bak")
            if (dbFile.renameTo(archive)) {
                preserved = archive
            }
        }
        listOf("-wal", "-shm").forEach { suffix ->
            val companion = File(dbFile.parentFile, "${dbFile.name}$suffix")
            if (companion.exists()) {
                val archive = File(dbFile.parentFile, "${dbFile.name}.corrupt.$nowMs.bak$suffix")
                runCatching { companion.renameTo(archive) }
            }
        }
        // Clear wrapped key preference only AFTER archiving the unreadable db file so a fresh DB can be initialized.
        appContext.getSharedPreferences("database_key", Context.MODE_PRIVATE).edit().clear().apply()
        return preserved
    }

    companion object {
        private const val PREFS_NAME = "local_saf_backup_prefs"
        private const val KEY_SAF_TREE_URI = "saf_tree_uri"
        private const val KEY_SAF_TREE_LABEL = "saf_tree_label"
        private const val KEY_LAST_BACKUP_AT = "last_backup_at_ms"
        private const val KEY_LAST_DATA_WRITE_AT = "last_data_write_at_ms"
        private const val KEY_FIRST_DATA_WRITE_AT = "first_data_write_at_ms"
        private const val KEY_CALENDAR_MASK_SENSITIVE = "calendar_mask_sensitive"

        fun deviceManufacturer(): String = Build.MANUFACTURER.orEmpty()
    }
}
