package com.project011.lifehealthplanner.backup

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.project011.lifehealthplanner.backup.BackupPayloadV2
import com.project011.lifehealthplanner.backup.LhpEncFileEnvelope
import com.project011.lifehealthplanner.data.BackupPayload
import com.project011.lifehealthplanner.data.BackupV1Compatibility
import com.project011.lifehealthplanner.data.local.ActionReceiptEntity
import com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity
import com.project011.lifehealthplanner.data.local.AiConsentReceiptEntity
import com.project011.lifehealthplanner.data.local.BackupManifestEntity
import com.project011.lifehealthplanner.data.local.CalendarLinkEntity
import com.project011.lifehealthplanner.data.local.CalibrationStatEntity
import com.project011.lifehealthplanner.data.local.CheckInEntity
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.data.local.CompletionLedgerEntity
import com.project011.lifehealthplanner.data.local.ConstraintEntity
import com.project011.lifehealthplanner.data.local.DailyReviewEntity
import com.project011.lifehealthplanner.data.local.HealthRecordEntity
import com.project011.lifehealthplanner.data.local.HealthRecordV2Entity
import com.project011.lifehealthplanner.data.local.LifeGoalEntity
import com.project011.lifehealthplanner.data.local.MedicationEntity
import com.project011.lifehealthplanner.data.local.PlanEntity
import com.project011.lifehealthplanner.data.local.PlanItemEntity
import com.project011.lifehealthplanner.data.local.RiskAlertEntity
import com.project011.lifehealthplanner.data.local.RoutineBusyTemplateEntity
import com.project011.lifehealthplanner.data.local.StepAnchorEntity
import com.project011.lifehealthplanner.data.local.SyncOutboxEntity
import com.project011.lifehealthplanner.data.local.UserProfileEntity
import java.io.DataInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPayloadSerializationTest {
    private val gson = Gson()

    @Test
    fun fullBackupPayloadRoundTripsThroughGsonAndBackupCrypto() {
        val payload = samplePayload()
        val json = gson.toJson(payload)

        val encryptPassword = "backup-payload-pass!".toCharArray()
        val envelope = BackupCrypto.encrypt(json, encryptPassword)
        assertTrue(encryptPassword.all { it == '\u0000' })

        val decryptPassword = "backup-payload-pass!".toCharArray()
        val decryptedJson = BackupCrypto.decrypt(envelope, decryptPassword)
        assertTrue(decryptPassword.all { it == '\u0000' })

        assertEquals(json, decryptedJson)
        val restored = gson.fromJson(decryptedJson, BackupPayload::class.java)
        assertEquals(payload, restored)
    }

    @Test
    fun serializedJsonPreservesExpectedTopLevelAndEntityFieldNames() {
        val root = JsonParser.parseString(gson.toJson(samplePayload())).asJsonObject

        val expectedTopLevelKeys = listOf(
            "version",
            "exportedAt",
            "profile",
            "healthRecords",
            "medications",
            "goals",
            "constraints",
            "plans",
            "planItems",
            "checkIns",
            "riskAlerts",
            "calendarLinks",
            "consentReceipts",
            "backupManifests",
        )
        expectedTopLevelKeys.forEach { key ->
            assertTrue("Missing top-level JSON field '$key'", root.has(key))
        }

        val profileObj = root.getAsJsonObject("profile")
        listOf(
            "id",
            "displayName",
            "birthDate",
            "ageBand",
            "heightCm",
            "weightKg",
            "region",
            "emergencyNumber",
            "conditionsJson",
            "allergiesJson",
            "preferencesJson",
            "workSchedule",
            "sleepHours",
            "weeklyBudget",
            "timezone",
            "appLockEnabled",
            "onboardingComplete",
            "updatedAt",
        ).forEach { key ->
            assertTrue("Missing profile JSON field '$key'", profileObj.has(key))
        }

        val expectedEntityKeys = mapOf(
            "healthRecords" to listOf("id", "kind", "value", "unit", "observedAt", "source"),
            "medications" to listOf("id", "name", "activeIngredient", "dose", "schedule", "contraindications", "createdAt"),
            "goals" to listOf("id", "domain", "title", "target", "priority", "targetDate", "status", "createdAt"),
            "constraints" to listOf("id", "kind", "details", "isHard", "createdAt"),
            "plans" to listOf("id", "title", "periodStart", "periodEnd", "status", "riskLevel", "riskMessage", "summary", "rationaleJson", "reviewQuestionsJson", "createdAt"),
            "planItems" to listOf(
                "id",
                "planId",
                "domain",
                "title",
                "description",
                "startAt",
                "endAt",
                "priority",
                "energy",
                "estimatedCost",
                "goalIdsJson",
                "reminderMinutesJson",
                "safetyTagsJson",
                "status",
                "commitmentId",
                "estimatedMinutes",
                "intensityLevel",
                "splittable",
                "minChunkMinutes",
                "setupCommuteMinutes",
                "recoveryMinutes",
                "isLocked",
                "postponeCount",
                "dependsOnJson",
                "version",
                "updatedAt",
            ),
            "checkIns" to listOf("id", "planItemId", "status", "difficulty", "energy", "note", "createdAt"),
            "riskAlerts" to listOf("id", "level", "message", "source", "createdAt", "resolvedAt"),
            "calendarLinks" to listOf("planItemId", "eventId", "calendarId"),
            "consentReceipts" to listOf("id", "endpoint", "fieldSummaryJson", "createdAt"),
            "backupManifests" to listOf("id", "createdAt", "sha256", "serverReceiptId", "status"),
        )
        expectedEntityKeys.forEach { (arrayKey, fields) ->
            val firstElement = root.getAsJsonArray(arrayKey).get(0).asJsonObject
            fields.forEach { field ->
                assertTrue("Missing field '$field' in '$arrayKey'", firstElement.has(field))
            }
        }
    }

    @Test
    fun backupPayloadAndAllTwentyTwoEntitiesHaveKeepAnnotation() {
        val protectedClasses = listOf(
            BackupPayload::class.java,
            BackupPayloadV2::class.java,
            LhpEncFileEnvelope::class.java,
            UserProfileEntity::class.java,
            HealthRecordEntity::class.java,
            MedicationEntity::class.java,
            LifeGoalEntity::class.java,
            ConstraintEntity::class.java,
            PlanEntity::class.java,
            PlanItemEntity::class.java,
            CheckInEntity::class.java,
            RiskAlertEntity::class.java,
            CalendarLinkEntity::class.java,
            AiConsentReceiptEntity::class.java,
            BackupManifestEntity::class.java,
            CommitmentEntity::class.java,
            CompletionLedgerEntity::class.java,
            RoutineBusyTemplateEntity::class.java,
            AdHocBusyBlockEntity::class.java,
            ActionReceiptEntity::class.java,
            SyncOutboxEntity::class.java,
            HealthRecordV2Entity::class.java,
            DailyReviewEntity::class.java,
            CalibrationStatEntity::class.java,
            StepAnchorEntity::class.java,
        )
        assertEquals(25, protectedClasses.size)

        protectedClasses.forEach { clazz ->
            assertTrue(
                "Expected @androidx.annotation.Keep on ${clazz.name}",
                hasClassAnnotation(clazz, Keep::class.java),
            )
        }
    }

    @Test
    fun legacyV1BackupJsonWithoutV2PlanItemColumnsRestoresLosslesslyThroughCompatibilityLayer() {
        val ts = 1_760_000_000_000L
        val planCreatedAt = ts - 3_600_000L
        val v1Json = """
            {
              "version": 1,
              "exportedAt": $ts,
              "profile": {
                "id": 1,
                "displayName": "旧版用户",
                "birthDate": "1995-06-15",
                "ageBand": "30-39",
                "heightCm": 172.5,
                "weightKg": 66.2,
                "region": "CN-BJ",
                "emergencyNumber": "120",
                "conditionsJson": "[]",
                "allergiesJson": "[]",
                "preferencesJson": "[]",
                "workSchedule": "09:30-18:30",
                "sleepHours": 7.5,
                "weeklyBudget": 500.0,
                "timezone": "Asia/Shanghai",
                "appLockEnabled": true,
                "onboardingComplete": true,
                "updatedAt": $ts
              },
              "healthRecords": [
                {
                  "id": "hr-v1",
                  "kind": "sleep",
                  "value": 7.5,
                  "unit": "h",
                  "observedAt": $ts,
                  "source": "manual"
                }
              ],
              "medications": [],
              "goals": [
                {
                  "id": "goal-v1",
                  "domain": "health",
                  "title": "保持规律步行",
                  "target": "每周3次",
                  "priority": 5,
                  "targetDate": ${ts + 2_592_000_000L},
                  "status": "active",
                  "createdAt": $planCreatedAt
                }
              ],
              "constraints": [],
              "plans": [
                {
                  "id": "plan-v1",
                  "title": "旧版周计划",
                  "periodStart": $ts,
                  "periodEnd": ${ts + 604_800_000L},
                  "status": "confirmed",
                  "riskLevel": "normal",
                  "riskMessage": "",
                  "summary": "旧版摘要",
                  "rationaleJson": "[]",
                  "reviewQuestionsJson": "[]",
                  "createdAt": $planCreatedAt
                }
              ],
              "planItems": [
                {
                  "id": "item-v1-45m",
                  "planId": "plan-v1",
                  "domain": "health",
                  "title": "晚饭后快走",
                  "description": "不含任何 v2 字段",
                  "startAt": $ts,
                  "endAt": ${ts + 45 * 60_000L},
                  "priority": 4,
                  "energy": "medium",
                  "estimatedCost": 0.0,
                  "goalIdsJson": "[\"goal-v1\"]",
                  "reminderMinutesJson": "[15]",
                  "safetyTagsJson": "[]",
                  "status": "planned"
                },
                {
                  "id": "item-v1-short",
                  "planId": "plan-v1",
                  "domain": "life",
                  "title": "短拉伸",
                  "description": "",
                  "startAt": ${ts + 3_600_000L},
                  "endAt": ${ts + 3_600_000L + 10 * 60_000L},
                  "priority": 3,
                  "energy": "low",
                  "estimatedCost": 0.0,
                  "goalIdsJson": "[]",
                  "reminderMinutesJson": "[]",
                  "safetyTagsJson": "[]",
                  "status": "planned"
                }
              ],
              "checkIns": [],
              "riskAlerts": [],
              "calendarLinks": [],
              "consentReceipts": [],
              "backupManifests": []
            }
        """.trimIndent()

        val encryptPassword = "v1-compat-password!".toCharArray()
        val envelope = BackupCrypto.encrypt(v1Json, encryptPassword)
        val decryptPassword = "v1-compat-password!".toCharArray()
        val decryptedJson = BackupCrypto.decrypt(envelope, decryptPassword)

        val rawPayload = gson.fromJson(decryptedJson, BackupPayload::class.java)
        val normalized = BackupV1Compatibility.normalizeBackupPayloadV1(rawPayload)

        assertEquals(1, normalized.version)
        assertEquals("旧版用户", normalized.profile?.displayName)
        assertEquals(1, normalized.healthRecords.size)
        assertEquals(1, normalized.goals.size)
        assertEquals(1, normalized.plans.size)
        assertEquals(2, normalized.planItems.size)

        val first = normalized.planItems[0]
        assertEquals("item-v1-45m", first.id)
        assertEquals("plan-v1", first.planId)
        assertEquals("晚饭后快走", first.title)
        assertNull(first.commitmentId)
        assertEquals(45, first.estimatedMinutes)
        assertEquals("light", first.intensityLevel)
        assertFalse(first.splittable)
        assertEquals(25, first.minChunkMinutes)
        assertEquals(0, first.setupCommuteMinutes)
        assertEquals(0, first.recoveryMinutes)
        assertFalse(first.isLocked)
        assertEquals(0, first.postponeCount)
        assertEquals("[]", first.dependsOnJson)
        assertEquals(1, first.version)
        assertEquals(planCreatedAt, first.updatedAt)

        // Ensure Kotlin copy() and re-serialization work with zero NPEs after normalization.
        val copied = first.copy(status = "completed")
        assertEquals("completed", copied.status)
        assertEquals("light", copied.intensityLevel)
        assertEquals("[]", copied.dependsOnJson)

        val second = normalized.planItems[1]
        assertEquals("item-v1-short", second.id)
        assertEquals(15, second.estimatedMinutes)
        assertEquals(1, second.version)
        assertEquals(planCreatedAt, second.updatedAt)
    }

    @Test
    fun proguardRulesContainBackupAndGsonProtectionRules() {
        val proguardFile = locateProguardRules()
        val rules = proguardFile.readLines().map(String::trim)

        val requiredRules = listOf(
            "-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*",
            "-keep class net.zetetic.database.sqlcipher.** { *; }",
            "-dontwarn org.bouncycastle.**",
            "-keep @androidx.annotation.Keep class * { *; }",
            "-keepclassmembers @androidx.annotation.Keep class * { *; }",
            "-keep class com.project011.lifehealthplanner.data.BackupPayload { *; }",
            "-keep class com.project011.lifehealthplanner.data.local.**Entity { *; }",
            "-keep class com.project011.lifehealthplanner.data.remote.** { *; }",
            "-keep class * extends com.google.gson.reflect.TypeToken",
            "-keepclasseswithmembers class * { @com.google.gson.annotations.SerializedName <fields>; }",
        )
        requiredRules.forEach { rule ->
            assertTrue(
                "Missing required ProGuard/R8 rule in ${proguardFile.path}: $rule",
                rule in rules,
            )
        }
    }

    private fun samplePayload(): BackupPayload {
        val ts = 1_760_000_000_000L
        return BackupPayload(
            version = 1,
            exportedAt = ts,
            profile = UserProfileEntity(
                id = 1,
                displayName = "测试用户",
                birthDate = "1995-06-15",
                ageBand = "30-39",
                heightCm = 172.5,
                weightKg = 66.2,
                region = "CN-BJ",
                emergencyNumber = "120",
                conditionsJson = "[\"轻度失眠\"]",
                allergiesJson = "[\"青霉素\"]",
                preferencesJson = "[\"晨间步行\"]",
                workSchedule = "09:30-18:30",
                sleepHours = 7.5,
                weeklyBudget = 500.0,
                timezone = "Asia/Shanghai",
                appLockEnabled = true,
                onboardingComplete = true,
                updatedAt = ts,
            ),
            healthRecords = listOf(
                HealthRecordEntity(
                    id = "hr-1",
                    kind = "resting_heart_rate",
                    value = 62.0,
                    unit = "bpm",
                    observedAt = ts - 3_600_000L,
                    source = "manual",
                ),
            ),
            medications = listOf(
                MedicationEntity(
                    id = "med-1",
                    name = "维生素D3",
                    activeIngredient = "cholecalciferol",
                    dose = "1000 IU",
                    schedule = "每日早餐后",
                    contraindications = "高钙血症慎用",
                    createdAt = ts - 86_400_000L,
                ),
            ),
            goals = listOf(
                LifeGoalEntity(
                    id = "goal-1",
                    domain = "health",
                    title = "保持规律有氧运动",
                    target = "每周 3 次 30 分钟快走",
                    priority = 5,
                    targetDate = ts + 2_592_000_000L,
                    status = "active",
                    createdAt = ts - 172_800_000L,
                ),
            ),
            constraints = listOf(
                ConstraintEntity(
                    id = "con-1",
                    kind = "schedule",
                    details = "工作日 22:30 后不安排高强度运动",
                    isHard = true,
                    createdAt = ts - 172_800_000L,
                ),
            ),
            plans = listOf(
                PlanEntity(
                    id = "plan-1",
                    title = "第 42 周健康生活计划",
                    periodStart = ts,
                    periodEnd = ts + 604_800_000L,
                    status = "confirmed",
                    riskLevel = "normal",
                    riskMessage = "",
                    summary = "均衡作息与轻有氧",
                    rationaleJson = "[\"优先保证睡眠\"]",
                    reviewQuestionsJson = "[\"本周精力如何？\"]",
                    createdAt = ts,
                ),
            ),
            planItems = listOf(
                PlanItemEntity(
                    id = "item-1",
                    planId = "plan-1",
                    domain = "health",
                    title = "晚饭后快走",
                    description = "保持心率在中等强度区间",
                    startAt = ts + 7_200_000L,
                    endAt = ts + 9_000_000L,
                    priority = 4,
                    energy = "medium",
                    estimatedCost = 0.0,
                    goalIdsJson = "[\"goal-1\"]",
                    reminderMinutesJson = "[15,5]",
                    safetyTagsJson = "[\"low_impact\"]",
                    status = "planned",
                    commitmentId = "comm-1",
                    estimatedMinutes = 30,
                    intensityLevel = "moderate",
                    splittable = false,
                    minChunkMinutes = 25,
                    setupCommuteMinutes = 5,
                    recoveryMinutes = 10,
                    isLocked = false,
                    postponeCount = 0,
                    dependsOnJson = "[]",
                    version = 1,
                    updatedAt = ts,
                ),
            ),
            checkIns = listOf(
                CheckInEntity(
                    id = "ci-1",
                    planItemId = "item-1",
                    status = "completed",
                    difficulty = 2,
                    energy = 4,
                    note = "状态不错",
                    createdAt = ts + 9_300_000L,
                ),
            ),
            riskAlerts = listOf(
                RiskAlertEntity(
                    id = "alert-1",
                    level = "caution",
                    message = "近期睡眠偏少",
                    source = "risk_detector",
                    createdAt = ts - 7_200_000L,
                    resolvedAt = ts - 1_800_000L,
                ),
            ),
            calendarLinks = listOf(
                CalendarLinkEntity(
                    planItemId = "item-1",
                    eventId = 1001L,
                    calendarId = 42L,
                ),
            ),
            consentReceipts = listOf(
                AiConsentReceiptEntity(
                    id = "consent-1",
                    endpoint = "/v1/plan",
                    fieldSummaryJson = "[\"年龄段\",\"目标\"]",
                    createdAt = ts - 600_000L,
                ),
            ),
            backupManifests = listOf(
                BackupManifestEntity(
                    id = "manifest-1",
                    createdAt = ts,
                    sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                    serverReceiptId = "bkp-001",
                    status = "uploaded",
                ),
            ),
        )
    }

    private fun hasClassAnnotation(
        clazz: Class<*>,
        annotationClass: Class<out Annotation>,
    ): Boolean {
        if (clazz.isAnnotationPresent(annotationClass)) return true
        val expectedDescriptor = "L${annotationClass.name.replace('.', '/')};"
        return readClassAnnotationDescriptors(clazz).contains(expectedDescriptor)
    }

    private fun readClassAnnotationDescriptors(clazz: Class<*>): Set<String> {
        val resourcePath = "${clazz.name.replace('.', '/')}.class"
        val stream = requireNotNull(clazz.classLoader?.getResourceAsStream(resourcePath)) {
            "Unable to load class bytecode for ${clazz.name} ($resourcePath)"
        }
        return stream.use { input ->
            DataInputStream(input).use { data ->
                val magic = data.readInt()
                check(magic == 0xCAFEBABE.toInt()) { "Invalid class file magic for ${clazz.name}" }
                data.readUnsignedShort() // minor_version
                data.readUnsignedShort() // major_version

                val constantPoolCount = data.readUnsignedShort()
                val utf8Pool = arrayOfNulls<String>(constantPoolCount)
                var index = 1
                while (index < constantPoolCount) {
                    when (val tag = data.readUnsignedByte()) {
                        1 -> utf8Pool[index] = data.readUTF()
                        3, 4 -> skipFully(data, 4)
                        5, 6 -> {
                            skipFully(data, 8)
                            index += 1
                        }
                        7, 8, 16, 19, 20 -> skipFully(data, 2)
                        9, 10, 11, 12, 17, 18 -> skipFully(data, 4)
                        15 -> skipFully(data, 3)
                        else -> error("Unsupported constant pool tag $tag in ${clazz.name}")
                    }
                    index += 1
                }

                data.readUnsignedShort() // access_flags
                data.readUnsignedShort() // this_class
                data.readUnsignedShort() // super_class

                val interfacesCount = data.readUnsignedShort()
                skipFully(data, interfacesCount * 2)

                skipMembers(data) // fields
                skipMembers(data) // methods

                val descriptors = mutableSetOf<String>()
                val attributesCount = data.readUnsignedShort()
                repeat(attributesCount) {
                    val attrName = utf8Pool[data.readUnsignedShort()]
                    val attrLength = data.readInt()
                    if (attrName == "RuntimeVisibleAnnotations" || attrName == "RuntimeInvisibleAnnotations") {
                        val numAnnotations = data.readUnsignedShort()
                        repeat(numAnnotations) {
                            val typeIndex = data.readUnsignedShort()
                            utf8Pool[typeIndex]?.let(descriptors::add)
                            skipAnnotationElementValuePairs(data)
                        }
                    } else {
                        skipFully(data, attrLength)
                    }
                }
                descriptors
            }
        }
    }

    private fun skipMembers(data: DataInputStream) {
        val count = data.readUnsignedShort()
        repeat(count) {
            skipFully(data, 6) // access_flags, name_index, descriptor_index
            val attrCount = data.readUnsignedShort()
            repeat(attrCount) {
                data.readUnsignedShort() // attribute_name_index
                val attrLength = data.readInt()
                skipFully(data, attrLength)
            }
        }
    }

    private fun skipAnnotationElementValuePairs(data: DataInputStream) {
        val pairCount = data.readUnsignedShort()
        repeat(pairCount) {
            data.readUnsignedShort() // element_name_index
            skipElementValue(data)
        }
    }

    private fun skipElementValue(data: DataInputStream) {
        when (val tag = Char(data.readUnsignedByte())) {
            'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's', 'c' -> skipFully(data, 2)
            'e' -> skipFully(data, 4)
            '@' -> {
                data.readUnsignedShort() // nested annotation type_index
                skipAnnotationElementValuePairs(data)
            }
            '[' -> {
                val numValues = data.readUnsignedShort()
                repeat(numValues) { skipElementValue(data) }
            }
            else -> error("Unsupported annotation element_value tag '$tag'")
        }
    }

    private fun skipFully(data: DataInputStream, bytes: Int) {
        val buffer = ByteArray(minOf(bytes, 4096))
        var remaining = bytes
        while (remaining > 0) {
            val chunk = minOf(remaining, buffer.size)
            data.readFully(buffer, 0, chunk)
            remaining -= chunk
        }
    }

    private fun locateProguardRules(): File {
        val directCandidates = listOf(
            File("proguard-rules.pro"),
            File("app/proguard-rules.pro"),
            File("代码/android/app/proguard-rules.pro"),
        )
        directCandidates.firstOrNull { it.isFile }?.let { return it }

        var dir: File? = File(".").absoluteFile.normalize()
        while (dir != null) {
            val direct = File(dir, "proguard-rules.pro")
            if (direct.isFile) return direct
            val underApp = File(dir, "app/proguard-rules.pro")
            if (underApp.isFile) return underApp
            val underAndroidApp = File(dir, "代码/android/app/proguard-rules.pro")
            if (underAndroidApp.isFile) return underAndroidApp
            dir = dir.parentFile
        }
        error("Unable to locate proguard-rules.pro from ${File(".").absolutePath}")
    }
}
