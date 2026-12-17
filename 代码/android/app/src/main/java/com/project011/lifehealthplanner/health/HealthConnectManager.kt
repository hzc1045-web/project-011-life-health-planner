package com.project011.lifehealthplanner.health

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.data.local.HealthRecordV2Entity
import com.project011.lifehealthplanner.domain.health.HealthGranularity
import com.project011.lifehealthplanner.domain.health.HealthMeasurementContext
import com.project011.lifehealthplanner.domain.health.HealthMetricKind
import com.project011.lifehealthplanner.domain.health.HealthVerificationState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

data class HealthSyncV2Result(
    val legacyResult: HealthSyncResult,
    val v2Records: List<HealthRecordV2Entity>,
) {
    fun userMessage(): String = legacyResult.userMessage()
}

class HealthConnectManager(private val context: Context) {
    val permissions: Set<String> = HealthDataType.entries.mapTo(linkedSetOf()) { it.permission }
    private val onDeviceStepCounter by lazy { OnDeviceStepCounter(context) }

    fun sdkStatus(): Int = runCatching {
        HealthConnectClient.getSdkStatus(context, PROVIDER_PACKAGE)
    }.getOrDefault(HealthConnectClient.SDK_UNAVAILABLE)

    fun permissionContract() = PermissionController.createRequestPermissionResultContract()

    suspend fun grantedPermissionCount(): Int {
        if (sdkStatus() != HealthConnectClient.SDK_AVAILABLE) return 0
        val granted = client().permissionController.getGrantedPermissions()
        return permissions.count(granted::contains)
    }

    /** Whether the phone exposes a hardware TYPE_STEP_COUNTER sensor. */
    fun onDeviceStepCountingAvailable(): Boolean = onDeviceStepCounter.isAvailable

    /** ACTIVITY_RECOGNITION is a runtime permission on Android 10 and newer. */
    fun onDeviceStepPermissionGranted(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACTIVITY_RECOGNITION,
        ) == PackageManager.PERMISSION_GRANTED

