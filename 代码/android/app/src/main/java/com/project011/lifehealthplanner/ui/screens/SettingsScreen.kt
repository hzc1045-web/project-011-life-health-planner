package com.project011.lifehealthplanner.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.project011.lifehealthplanner.BuildConfig
import com.project011.lifehealthplanner.backup.SafBackupPolicy
import com.project011.lifehealthplanner.notifications.ReminderDeliveryMode
import com.project011.lifehealthplanner.ui.AppUiState
import com.project011.lifehealthplanner.ui.AppViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Full-screen Settings, Profile/Constraints Editor, OriginOS Diagnostics, and Portable `.lhpenc`
 * SAF Encrypted Backup/Restore screen (replaces the legacy giant AlertDialog).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    viewModel: AppViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val profile = state.profile

    // Profile editing fields
    var showProfileEditor by rememberSaveable { mutableStateOf(false) }
    var displayName by remember(profile) { mutableStateOf(profile?.displayName.orEmpty()) }
    var birthDate by remember(profile) { mutableStateOf(profile?.birthDate.orEmpty()) }
    var ageBand by remember(profile) { mutableStateOf(profile?.ageBand ?: "30-39") }
    var height by remember(profile) { mutableStateOf(profile?.heightCm?.toString().orEmpty()) }
    var weight by remember(profile) { mutableStateOf(profile?.weightKg?.toString().orEmpty()) }
    var region by remember(profile) { mutableStateOf(profile?.region.orEmpty().ifBlank { "中国" }) }
    var emergency by remember(profile) { mutableStateOf(profile?.emergencyNumber.orEmpty().ifBlank { "120" }) }
    var conditions by remember(profile) { mutableStateOf(parseJsonListToCsv(profile?.conditionsJson)) }
    var allergies by remember(profile) { mutableStateOf(parseJsonListToCsv(profile?.allergiesJson)) }
    var preferences by remember(profile) { mutableStateOf(parseJsonListToCsv(profile?.preferencesJson)) }
    var workSchedule by remember(profile) { mutableStateOf(profile?.workSchedule.orEmpty()) }
    var sleepHours by remember(profile) { mutableStateOf((profile?.sleepHours ?: 8.0).toString()) }
    var weeklyBudget by remember(profile) { mutableStateOf(profile?.weeklyBudget?.toString().orEmpty()) }

    // Hard/soft constraint input
    var constraintKind by rememberSaveable { mutableStateOf("schedule") }
    var constraintDetails by rememberSaveable { mutableStateOf("") }
    var constraintIsHard by rememberSaveable { mutableStateOf(true) }

    // Portable `.lhpenc` backup password (strictly cleared on use & onDispose — X5)
    var backupPassword by remember { mutableStateOf("") }
    var pendingLhpEncExportPassword by remember { mutableStateOf<CharArray?>(null) }
    var pendingLhpEncRestorePassword by remember { mutableStateOf<CharArray?>(null) }
    var showPlaintextExportConfirm by remember { mutableStateOf(false) }

    // Frozen companion pairing (collapsible)
    var showCompanionSection by rememberSaveable { mutableStateOf(false) }
    var serverUrl by remember(state.companionServer) { mutableStateOf(state.companionServer.ifBlank { "https://" }) }
    var code by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            backupPassword = ""
            pendingLhpEncExportPassword?.fill('\u0000')
            pendingLhpEncExportPassword = null
            pendingLhpEncRestorePassword?.fill('\u0000')
            pendingLhpEncRestorePassword = null
            code = ""
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshOriginOsDiagnostics()
        viewModel.refreshReminderMode()
    }

    // SAF directory picker for rolling `.lhpenc` backups (F9)
    val safTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) viewModel.saveSafBackupTree(uri)
    }

    // Single `.lhpenc` encrypted file export
    val lhpEncExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pw = pendingLhpEncExportPassword
        pendingLhpEncExportPassword = null
        if (uri != null && pw != null) {
            viewModel.exportLhpEncToUri(uri, pw)
        } else {
            pw?.fill('\u0000')
        }
    }

    // `.lhpenc` (or legacy v1 backup) file restore
    val lhpEncRestoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val pw = pendingLhpEncRestorePassword
        pendingLhpEncRestorePassword = null
        if (uri != null && pw != null) {
            viewModel.restoreFromLhpEncUri(uri, pw)
        } else {
            pw?.fill('\u0000')
        }
    }

    // Plaintext JSON export
    val plaintextExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val content = state.exportJson
        val success = uri != null && content != null && runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(content) }
                ?: error("无法打开导出文件")
        }.isSuccess
        viewModel.exportHandled(success)
    }
    LaunchedEffect(state.exportJson) {
        if (state.exportJson != null) {
            plaintextExportLauncher.launch("life-health-planner-export.json")
        }
    }

    val calendarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        viewModel.onCalendarPermissionResult(
            result[Manifest.permission.READ_CALENDAR] == true &&
                result[Manifest.permission.WRITE_CALENDAR] == true,
        )
        viewModel.refreshOriginOsDiagnostics()
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshOriginOsDiagnostics()
    }
    val healthPermissionContract = remember { viewModel.healthPermissionContract() }
    val healthLauncher = rememberLauncherForActivityResult(healthPermissionContract) {
        viewModel.syncHealthConnect()
    }
    val deviceStepPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onDeviceStepPermissionResult(granted)
    }
    val healthConnectStatus = viewModel.healthConnectUiStatus()
    val diagnostics = state.originOsDiagnostics
    val safState = state.safBackupState

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置与灾难恢复") },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Profile & Hard Constraints Editor
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("个人画像与硬约束", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "目标睡眠 ${profile?.sleepHours ?: 8.0}h · 急救 ${profile?.emergencyNumber?.ifBlank { "120" } ?: "120"} · 硬/软约束 ${state.constraints.size} 条",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { showProfileEditor = !showProfileEditor }) {
                            Icon(
                                if (showProfileEditor) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "展开或收起画像编辑",
                            )
                        }
                    }

                    if (showProfileEditor) {
                        HorizontalDivider()
                        OutlinedTextField(
                            value = displayName,
                            onValueChange = { displayName = it },
                            label = { Text("称呼（仅本地）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = birthDate,
                                onValueChange = { birthDate = it },
                                label = { Text("出生日期") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = emergency,
                                onValueChange = { emergency = it },
                                label = { Text("当地急救电话") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = sleepHours,
                                onValueChange = { sleepHours = it.filter { c -> c.isDigit() || c == '.' } },
                                label = { Text("目标睡眠 (h)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = weeklyBudget,
                                onValueChange = { weeklyBudget = it.filter { c -> c.isDigit() || c == '.' } },
                                label = { Text("周预算上限") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = height,
                                onValueChange = { height = it.filter { c -> c.isDigit() || c == '.' } },
                                label = { Text("身高 (cm)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = weight,
                                onValueChange = { weight = it.filter { c -> c.isDigit() || c == '.' } },
                                label = { Text("体重 (kg)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        OutlinedTextField(
                            value = conditions,
                            onValueChange = { conditions = it },
                            label = { Text("既往病史或健康限制（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = allergies,
                            onValueChange = { allergies = it },
                            label = { Text("过敏史（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = preferences,
                            onValueChange = { preferences = it },
                            label = { Text("生活偏好（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = workSchedule,
                            onValueChange = { workSchedule = it },
                            label = { Text("固定作息/工作说明") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                viewModel.updateProfileInSettings(
                                    displayName = displayName,
                                    birthDate = birthDate,
                                    ageBand = ageBand,
                                    heightCm = height.toDoubleOrNull(),
                                    weightKg = weight.toDoubleOrNull(),
                                    region = region,
                                    emergencyNumber = emergency,
                                    conditions = conditions,
                                    allergies = allergies,
                                    preferences = preferences,
                                    workSchedule = workSchedule,
                                    sleepHours = sleepHours.toDoubleOrNull() ?: 8.0,
                                    weeklyBudget = weeklyBudget.toDoubleOrNull(),
                                )
                            },
                            enabled = emergency.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("保存个人画像") }

                        HorizontalDivider()
                        Text("硬约束 / 软约束清单", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("schedule" to "作息", "health" to "健康", "budget" to "预算").forEach { (k, l) ->
                                FilterChip(selected = constraintKind == k, onClick = { constraintKind = k }, label = { Text(l) })
                            }
                            FilterChip(
                                selected = constraintIsHard,
                                onClick = { constraintIsHard = !constraintIsHard },
                                label = { Text(if (constraintIsHard) "硬红线" else "软偏好") },
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = constraintDetails,
                                onValueChange = { constraintDetails = it },
                                label = { Text("如：22:30 后不安排高强度运动") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    viewModel.upsertConstraint(
                                        kind = constraintKind,
                                        details = constraintDetails,
                                        isHard = constraintIsHard,
                                    )
                                    constraintDetails = ""
                                },
                                enabled = constraintDetails.isNotBlank(),
                                modifier = Modifier.padding(top = 6.dp),
                            ) { Icon(Icons.Default.Add, contentDescription = "添加约束") }
                        }
                        state.constraints.forEach { c ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "[${if (c.isHard) "硬约束" else "软约束"} · ${c.kind}] ${c.details}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { viewModel.deleteConstraint(c.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "删除约束")
                                }
                            }
                        }
                    }
                }
            }

            // 2. Portable `.lhpenc` Encrypted Backup & SAF Rolling Folder (F9 + T14)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("本地加密备份与恢复（.lhpenc）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "端到端 AES-256-GCM + PBKDF2(210k)，零电脑依赖、不包含任何 API Key。恢复前先在沙箱校验完整性和外键，错密码或文件损坏绝不破坏原库。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    val lastBackupText = safState?.lastBackupAtMs?.takeIf { it > 0L }?.let { ts ->
                        val formatted = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                        "上次加密备份：$formatted"
                    } ?: "尚未导出过本地 .lhpenc 加密备份"
                    Text(lastBackupText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

                    // SAF persistent rolling folder
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (safState?.treeUriString != null) {
                                    "已授权滚动备份目录：${safState.displayLabel ?: "已选文件夹"}（自动保留最近 ${SafBackupPolicy.MAX_ROLLING_FILES} 份）"
                                } else {
                                    "可授权一个持久化 SAF 同步目录（如 Syncthing / 网盘 / 本地备份目录），以后 1 键滚动落盘。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { safTreeLauncher.launch(null) }) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                                    Text(
                                        if (safState?.treeUriString != null) "更换目录" else "授权 SAF 备份目录",
                                        Modifier.padding(start = 6.dp),
                                    )
                                }
                                if (safState?.treeUriString != null) {
                                    TextButton(onClick = viewModel::clearSafBackupTree) { Text("清除目录") }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = backupPassword,
                        onValueChange = { backupPassword = it },
                        label = { Text("加密/恢复密码（至少 10 位，用完即擦除）") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (safState?.treeUriString != null) {
                        Button(
                            onClick = {
                                val chars = backupPassword.toCharArray()
                                backupPassword = ""
                                viewModel.exportLhpEncToSafTree(chars)
                            },
                            enabled = backupPassword.length >= 10 && !state.loading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Backup, contentDescription = null)
                            Text("1 键滚动加密备份到已授权目录", Modifier.padding(start = 6.dp))
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val chars = backupPassword.toCharArray()
                                backupPassword = ""
                                pendingLhpEncExportPassword?.fill('\u0000')
                                pendingLhpEncExportPassword = chars
                                lhpEncExportLauncher.launch(SafBackupPolicy.buildRollingFileName(System.currentTimeMillis()))
                            },
                            enabled = backupPassword.length >= 10 && !state.loading,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Backup, contentDescription = null)
                            Text("导出 .lhpenc", Modifier.padding(start = 4.dp))
                        }
                        OutlinedButton(
                            onClick = {
                                val chars = backupPassword.toCharArray()
                                backupPassword = ""
                                pendingLhpEncRestorePassword?.fill('\u0000')
                                pendingLhpEncRestorePassword = chars
                                lhpEncRestoreLauncher.launch(arrayOf("*/*"))
                            },
                            enabled = backupPassword.length >= 10 && !state.loading,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null)
                            Text("导入恢复", Modifier.padding(start = 4.dp))
                        }
                    }

                    TextButton(
                        onClick = { showPlaintextExportConfirm = true },
                        modifier = Modifier.align(Alignment.End),
                    ) { Text("导出明文 JSON（含敏感信息，需确认）") }
                }
            }

            // 3. Calendar Desensitization & OriginOS Keep-Alive / Exact Alarm Diagnostics (F6)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("日历隐私与 OriginOS 提醒诊断", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("日历敏感域默认脱敏")
                            Text(
                                "开启后，健康/用药类事项写入专属系统日历仅显示「个人安排」且空描述",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.calendarMaskSensitive,
                            onCheckedChange = viewModel::setCalendarMaskSensitive,
                        )
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("系统日历原生提醒兜底（互斥防双响）")
                            Text(
                                when (state.reminderDeliveryMode) {
                                    ReminderDeliveryMode.EXACT_ALARM -> "当前通道：精确闹钟（日历 HAS_ALARM=0）"
                                    ReminderDeliveryMode.CALENDAR_FALLBACK -> "当前通道：专属日历原生提前提醒（已停发本地重复闹钟）"
                                    ReminderDeliveryMode.EXACT_ALARM_UNAVAILABLE -> "精确闹钟权限已被系统回收，建议修复或开启日历兜底"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.calendarFallbackPreferred,
                            onCheckedChange = viewModel::setCalendarFallbackPreferred,
                        )
                    }

                    HorizontalDivider()
                    val batteryOk = diagnostics?.ignoringBatteryOptimizations == true
                    val alarmOk = diagnostics?.exactAlarmAllowed == true
                    val calOk = diagnostics?.calendarPermissionGranted == true
                    val notifOk = diagnostics?.notificationPermissionGranted == true
                    Text(
                        "设备诊断${diagnostics?.deviceManufacturer?.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()}：" +
                            "电池不受限 ${if (batteryOk) "✓" else "待设置"} · " +
                            "精确闹钟 ${if (alarmOk) "✓" else "待授权"} · " +
                            "日历 ${if (calOk) "✓" else "未授权"} · " +
                            "通知 ${if (notifOk) "✓" else "未授权"}",
                        style = MaterialTheme.typography.bodySmall,
                    )

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                viewModel.createBatteryOptimizationSettingsIntent()?.let { intent ->
                                    runCatching { context.startActivity(intent) }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("电池不受限") }
                        OutlinedButton(
                            onClick = {
                                viewModel.createExactAlarmSettingsIntent()?.let { intent ->
                                    runCatching { context.startActivity(intent) }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("精确闹钟权限") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                calendarLauncher.launch(
                                    arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
                                )
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("授权日历") }
                        if (Build.VERSION.SDK_INT >= 33) {
                            OutlinedButton(
                                onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                modifier = Modifier.weight(1f),
                            ) { Text("授权通知") }
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.createAppDetailsSettingsIntent()?.let { intent ->
                                    runCatching { context.startActivity(intent) }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("应用保活页") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (healthConnectStatus.isAvailable) {
                            OutlinedButton(
                                onClick = { healthLauncher.launch(viewModel.healthPermissions()) },
                                modifier = Modifier.weight(1f),
                            ) { Text("Health Connect") }
                        }
                        if (healthConnectStatus.onDeviceStepCountingAvailable) {
                            OutlinedButton(
                                onClick = {
                                    if (healthConnectStatus.onDeviceStepPermissionGranted) {
                                        viewModel.readOnDeviceSteps()
                                    } else {
                                        deviceStepPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("本机计步权限") }
                        }
                    }
                }
            }

            // 4. App Biometric Lock
            Card(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("生物识别锁", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "冷启动及切入后台超过 60 秒后自动重新锁定（旋转屏幕不误锁）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.profile?.appLockEnabled == true,
                        onCheckedChange = viewModel::setAppLock,
                    )
                }
            }

            // 5. Frozen Legacy Companion Pairing (collapsible, zero main-flow dependency)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("旧版电脑中转（历史兼容）", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (state.paired) "已配对：${state.companionServer}" else "离线主流程无需电脑中转",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { showCompanionSection = !showCompanionSection }) {
                            Icon(
                                if (showCompanionSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "展开或收起电脑配对",
                            )
                        }
                    }
                    if (showCompanionSection) {
                        HorizontalDivider()
                        if (state.paired) {
                            Text(
                                if (state.companionProvider.isBlank()) "当前 AI：状态未刷新" else "当前 AI：${state.companionProvider}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = viewModel::refreshCompanionStatus) { Text("刷新状态") }
                                OutlinedButton(onClick = viewModel::clearPairing) { Text("清除配对") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val chars = backupPassword.toCharArray()
                                        backupPassword = ""
                                        viewModel.backup(chars)
                                    },
                                    enabled = backupPassword.length >= 10,
                                ) { Text("上传电脑备份") }
                                OutlinedButton(
                                    onClick = {
                                        val chars = backupPassword.toCharArray()
                                        backupPassword = ""
                                        viewModel.restore(chars)
                                    },
                                    enabled = backupPassword.length >= 10,
                                ) { Text("从电脑恢复") }
                            }
                        } else {
                            OutlinedTextField(
                                value = serverUrl,
                                onValueChange = { serverUrl = it },
                                label = { Text("Tailscale 服务地址") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = code,
                                onValueChange = { code = it.filter(Char::isDigit).take(8) },
                                label = { Text("一次性配对码") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = { viewModel.pair(serverUrl, code) },
                                enabled = serverUrl.startsWith("https://") && code.length in 6..8,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Link, contentDescription = null)
                                Text("完成配对", Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
            }

            // 6. Version & Medical Boundary
            Text(
                "版本 ${BuildConfig.VERSION_NAME} · 离线优先的个人生活承诺与健康决策支持工具",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "不提供疾病诊断、处方或药物剂量调整。紧急情况请立即联系当地急救服务。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showPlaintextExportConfirm) {
        AlertDialog(
            onDismissRequest = { showPlaintextExportConfirm = false },
            title = { Text("确认导出明文 JSON？") },
            text = {
                Text("明文 JSON 未经加密，包含个人画像、健康记录、用药与完成账本。日常换机与备份强烈建议优先使用上方的 .lhpenc 加密备份。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPlaintextExportConfirm = false
                        viewModel.prepareExport()
                    },
                ) { Text("确认导出明文") }
            },
            dismissButton = {
                TextButton(onClick = { showPlaintextExportConfirm = false }) { Text("取消") }
            },
        )
    }
}

private fun parseJsonListToCsv(json: String?): String {
    if (json.isNullOrBlank()) return ""
    return runCatching {
        val list: List<String> = Gson().fromJson(json, object : TypeToken<List<String>>() {}.type)
        list.joinToString(", ")
    }.getOrDefault("")
}