    /** Reads Android's public read-only `Settings.Global.BOOT_COUNT` (API 24+, zero special permissions). */
    fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
    }.getOrDefault(0)

    /** Reads one foreground sample from the phone sensor, independent of Health Connect. */
    suspend fun readOnDeviceSteps(): OnDeviceStepSnapshot {
        check(onDeviceStepPermissionGranted()) {
            "需要授予“身体活动”权限后才能读取本机步数"
        }
        return onDeviceStepCounter.readOnce()
    }

    fun openManagement() {
        check(sdkStatus() == HealthConnectClient.SDK_AVAILABLE) { "Health Connect 当前不可用" }
        val intent = HealthConnectClient.getHealthConnectManageDataIntent(context, PROVIDER_PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .getOrElse { error("无法打开 Health Connect 管理页，请在系统设置中搜索 Health Connect") }
    }

    suspend fun readRecent(days: Long = 30): HealthSyncResult = readRecentV2(days).legacyResult

    /**
     * Reads recent Health Connect data using official `aggregateGroupByPeriod()` for cumulative
     * metrics (`steps`, `distance`, `active_calories`) to eliminate cross-source double counting,
     * while emitting normalized [HealthRecordV2Entity] entries with explicit `logicalDate`,
     * `observedStartAt`/`observedEndAt`, and `granularity`.
     */
    suspend fun readRecentV2(days: Long = 30): HealthSyncV2Result {
        check(sdkStatus() == HealthConnectClient.SDK_AVAILABLE) { "此设备当前无法使用 Health Connect" }
        val healthClient = client()
        val grantedPermissions = healthClient.permissionController.getGrantedPermissions()
        val grantedTypes = HealthDataType.entries
            .filterTo(linkedSetOf()) { it.permission in grantedPermissions }
        val zoneId = ZoneId.systemDefault()
        val now = Instant.now()
        val today = now.atZone(zoneId).toLocalDate()
        val startLocal = today.minusDays((days - 1).coerceAtLeast(0L)).atStartOfDay()
        val endLocal = now.atZone(zoneId).toLocalDateTime()
        val instantFilter = TimeRangeFilter.between(now.minus(days, ChronoUnit.DAYS), now)
        val localFilter = TimeRangeFilter.between(startLocal, endLocal)

        val v2Collector = mutableListOf<HealthRecordV2Entity>()
        val legacyResult = collectGrantedHealthData(
            requestedTypes = HealthDataType.entries,
            grantedTypes = grantedTypes,
            label = HealthDataType::label,
        ) { type ->
            val (legacy, v2) = readTypeV2(
                healthClient = healthClient,
                type = type,
                instantFilter = instantFilter,
                localFilter = localFilter,
                zoneId = zoneId,
                recordedAtMs = now.toEpochMilli(),
            )
            v2Collector += v2
            legacy
        }
        return HealthSyncV2Result(legacyResult = legacyResult, v2Records = v2Collector)
    }

    private fun client(): HealthConnectClient = HealthConnectClient.getOrCreate(context)

    private suspend fun readTypeV2(
        healthClient: HealthConnectClient,
        type: HealthDataType,
        instantFilter: TimeRangeFilter,
        localFilter: TimeRangeFilter,
        zoneId: ZoneId,
        recordedAtMs: Long,
    ): Pair<List<HealthRecordEntity>, List<HealthRecordV2Entity>> = when (type) {
        HealthDataType.STEPS -> {
            val buckets = healthClient.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = localFilter,
                    timeRangeSlicer = Period.ofDays(1),
                ),
            )
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            buckets.forEach { bucket ->
                val count = bucket.result[StepsRecord.COUNT_TOTAL] ?: return@forEach
                if (count <= 0L) return@forEach
                val logicalDate = bucket.startTime.toLocalDate().toString()
                val startMs = bucket.startTime.atZone(zoneId).toInstant().toEpochMilli()
                val endMs = bucket.endTime.atZone(zoneId).toInstant().toEpochMilli()
                val id = HealthRecordIdentity.create(
                    kind = HealthMetricKind.STEPS,
                    externalId = "agg:$logicalDate",
                    source = AGGREGATE_SOURCE,
                    time = Instant.ofEpochMilli(endMs),
                )
                legacy += HealthRecordEntity(
                    id = id,
                    kind = HealthMetricKind.STEPS,
                    value = count.toDouble(),
                    unit = "步",
                    observedAt = endMs,
                    source = AGGREGATE_SOURCE,
                )
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.STEPS,
                    rawValue = count.toDouble(),
                    rawUnit = "步",
                    canonicalValue = count.toDouble(),
                    canonicalUnit = "步",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.INTERVAL,
                    logicalDate = logicalDate,
                    observedStartAt = startMs,
                    observedEndAt = endMs,
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = AGGREGATE_SOURCE,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }

        HealthDataType.DISTANCE -> {
            val buckets = healthClient.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(DistanceRecord.DISTANCE_TOTAL),
                    timeRangeFilter = localFilter,
                    timeRangeSlicer = Period.ofDays(1),
                ),
            )
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            buckets.forEach { bucket ->
                val km = bucket.result[DistanceRecord.DISTANCE_TOTAL]?.inKilometers ?: return@forEach
                if (!km.isFinite() || km <= 0.0) return@forEach
                val logicalDate = bucket.startTime.toLocalDate().toString()
                val startMs = bucket.startTime.atZone(zoneId).toInstant().toEpochMilli()
                val endMs = bucket.endTime.atZone(zoneId).toInstant().toEpochMilli()
                val id = HealthRecordIdentity.create(
                    kind = HealthMetricKind.DISTANCE,
                    externalId = "agg:$logicalDate",
                    source = AGGREGATE_SOURCE,
                    time = Instant.ofEpochMilli(endMs),
                )
                legacy += HealthRecordEntity(id, HealthMetricKind.DISTANCE, km, "km", endMs, AGGREGATE_SOURCE)
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.DISTANCE,
                    rawValue = km,
                    rawUnit = "km",
                    canonicalValue = km,
                    canonicalUnit = "km",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.INTERVAL,
                    logicalDate = logicalDate,
                    observedStartAt = startMs,
                    observedEndAt = endMs,
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = AGGREGATE_SOURCE,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }

        HealthDataType.ACTIVE_CALORIES -> {
            val buckets = healthClient.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                    timeRangeFilter = localFilter,
                    timeRangeSlicer = Period.ofDays(1),
                ),
            )
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            buckets.forEach { bucket ->
                val kcal = bucket.result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
                    ?: return@forEach
                if (!kcal.isFinite() || kcal <= 0.0) return@forEach
                val logicalDate = bucket.startTime.toLocalDate().toString()
                val startMs = bucket.startTime.atZone(zoneId).toInstant().toEpochMilli()
                val endMs = bucket.endTime.atZone(zoneId).toInstant().toEpochMilli()
                val id = HealthRecordIdentity.create(
                    kind = HealthMetricKind.ACTIVE_CALORIES,
                    externalId = "agg:$logicalDate",
                    source = AGGREGATE_SOURCE,
                    time = Instant.ofEpochMilli(endMs),
                )
                legacy += HealthRecordEntity(id, HealthMetricKind.ACTIVE_CALORIES, kcal, "kcal", endMs, AGGREGATE_SOURCE)
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.ACTIVE_CALORIES,
                    rawValue = kcal,
                    rawUnit = "kcal",
                    canonicalValue = kcal,
                    canonicalUnit = "kcal",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.INTERVAL,
                    logicalDate = logicalDate,
                    observedStartAt = startMs,
                    observedEndAt = endMs,
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = AGGREGATE_SOURCE,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }

        HealthDataType.SLEEP -> {
            val sessions = readAll(healthClient, SleepSessionRecord::class, instantFilter)
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            sessions.forEach { session ->
                val hours = Duration.between(session.startTime, session.endTime).toMinutes() / 60.0
                if (hours <= 0.0) return@forEach
                val origin = session.metadata.dataOrigin.packageName
                val source = "health_connect:$origin"
                val id = HealthRecordIdentity.create(HealthMetricKind.SLEEP, session.metadata.id, origin, session.endTime)
                // Sleep defaults to wake-up logical date (Section 10.3)
                val wakeDate: LocalDate = session.endTime.atZone(zoneId).toLocalDate()
                legacy += HealthRecordEntity(id, HealthMetricKind.SLEEP, hours, "小时", session.endTime.toEpochMilli(), source)
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.SLEEP,
                    rawValue = hours,
                    rawUnit = "h",
                    canonicalValue = hours,
                    canonicalUnit = "h",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.INTERVAL,
                    logicalDate = wakeDate.toString(),
                    observedStartAt = session.startTime.toEpochMilli(),
                    observedEndAt = session.endTime.toEpochMilli(),
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = source,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }

        HealthDataType.HEART_RATE -> {
            val entries = readAll(healthClient, HeartRateRecord::class, instantFilter)
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            entries.forEach { entry ->
                val sample = entry.samples.lastOrNull() ?: return@forEach
                val origin = entry.metadata.dataOrigin.packageName
                val source = "health_connect:$origin"
                val id = HealthRecordIdentity.create(HealthMetricKind.HEART_RATE, entry.metadata.id, origin, sample.time)
                val bpm = sample.beatsPerMinute.toDouble()
                val timeMs = sample.time.toEpochMilli()
                legacy += HealthRecordEntity(id, HealthMetricKind.HEART_RATE, bpm, "bpm", timeMs, source)
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.HEART_RATE,
                    rawValue = bpm,
                    rawUnit = "bpm",
                    canonicalValue = bpm,
                    canonicalUnit = "bpm",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.INSTANT,
                    logicalDate = sample.time.atZone(zoneId).toLocalDate().toString(),
                    observedStartAt = timeMs,
                    observedEndAt = timeMs,
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = source,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }

        HealthDataType.RESTING_HEART_RATE -> {
            val entries = readAll(healthClient, RestingHeartRateRecord::class, instantFilter)
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            entries.forEach { entry ->
                val origin = entry.metadata.dataOrigin.packageName
                val source = "health_connect:$origin"
                val id = HealthRecordIdentity.create(HealthMetricKind.RESTING_HEART_RATE, entry.metadata.id, origin, entry.time)
                val bpm = entry.beatsPerMinute.toDouble()
                val timeMs = entry.time.toEpochMilli()
                legacy += HealthRecordEntity(id, HealthMetricKind.RESTING_HEART_RATE, bpm, "bpm", timeMs, source)
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.RESTING_HEART_RATE,
                    rawValue = bpm,
                    rawUnit = "bpm",
                    canonicalValue = bpm,
                    canonicalUnit = "bpm",
                    measurementContext = HealthMeasurementContext.RESTING,
                    granularity = HealthGranularity.INSTANT,
                    logicalDate = entry.time.atZone(zoneId).toLocalDate().toString(),
                    observedStartAt = timeMs,
                    observedEndAt = timeMs,
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = source,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }

        HealthDataType.WEIGHT -> {
            val entries = readAll(healthClient, WeightRecord::class, instantFilter)
            val legacy = mutableListOf<HealthRecordEntity>()
            val v2 = mutableListOf<HealthRecordV2Entity>()
            entries.forEach { entry ->
                val origin = entry.metadata.dataOrigin.packageName
                val source = "health_connect:$origin"
                val id = HealthRecordIdentity.create(HealthMetricKind.WEIGHT, entry.metadata.id, origin, entry.time)
                val kg = entry.weight.inKilograms
                val timeMs = entry.time.toEpochMilli()
                legacy += HealthRecordEntity(id, HealthMetricKind.WEIGHT, kg, "kg", timeMs, source)
                v2 += HealthRecordV2Entity(
                    id = id,
                    kind = HealthMetricKind.WEIGHT,
                    rawValue = kg,
                    rawUnit = "kg",
                    canonicalValue = kg,
                    canonicalUnit = "kg",
                    measurementContext = HealthMeasurementContext.UNSPECIFIED,
                    granularity = HealthGranularity.INSTANT,
                    logicalDate = entry.time.atZone(zoneId).toLocalDate().toString(),
                    observedStartAt = timeMs,
                    observedEndAt = timeMs,
                    recordedAt = recordedAtMs,
                    timezone = zoneId.id,
                    source = source,
                    verificationState = HealthVerificationState.CONFIRMED,
                )
            }
            legacy to v2
        }
    }

    private suspend fun <T : Record> readAll(
        healthClient: HealthConnectClient,
        recordType: KClass<T>,
        filter: TimeRangeFilter,
    ): List<T> = buildList {
        var pageToken: String? = null
        val seenPageTokens = mutableSetOf<String>()
        var pageCount = 0
        do {
            pageCount += 1
            check(pageCount <= MAX_PAGE_COUNT) { "Health Connect 分页数量异常" }
            pageToken?.let { token ->
                check(seenPageTokens.add(token)) { "Health Connect 返回了重复分页令牌" }
            }
            val response = healthClient.readRecords(
                ReadRecordsRequest(recordType, filter, pageToken = pageToken),
            )
            addAll(response.records)
            pageToken = response.pageToken
        } while (hasNextPage(pageToken))
    }

    companion object {
        const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
        const val AGGREGATE_SOURCE = "health_connect:aggregate"
        private const val MAX_PAGE_COUNT = 1_000
    }
}

fun hasNextPage(pageToken: String?): Boolean = !pageToken.isNullOrBlank()

private enum class HealthDataType(val label: String, val permission: String) {
    STEPS("步数", HealthPermission.getReadPermission(StepsRecord::class)),
    DISTANCE("距离", HealthPermission.getReadPermission(DistanceRecord::class)),
    ACTIVE_CALORIES("活动热量", HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)),
    SLEEP("睡眠", HealthPermission.getReadPermission(SleepSessionRecord::class)),
    HEART_RATE("心率", HealthPermission.getReadPermission(HeartRateRecord::class)),
    RESTING_HEART_RATE("静息心率", HealthPermission.getReadPermission(RestingHeartRateRecord::class)),
    WEIGHT("体重", HealthPermission.getReadPermission(WeightRecord::class)),
}
