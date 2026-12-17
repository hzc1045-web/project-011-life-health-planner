package com.project011.lifehealthplanner.domain.planner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

class RhClpsPlannerTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val wednesday = LocalDate.of(2026, 12, 16) // Wednesday

    private fun hm(hour: Int, minute: Int = 0): Int = hour * 60 + minute

    // =========================================================================
    // T1: 2 windows 60m(AM) + 30m(PM), 2 non-splittable tasks 30m(pref AM) + 60m(ANY)
    // =========================================================================
    @Test
    fun t1_twoWindowsNonSplittableBeatsGreedyAndExplainsSacrificedPreference() {
        val tasks = listOf(
            PlannerTask(
                id = "short_am",
                title = "英语精听",
                domain = "learning",
                priority = 4,
                estimatedMinutes = 30,
                splittable = false,
                preferredSlot = SlotPreference.MORNING,
            ),
            PlannerTask(
                id = "long_any",
                title = "深度系统设计",
                domain = "career",
                priority = 4,
                estimatedMinutes = 60,
                splittable = false,
                preferredSlot = SlotPreference.ANY,
            ),
        )

        // Rigid busy leaves strictly 2 windows: 09:00-10:00 (60m AM) and 14:00-14:30 (30m PM)
        val input = PlanningInput(
            logicalDate = wednesday,
            nowMin = hm(8, 50),
            zoneId = zone,
            horizonDays = 1,
            tasks = tasks,
            adHocBusyWindows = listOf(
                AdHocBusyWindow("b1", wednesday, hm(7, 0), hm(9, 0), "通勤准备"),
                AdHocBusyWindow("b2", wednesday, hm(10, 0), hm(14, 0), "上午会议与午休"),
                AdHocBusyWindow("b3", wednesday, hm(14, 30), hm(23, 0), "下午至晚间事务"),
            ),
            // Exact 90m capacity test (slack floor explicitly verified in dedicated test below)
            minSlackRatio = 0.0,
        )

        val outcome = RhClpsPlanner.planOrReplanToday(input) as PlanningOutcome.Ready
        assertEquals(2, outcome.todayWindows.size)
        assertEquals(60, outcome.todayWindows[0].durationMinutes)
        assertEquals(30, outcome.todayWindows[1].durationMinutes)

        val primary = outcome.primaryOption
        assertEquals(SolveStatus.OPTIMAL_FULL, primary.status)
        assertTrue(primary.unscheduledTaskIds.isEmpty())

        val longBlock = primary.blocks.single { it.taskId == "long_any" }
        val shortBlock = primary.blocks.single { it.taskId == "short_am" }
        assertEquals(SlotPreference.MORNING, SlotPreference.fromMinuteOfDay(longBlock.startMin))
        assertEquals(hm(9, 0), longBlock.startMin)
        assertEquals(hm(10, 0), longBlock.endMin)
        assertEquals(SlotPreference.AFTERNOON, SlotPreference.fromMinuteOfDay(shortBlock.startMin))
        assertEquals(hm(14, 0), shortBlock.startMin)
        assertEquals(hm(14, 30), shortBlock.endMin)

        assertTrue(
            "应显式解释牺牲了短任务的上午时段偏好: ${primary.explanation.sacrificedPreferences}",
            primary.explanation.sacrificedPreferences.any {
                it.contains("英语精听") && it.contains("上午")
            },
        )
    }

    // =========================================================================
    // T2: 3 days left with only 1 x 60m long window (rest 30m), 2 non-splittable 60m commitments
    // =========================================================================
    @Test
    fun t2_multiDayCapacityShapeShortfallDetectedOnDayZeroWithThreeDecisions() {
        val friday = LocalDate.of(2026, 12, 18) // Fri..Sun = 3 days
        val sat = friday.plusDays(1)
        val sun = friday.plusDays(2)

        val tasks = listOf(
            PlannerTask(
                id = "deep1",
                commitmentId = "c_deep1",
                title = "核心架构评审稿",
                domain = "career",
                priority = 5,
                estimatedMinutes = 60,
                splittable = false,
            ),
            PlannerTask(
                id = "deep2",
                commitmentId = "c_deep2",
                title = "长文深度阅读",
                domain = "learning",
                priority = 3,
                estimatedMinutes = 60,
                splittable = false,
            ),
        )
        val commitments = listOf(
            WeekCommitmentDemand("c_deep1", "核心架构评审稿", "career", priority = 5, remainingMinutes = 60, splittable = false),
            WeekCommitmentDemand("c_deep2", "长文深度阅读", "learning", priority = 3, remainingMinutes = 60, splittable = false),
        )

        // Friday has 1 x 60m (09:00-10:00) + 1 x 30m (16:00-16:30);
        // Saturday & Sunday only have 30m short windows (never >= 60m)
        val busyBlocks = listOf(
            // Friday busy leaving [09:00-10:00] (60m) and [16:00-16:30] (30m)
            AdHocBusyWindow("f1", friday, hm(7, 0), hm(9, 0), "早间事务"),
            AdHocBusyWindow("f2", friday, hm(10, 0), hm(16, 0), "工作日会议"),
            AdHocBusyWindow("f3", friday, hm(16, 30), hm(23, 0), "晚间安排"),
            // Saturday busy leaving [10:00-10:30] and [15:00-15:30]
            AdHocBusyWindow("s1", sat, hm(7, 0), hm(10, 0), "周六上午"),
            AdHocBusyWindow("s2", sat, hm(10, 30), hm(15, 0), "周六午间"),
            AdHocBusyWindow("s3", sat, hm(15, 30), hm(23, 0), "周六晚间"),
            // Sunday busy leaving [10:00-10:30] and [15:00-15:30]
            AdHocBusyWindow("u1", sun, hm(7, 0), hm(10, 0), "周日上午"),
            AdHocBusyWindow("u2", sun, hm(10, 30), hm(15, 0), "周中午间"),
            AdHocBusyWindow("u3", sun, hm(15, 30), hm(23, 0), "周日晚间"),
        )

        val outcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = friday,
                nowMin = hm(8, 45),
                zoneId = zone,
                horizonDays = 3,
                tasks = tasks,
                weekCommitments = commitments,
                adHocBusyWindows = busyBlocks,
            ),
        ) as PlanningOutcome.Ready

        assertTrue("当天必须立即检出周级长窗缺口", outcome.weekShortfalls.isNotEmpty())
        val shortfall = outcome.weekShortfalls.first()
        assertEquals(60, shortfall.bucketThresholdMinutes)
        assertEquals(120, shortfall.requiredMinutes)
        assertEquals(60, shortfall.availableMinutes)
        assertEquals(2, shortfall.requiredLongWindows)
        assertEquals(1, shortfall.availableLongWindows)
        assertEquals(3, shortfall.suggestedDecisions.size)
        assertTrue(shortfall.suggestedDecisions.any { it.contains("拆分") })
        assertTrue(shortfall.suggestedDecisions.any { it.contains("缩减") })
        assertTrue(shortfall.suggestedDecisions.any { it.contains("顺延") || it.contains("放弃") })

        val primary = outcome.primaryOption
        assertEquals(SolveStatus.OPTIMAL_PARTIAL, primary.status)
        assertEquals(listOf("deep1"), primary.blocks.map { it.taskId })
        assertEquals(listOf("deep2"), primary.unscheduledTaskIds)
        assertTrue(primary.explanation.shortfallSummaries.isNotEmpty())
    }

    // =========================================================================
    // T3: Sudden afternoon meeting 14:00-16:30 via AdHocBusyWindow;
    //     morning task UNCHANGED, splittable 60m study splits into 13:30-14:00 & 16:30-17:00
    // =========================================================================
    @Test
    fun t3_suddenAfternoonMeetingPreservesMorningZeroMoveAndSplitsStudyTask() {
        val tasks = listOf(
            PlannerTask(
                id = "morning_confirmed",
                title = "上午核心开发",
                domain = "career",
                priority = 5,
                estimatedMinutes = 60,
                splittable = false,
                preferredSlot = SlotPreference.MORNING,
                previousWindowId = "d0_540_600",
                previousStartMin = hm(9, 0),
                wasInPreviousPlan = true,
            ),
            PlannerTask(
                id = "afternoon_study",
                title = "算法深度学习",
                domain = "learning",
                priority = 4,
                estimatedMinutes = 60,
                splittable = true,
                minChunkMinutes = 25,
                maxChunks = 2,
                preferredSlot = SlotPreference.AFTERNOON,
                previousWindowId = "d0_840_900",
                previousStartMin = hm(14, 0),
                wasInPreviousPlan = true,
            ),
        )

        val input = PlanningInput(
            logicalDate = wednesday,
            nowMin = hm(8, 0),
            zoneId = zone,
            horizonDays = 1,
            tasks = tasks,
            routineBusyWindows = listOf(
                // Leave small 20m morning/evening breathing gaps (< minChunk 25m) for 20% slack floor
                RoutineBusyWindow("r1", RoutineBusyWindow.ALL_DAYS_MASK, hm(8, 25), hm(9, 0), "早会通勤"),
                RoutineBusyWindow("r2", RoutineBusyWindow.ALL_DAYS_MASK, hm(10, 0), hm(13, 30), "主业工作与午休"),
                RoutineBusyWindow("r3", RoutineBusyWindow.ALL_DAYS_MASK, hm(17, 0), hm(22, 40), "晚间固定事务"),
            ),
            // Sudden meeting 14:00-16:30 leaves strictly 13:30-14:00 (30m) and 16:30-17:00 (30m) in afternoon
            adHocBusyWindows = listOf(
                AdHocBusyWindow("sudden_meeting", wednesday, hm(14, 0), hm(16, 30), "突发需求评审会"),
            ),
        )

        val outcome = RhClpsPlanner.planOrReplanToday(input) as PlanningOutcome.Ready
        val primary = outcome.primaryOption
        assertEquals(SolveStatus.OPTIMAL_FULL, primary.status)

        val morningBlock = primary.blocks.single { it.taskId == "morning_confirmed" }
        assertEquals(hm(9, 0), morningBlock.startMin)
        assertEquals(hm(10, 0), morningBlock.endMin)

        val studyBlocks = primary.blocks.filter { it.taskId == "afternoon_study" }.sortedBy { it.startMin }
        assertEquals(2, studyBlocks.size)
        assertEquals(hm(13, 30), studyBlocks[0].startMin)
        assertEquals(hm(14, 0), studyBlocks[0].endMin)
        assertEquals(1, studyBlocks[0].chunkIndex)
        assertEquals(2, studyBlocks[0].totalChunks)
        assertEquals(hm(16, 30), studyBlocks[1].startMin)
        assertEquals(hm(17, 0), studyBlocks[1].endMin)
        assertEquals(2, studyBlocks[1].chunkIndex)
        assertEquals(2, studyBlocks[1].totalChunks)

        val morningDiff = primary.diffs.single { it.taskId == "morning_confirmed" }
        val studyDiff = primary.diffs.single { it.taskId == "afternoon_study" }
        assertEquals(ScheduleDiffKind.UNCHANGED, morningDiff.kind)
        assertEquals(ScheduleDiffKind.SPLIT, studyDiff.kind)
        assertTrue(primary.explanation.reservedSlackRatio >= 0.20)
    }

    // =========================================================================
    // WindowExtractor: 6-source fusion + all-day policy + cross-midnight sleep + now+5 + recovery tail
    // =========================================================================
    @Test
    fun windowExtractorFusesAllSixSourcesAndRespectsAllDayAndNowCutoff() {
        val horizon = WindowExtractor.extract(
            logicalDate = wednesday, // DayOfWeek.WEDNESDAY
            nowMin = hm(8, 25),      // cutoff = 08:30
            horizonDays = 2,
            routineBusyWindows = listOf(
                RoutineBusyWindow("work", RoutineBusyWindow.WEEKDAYS_MASK, hm(9, 30), hm(12, 0), "上午工作", enabled = true),
                RoutineBusyWindow("disabled_tpl", RoutineBusyWindow.ALL_DAYS_MASK, hm(12, 0), hm(15, 0), "禁用模板", enabled = false),
                RoutineBusyWindow("sunday_only", RoutineBusyWindow.maskFor(DayOfWeek.SUNDAY), hm(12, 0), hm(20, 0), "仅周日", enabled = true),
            ),
            adHocBusyWindows = listOf(
                AdHocBusyWindow("adhoc1", wednesday, hm(14, 0), hm(15, 30), "临时外勤"),
            ),
            externalCalendarBusy = listOf(
                ExternalCalendarBusy(wednesday, 0, MINUTES_PER_DAY, isAllDay = true, label = "全天节假日横幅"),
                ExternalCalendarBusy(wednesday, hm(18, 0), hm(19, 0), isAllDay = false, label = "外部晚餐"),
            ),
            allDayPolicy = AllDayBlockPolicy.BANNER_NON_BLOCKING,
            sleepWindow = SleepWindow(sleepStartMin = hm(23, 0), wakeEndMin = hm(7, 0)),
            lockedOccupancies = listOf(
                LockedOccupancy(
                    taskId = "locked_hiit",
                    title = "晨间高强度训练",
                    logicalDate = wednesday,
                    startMin = hm(8, 30),
                    endMin = hm(9, 0),
                    domain = "health",
                    recoveryMinutes = 20, // pushes free start to 09:20 -> only 10m left before 09:30
                    intensityLevel = TaskIntensity.VIGOROUS,
                ),
            ),
        )

        // All-day holiday must NOT block 24h under default BANNER_NON_BLOCKING
        assertTrue(horizon.today.isNotEmpty())
        assertEquals(listOf("全天节假日横幅"), horizon.allDayBanners)

        // Verify exact today windows:
        // [09:20-09:30] (10m), [12:00-14:00] (120m), [15:30-18:00] (150m), [19:00-23:00] (240m)
        assertEquals(
            listOf(
                hm(9, 20) to hm(9, 30),
                hm(12, 0) to hm(14, 0),
                hm(15, 30) to hm(18, 0),
                hm(19, 0) to hm(23, 0),
            ),
            horizon.today.map { it.startMin to it.endMin },
        )
        // Waking free baseline before deducting locked task:
        // [08:30-09:30](60) + [12:00-14:00](120) + [15:30-18:00](150) + [19:00-23:00](240) = 570
        assertEquals(570, horizon.todayWakingFreeMinutes)

        // When BLOCK_FULL_DAY is explicitly chosen, today is completely blocked
        val blockedHorizon = WindowExtractor.extract(
            logicalDate = wednesday,
            nowMin = hm(8, 0),
            horizonDays = 1,
            externalCalendarBusy = listOf(
                ExternalCalendarBusy(wednesday, 0, MINUTES_PER_DAY, isAllDay = true, label = "全天出差"),
            ),
            allDayPolicy = AllDayBlockPolicy.BLOCK_FULL_DAY,
        )
        assertTrue(blockedHorizon.today.isEmpty())
        assertEquals(0, blockedHorizon.todayWakingFreeMinutes)
    }

    // =========================================================================
    // Dynamic Transition Buffer: same domain 0m, cross domain 5m, vigorous recovery + commute, asymmetric order
    // =========================================================================
    @Test
    fun dynamicTransitionBufferMatchesExactFormulaAndHandlesAsymmetricOrdering() {
        val study1 = PlannerTask("s1", title = "阅读1", domain = "learning", priority = 3, estimatedMinutes = 30)
        val study2 = PlannerTask("s2", title = "阅读2", domain = "learning", priority = 3, estimatedMinutes = 30)
        val work1 = PlannerTask("w1", title = "写文档", domain = "career", priority = 3, estimatedMinutes = 30)
        val hiit = PlannerTask(
            "hiit",
            title = "间歇跑",
            domain = "health",
            priority = 4,
            estimatedMinutes = 40,
            intensityLevel = TaskIntensity.VIGOROUS,
            recoveryMinutes = 0, // defaults to 20m because VIGOROUS
        )
        val gymWithCommute = PlannerTask(
            "gym",
            title = "力量训练",
            domain = "health",
            priority = 4,
            estimatedMinutes = 40,
            intensityLevel = TaskIntensity.VIGOROUS,
            recoveryMinutes = 30,
            setupCommuteMinutes = 15,
        )

        assertEquals(0, TransitionBufferPolicy.bufferMinutes(study1, study2))
        assertEquals(5, TransitionBufferPolicy.bufferMinutes(study1, work1))
        assertEquals(20, TransitionBufferPolicy.bufferMinutes(hiit, work1))
        assertEquals(35, TransitionBufferPolicy.bufferMinutes(hiit, gymWithCommute)) // max(20, 0) + 15
        assertEquals(30, TransitionBufferPolicy.bufferMinutes(gymWithCommute, work1)) // max(30, 5) + 0

        // Same-domain pair fits tightly in 60m window (0m buffer)
        val single60m = listOf(TimeWindow("w60", wednesday, 0, hm(9, 0), hm(10, 0)))
        val sameDomainSolve = BoundedBnBSolver.solve(
            tasks = listOf(study1, study2),
            todayWindows = single60m,
            loadCap = 60,
        )
        assertEquals(SolveStatus.OPTIMAL_FULL, sameDomainSolve.status)

        // Cross-domain pair needs 65m (5m switch buffer), so only 1 fits in 60m
        val crossDomainSolve = BoundedBnBSolver.solve(
            tasks = listOf(study1, work1),
            todayWindows = single60m,
            loadCap = 60,
        )
        assertEquals(SolveStatus.OPTIMAL_PARTIAL, crossDomainSolve.status)
        assertEquals(1, crossDomainSolve.blocks.size)

        // Asymmetric ordering inside 75m window:
        // hiit(40m, rec=20) -> work1(30m) needs 40+20+30 = 90m (overflows 75m),
        // BUT work1(30m) -> hiit(40m) needs 30+5+40 = 75m (fits!)
        val single75m = listOf(TimeWindow("w75", wednesday, 0, hm(9, 0), hm(10, 15)))
        val asymmetricSolve = BoundedBnBSolver.solve(
            tasks = listOf(hiit, work1),
            todayWindows = single75m,
            loadCap = 120,
        )
        assertEquals(SolveStatus.OPTIMAL_FULL, asymmetricSolve.status)
        val ordered = asymmetricSolve.blocks.sortedBy { it.startMin }
        assertEquals("w1", ordered[0].taskId)
        assertEquals("hiit", ordered[1].taskId)
        assertTrue(ordered[1].startMin >= ordered[0].endMin + 5)
    }

    // =========================================================================
    // Mandatory >=20% slack floor + CAUTION blocks VIGOROUS + URGENT blocks planning + null sleep no penalty
    // =========================================================================
    @Test
    fun mandatorySlackFloorCautionAndUrgentSafetyGatesWorkStrictly() {
        // 1. URGENT immediately returns UrgentBlocked
        val urgentOutcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                tasks = listOf(PlannerTask("t1", title = "办公", domain = "career", priority = 5, estimatedMinutes = 30)),
                safetyGate = PlannerSafetyGate(PlannerRiskLevel.URGENT, "收缩压异常，请尽快就医"),
                localEmergencyNumber = "120",
            ),
        )
        assertTrue(urgentOutcome is PlanningOutcome.UrgentBlocked)
        val blocked = urgentOutcome as PlanningOutcome.UrgentBlocked
        assertEquals("120", blocked.emergencyNumber)
        assertTrue(blocked.message.contains("就医"))

        // 2. Mandatory >= 20% slack floor: 200m waking free -> max 160m scheduled -> >= 40m (20%) slack
        val five40mTasks = (1..5).map { idx ->
            PlannerTask("task_$idx", title = "任务$idx", domain = "career", priority = 5 - (idx % 3), estimatedMinutes = 40)
        }
        val slackOutcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 55), // cutoff 09:00
                horizonDays = 1,
                tasks = five40mTasks,
                adHocBusyWindows = listOf(
                    AdHocBusyWindow("b1", wednesday, hm(12, 20), hm(23, 0), "下午晚间忙"), // leaves 09:00-12:20 = 200m
                ),
            ),
        ) as PlanningOutcome.Ready
        val scheduledMins = slackOutcome.primaryOption.blocks.sumOf { it.durationMinutes }
        assertTrue("总排程分钟 $scheduledMins 必须 <= 160m (80% of 200m)", scheduledMins <= 160)
        assertTrue("保留留白比例必须 >= 20%", slackOutcome.primaryOption.explanation.reservedSlackRatio >= 0.20)
        assertTrue(slackOutcome.primaryOption.explanation.reservedSlackMinutes >= 40)

        // 3. CAUTION + 5h sleep deficit (cap 100m): blocks 45m HIIT, keeps 60m core work + 30m walk (90m <= 100m)
        val cautionOutcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                horizonDays = 1,
                tasks = listOf(
                    PlannerTask("hiit_45", title = "高强度间歇跑", domain = "health", priority = 5, estimatedMinutes = 45, intensityLevel = TaskIntensity.VIGOROUS),
                    PlannerTask("core_60", title = "核心研发工作", domain = "career", priority = 5, estimatedMinutes = 60, intensityLevel = TaskIntensity.LIGHT),
                    PlannerTask("walk_30", title = "轻度散步", domain = "health", priority = 3, estimatedMinutes = 30, intensityLevel = TaskIntensity.LIGHT),
                    PlannerTask("extra_40", title = "次要杂务", domain = "leisure", priority = 2, estimatedMinutes = 40, intensityLevel = TaskIntensity.LIGHT),
                ),
                safetyGate = PlannerSafetyGate(PlannerRiskLevel.CAUTION, "睡眠严重不足需谨慎安排"),
                freshSleepDeficitHours = 2.5,
                cautionMaxMinutes = 100,
            ),
        ) as PlanningOutcome.Ready
        val cautionIds = cautionOutcome.primaryOption.blocks.map { it.taskId }.toSet()
        assertFalse("CAUTION 必须阻断 VIGOROUS 高强度任务", "hiit_45" in cautionIds)
        assertTrue("core_60" in cautionIds)
        assertTrue("walk_30" in cautionIds)
        assertTrue(cautionOutcome.primaryOption.blocks.sumOf { it.durationMinutes } <= 100)

        // 4. Null sleepDeficitHours must NOT penalize load cap
        val capNullSleep = LoadCapPolicy.compute(wakingFreeMinutes = 300, sleepDeficitHours = null)
        val capZeroSleep = LoadCapPolicy.compute(wakingFreeMinutes = 300, sleepDeficitHours = 0.0)
        val capDeficitSleep = LoadCapPolicy.compute(wakingFreeMinutes = 300, sleepDeficitHours = 2.0)
        assertEquals(capZeroSleep.effectiveDailyCapMinutes, capNullSleep.effectiveDailyCapMinutes)
        assertEquals(240, capNullSleep.effectiveDailyCapMinutes)
        assertTrue(capDeficitSleep.effectiveDailyCapMinutes < capNullSleep.effectiveDailyCapMinutes)
    }

    // =========================================================================
    // Postpone hard cap 1.25 anti-backfire & reflection prompt
    // =========================================================================
    @Test
    fun postponeMultiplierCapsAt125AndNeverDisplacesDueTodayP5Task() {
        assertEquals(1.00, BoundedBnBSolver.postponeBoost(0), 1e-9)
        assertEquals(1.20, BoundedBnBSolver.postponeBoost(2), 1e-9)
        assertEquals(1.25, BoundedBnBSolver.postponeBoost(3), 1e-9)
        assertEquals(1.25, BoundedBnBSolver.postponeBoost(4), 1e-9)
        assertEquals(1.25, BoundedBnBSolver.postponeBoost(20), 1e-9)

        val outcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 55),
                horizonDays = 1,
                tasks = listOf(
                    PlannerTask(
                        id = "old_p2",
                        title = "反复拖延的整理相册",
                        domain = "leisure",
                        priority = 2,
                        estimatedMinutes = 60,
                        postponeCount = 4,
                    ),
                    PlannerTask(
                        id = "due_p5",
                        title = "今日截止交付方案",
                        domain = "career",
                        priority = 5,
                        estimatedMinutes = 60,
                        deadlineDayOffset = 0,
                    ),
                ),
                adHocBusyWindows = listOf(
                    AdHocBusyWindow("b1", wednesday, hm(10, 0), hm(23, 0), "其余时间忙"),
                ),
                minSlackRatio = 0.0,
            ),
        ) as PlanningOutcome.Ready

        assertEquals(SolveStatus.OPTIMAL_PARTIAL, outcome.primaryOption.status)
        assertEquals(listOf("due_p5"), outcome.primaryOption.blocks.map { it.taskId })
        assertEquals(listOf("old_p2"), outcome.primaryOption.unscheduledTaskIds)
        assertTrue(
            "连续延期 >= 3 次必须输出反思提示",
            outcome.primaryOption.explanation.postponeReflections.any {
                it.contains("反复拖延的整理相册") && it.contains("4")
            },
        )
    }

    // =========================================================================
    // H9 User veto set: reject evening jogging -> automatically reschedules to morning
    // =========================================================================
    @Test
    fun userVetoSetReschedulesJoggingFromEveningToMorningAndSupportsGlobalSkip() {
        val baseInput = PlanningInput(
            logicalDate = wednesday,
            nowMin = hm(7, 55), // cutoff 08:00
            horizonDays = 1,
            tasks = listOf(
                PlannerTask(
                    id = "jog",
                    title = "慢跑",
                    domain = "health",
                    priority = 4,
                    estimatedMinutes = 45,
                    preferredSlot = SlotPreference.EVENING,
                ),
            ),
            adHocBusyWindows = listOf(
                AdHocBusyWindow("mid", wednesday, hm(9, 0), hm(19, 0), "白天工作"), // leaves 08:00-09:00 AM & 19:00-20:00 PM
                AdHocBusyWindow("late", wednesday, hm(20, 0), hm(23, 0), "睡前准备"),
            ),
        )

        val firstRun = RhClpsPlanner.planOrReplanToday(baseInput) as PlanningOutcome.Ready
        val eveningBlock = firstRun.primaryOption.blocks.single { it.taskId == "jog" }
        assertEquals(SlotPreference.EVENING, SlotPreference.fromMinuteOfDay(eveningBlock.startMin))

        // User rejects (jog, eveningWindowId)
        val secondRun = RhClpsPlanner.planOrReplanToday(
            baseInput.copy(rejectedPairs = setOf(RejectedAssignment("jog", eveningBlock.windowId))),
        ) as PlanningOutcome.Ready
        val morningBlock = secondRun.primaryOption.blocks.single { it.taskId == "jog" }
        assertEquals(SlotPreference.MORNING, SlotPreference.fromMinuteOfDay(morningBlock.startMin))
        assertNotEquals(eveningBlock.windowId, morningBlock.windowId)

        // User rejects ("jog", null) -> do not schedule today
        val thirdRun = RhClpsPlanner.planOrReplanToday(
            baseInput.copy(rejectedPairs = setOf(RejectedAssignment("jog", null))),
        ) as PlanningOutcome.Ready
        assertEquals(SolveStatus.PROVEN_INFEASIBLE, thirdRun.primaryOption.status)
        assertTrue(thirdRun.primaryOption.blocks.isEmpty())
        assertEquals(listOf("jog"), thirdRun.primaryOption.unscheduledTaskIds)
    }

    // =========================================================================
    // H5 DAG dependencies + H7 budget + PROVEN_INFEASIBLE + FEASIBLE_TIMEOUT + LocalSearchRefiner
    // =========================================================================
    @Test
    fun dagDependencyProvenInfeasibleAndTimeoutLocalSearchRefiner() {
        // 1. DAG dependency H5: task_b (P5) depends on task_a (P2) -> task_a MUST finish <= task_b.startMin
        val dagOutcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                horizonDays = 1,
                tasks = listOf(
                    PlannerTask("task_a", title = "准备实验数据", domain = "career", priority = 2, estimatedMinutes = 40),
                    PlannerTask("task_b", title = "撰写结论报告", domain = "career", priority = 5, estimatedMinutes = 40, dependsOn = listOf("task_a")),
                ),
            ),
        ) as PlanningOutcome.Ready
        assertEquals(SolveStatus.OPTIMAL_FULL, dagOutcome.primaryOption.status)
        val blockA = dagOutcome.primaryOption.blocks.single { it.taskId == "task_a" }
        val blockB = dagOutcome.primaryOption.blocks.single { it.taskId == "task_b" }
        assertTrue("前置依赖必须早于后续任务开始", blockA.endMin <= blockB.startMin)

        // 2. Cyclic dependency + budget H7 -> PROVEN_INFEASIBLE
        val cycleOutcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                horizonDays = 1,
                tasks = listOf(
                    PlannerTask("cyc_a", title = "循环A", domain = "career", priority = 4, estimatedMinutes = 30, dependsOn = listOf("cyc_b")),
                    PlannerTask("cyc_b", title = "循环B", domain = "career", priority = 4, estimatedMinutes = 30, dependsOn = listOf("cyc_a")),
                ),
            ),
        ) as PlanningOutcome.Ready
        assertEquals(SolveStatus.PROVEN_INFEASIBLE, cycleOutcome.primaryOption.status)
        assertTrue(cycleOutcome.primaryOption.blocks.isEmpty())

        val budgetOutcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                horizonDays = 1,
                tasks = listOf(
                    PlannerTask("expensive", title = "高价私教课", domain = "health", priority = 5, estimatedMinutes = 60, estimatedCost = 300.0),
                ),
                weeklyBudgetRemaining = 100.0,
            ),
        ) as PlanningOutcome.Ready
        assertEquals(SolveStatus.PROVEN_INFEASIBLE, budgetOutcome.primaryOption.status)

        // 3. FEASIBLE_TIMEOUT + LocalSearchRefiner improves suboptimal seed within 20ms
        val lsWindows = listOf(
            TimeWindow("w1", wednesday, 0, hm(8, 30), hm(10, 0)),  // 90m AM
            TimeWindow("w2", wednesday, 0, hm(10, 30), hm(11, 30)), // 60m AM
            TimeWindow("w3", wednesday, 0, hm(14, 0), hm(15, 30)), // 90m PM
            TimeWindow("w4", wednesday, 0, hm(19, 0), hm(20, 30)), // 90m EV
        )
        val lsTasks = listOf(
            PlannerTask("l1", title = "深度工作1", domain = "career", priority = 5, estimatedMinutes = 60, energyDemand = TaskEnergyDemand.HIGH, preferredSlot = SlotPreference.MORNING),
            PlannerTask("l2", title = "深度工作2", domain = "career", priority = 5, estimatedMinutes = 60, energyDemand = TaskEnergyDemand.HIGH, preferredSlot = SlotPreference.MORNING),
            PlannerTask("l3", title = "下午复习", domain = "learning", priority = 4, estimatedMinutes = 60, energyDemand = TaskEnergyDemand.MEDIUM, preferredSlot = SlotPreference.AFTERNOON),
            PlannerTask("l4", title = "轻阅读", domain = "learning", priority = 3, estimatedMinutes = 45, energyDemand = TaskEnergyDemand.LOW, preferredSlot = SlotPreference.EVENING),
            PlannerTask("l5", title = "周报梳理", domain = "career", priority = 3, estimatedMinutes = 45, energyDemand = TaskEnergyDemand.LOW, preferredSlot = SlotPreference.EVENING),
        )

        // Force FEASIBLE_TIMEOUT with tiny node budget = 3
        val timedOut = BoundedBnBSolver.solve(
            tasks = lsTasks,
            todayWindows = lsWindows,
            loadCap = 270,
            nodeBudget = 3,
            timeBudgetMs = 50L,
        )
        assertEquals(SolveStatus.FEASIBLE_TIMEOUT, timedOut.status)

        // Also test LocalSearchRefiner directly on a deliberately suboptimal partial timeout seed (only 1 task in wrong slot)
        val weakSeed = SolverResult(
            status = SolveStatus.FEASIBLE_TIMEOUT,
            blocks = listOf(
                ScheduledBlock("l1", null, "深度工作1", "career", "w4", wednesday, hm(19, 0), hm(20, 0)),
            ),
            unscheduledTaskIds = listOf("l2", "l3", "l4", "l5"),
            blockedReasons = emptyMap(),
            objectiveScore = LexicographicScore(8.0, 0.0, 0.21),
            exploredNodes = 3,
            elapsedMs = 1L,
        )
        val refined = LocalSearchRefiner.improve(
            initial = weakSeed,
            tasks = lsTasks,
            todayWindows = lsWindows,
            loadCap = 270,
            timeBudgetMs = 20L,
        )
        assertEquals(SolveStatus.FEASIBLE_TIMEOUT, refined.status)
        assertTrue("局部搜索应严格提升目标分", refined.objectiveScore > weakSeed.objectiveScore)
        assertTrue("局部搜索应插入更多高价值任务", refined.blocks.size > weakSeed.blocks.size)
        assertTrue("局部搜索耗时应在 20ms 硬预算附近（含 JVM 抖动容限）", refined.elapsedMs <= 100L)
        assertHardConstraintsValid(lsTasks, lsWindows, refined.blocks, loadCap = 270)
    }

    // =========================================================================
    // 2-3 Pareto Distinct Alternatives & PreReplanSnapshot
    // =========================================================================
    @Test
    fun generatesDistinctParetoAlternativesAndPreReplanSnapshot() {
        val snapshotItems = listOf(
            SnapshotItem("p1", 1_700_000_000_000L, 1_700_003_600_000L, "planned", version = 3),
            SnapshotItem("p2", 1_700_010_000_000L, 1_700_013_600_000L, "planned", version = 2),
        )
        val tasks = listOf(
            PlannerTask("p1", title = "核心架构", domain = "career", priority = 5, estimatedMinutes = 60, wasInPreviousPlan = true, previousStartMin = hm(9, 0)),
            PlannerTask("p2", title = "论文精读", domain = "learning", priority = 4, estimatedMinutes = 60, splittable = true, minChunkMinutes = 25, wasInPreviousPlan = true, previousStartMin = hm(14, 0)),
            PlannerTask("p3", title = "轻度拉伸", domain = "health", priority = 3, estimatedMinutes = 30),
        )

        val outcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                horizonDays = 1,
                tasks = tasks,
                adHocBusyWindows = listOf(
                    AdHocBusyWindow("meet", wednesday, hm(14, 0), hm(16, 30), "临时会议"),
                ),
                previousSnapshotItems = snapshotItems,
                createdAtEpochMs = 1_797_440_000_000L,
            ),
        ) as PlanningOutcome.Ready

        assertEquals(2, outcome.preReplanSnapshot.previousItems.size)
        assertEquals(3, outcome.preReplanSnapshot.previousItems.first { it.taskId == "p1" }.version)
        assertEquals(wednesday, outcome.preReplanSnapshot.logicalDate)

        val allOptions = listOf(outcome.primaryOption) + outcome.alternatives
        assertTrue("应生成 2-3 个可选方案，实际 ${allOptions.size}", allOptions.size in 2..3)
        val signatures = allOptions.map { AlternativeGenerator.scheduleSignature(it.blocks) }
        assertEquals("所有方案排法必须真正有差异且去重", signatures.size, signatures.distinct().size)
    }

    // =========================================================================
    // Additional Hardening: 2-Swap in LocalSearchRefiner, Unverified Calendar,
    // Locked Task Flag, Local Health Text Contraindications, & Grid Zero-Miss Optimality
    // =========================================================================
    @Test
    fun localSearchTwoSwapAndHealthContraindicationsAndUnverifiedCalendar() {
        // 1. 2-Swap test: two tightly-packed 60m windows (AM & PM) with tasks swapped in wrong slots
        val tightWindows = listOf(
            TimeWindow("w_am", wednesday, 0, hm(9, 0), hm(10, 0)),
            TimeWindow("w_pm", wednesday, 0, hm(14, 0), hm(15, 0)),
        )
        val swapTasks = listOf(
            PlannerTask("am_pref", title = "上午深度写作", domain = "career", priority = 4, estimatedMinutes = 60, energyDemand = TaskEnergyDemand.HIGH, preferredSlot = SlotPreference.MORNING),
            PlannerTask("pm_pref", title = "下午复盘沟通", domain = "career", priority = 4, estimatedMinutes = 60, energyDemand = TaskEnergyDemand.MEDIUM, preferredSlot = SlotPreference.AFTERNOON),
        )
        val wrongOrderSeed = SolverResult(
            status = SolveStatus.FEASIBLE_TIMEOUT,
            blocks = listOf(
                ScheduledBlock("pm_pref", null, "下午复盘沟通", "career", "w_am", wednesday, hm(9, 0), hm(10, 0)),
                ScheduledBlock("am_pref", null, "上午深度写作", "career", "w_pm", wednesday, hm(14, 0), hm(15, 0)),
            ),
            unscheduledTaskIds = emptyList(),
            blockedReasons = emptyMap(),
            objectiveScore = LexicographicScore(11.0, 0.0, 0.78),
            exploredNodes = 2,
            elapsedMs = 1L,
        )
        val swapped = LocalSearchRefiner.improve(
            initial = wrongOrderSeed,
            tasks = swapTasks,
            todayWindows = tightWindows,
            loadCap = 120,
            timeBudgetMs = 20L,
        )
        assertTrue("2-Swap 应严格提升 J3 偏好与精力匹配分", swapped.objectiveScore > wrongOrderSeed.objectiveScore)
        assertEquals("w_am", swapped.blocks.single { it.taskId == "am_pref" }.windowId)
        assertEquals("w_pm", swapped.blocks.single { it.taskId == "pm_pref" }.windowId)

        // 2. Unverified calendar + isLocked task + local health text contraindication (fasting + 糖尿病)
        val outcome = RhClpsPlanner.planOrReplanToday(
            PlanningInput(
                logicalDate = wednesday,
                nowMin = hm(8, 0),
                horizonDays = 1,
                tasks = listOf(
                    PlannerTask("locked_t", title = "已锁定会议", domain = "career", priority = 5, estimatedMinutes = 60, isLocked = true, previousStartMin = hm(9, 0)),
                    PlannerTask("fasting_t", title = "轻断食计划", domain = "health", priority = 4, estimatedMinutes = 30, healthContraindicationTags = setOf("fasting")),
                    PlannerTask("normal_t", title = "温和阅读", domain = "learning", priority = 3, estimatedMinutes = 30),
                ),
                calendarReadStatus = PlannerCalendarReadStatus.UNVERIFIED_NO_PERMISSION,
                safetyGate = PlannerSafetyGate(
                    level = PlannerRiskLevel.NORMAL,
                    healthConstraintsText = listOf("2型糖尿病，避免空腹低血糖"),
                ),
            ),
        ) as PlanningOutcome.Ready

        assertFalse("无日历权限时必须显式标注 calendarVerified = false", outcome.calendarVerified)
        val scheduledIds = outcome.primaryOption.blocks.map { it.taskId }.toSet()
        assertFalse("锁定项不应被重排复制", "locked_t" in scheduledIds)
        assertFalse("糖尿病约束必须阻断 fasting 任务", "fasting_t" in scheduledIds)
        assertTrue("normal_t" in scheduledIds)
        // Verify locked_t [09:00-10:00] was deducted from todayWindows
        assertTrue(outcome.todayWindows.none { it.startMin < hm(10, 0) && it.endMin > hm(9, 0) })
    }

    @Test
    fun bnbZeroMissedFeasibleSolutionsAcrossTwoWindowThreeTaskGrid() {
        val taskDurations = listOf(25, 30, 45, 60)
        val windowDurations = listOf(30, 45, 60, 90)
        var feasibleCount = 0

        for (w0d in windowDurations) {
            for (w1d in windowDurations) {
                val gw = listOf(
                    TimeWindow("am", wednesday, 0, hm(9, 0), hm(9, 0) + w0d),
                    TimeWindow("pm", wednesday, 0, hm(14, 0), hm(14, 0) + w1d),
                )
                for (d0 in taskDurations) {
                    for (d1 in taskDurations) {
                        for (d2 in taskDurations) {
                            var canFitAll = false
                            for (mask in 0 until 8) {
                                var s0 = 0
                                var s1 = 0
                                if ((mask and 1) == 0) s0 += d0 else s1 += d0
                                if ((mask and 2) == 0) s0 += d1 else s1 += d1
                                if ((mask and 4) == 0) s0 += d2 else s1 += d2
                                if (s0 <= w0d && s1 <= w1d) {
                                    canFitAll = true
                                    break
                                }
                            }
                            if (canFitAll) {
                                feasibleCount++
                                val tasks = listOf(
                                    PlannerTask("t0", title = "T0", domain = "career", priority = 3, estimatedMinutes = d0, preferredSlot = SlotPreference.MORNING),
                                    PlannerTask("t1", title = "T1", domain = "career", priority = 3, estimatedMinutes = d1, preferredSlot = SlotPreference.MORNING),
                                    PlannerTask("t2", title = "T2", domain = "career", priority = 3, estimatedMinutes = d2, preferredSlot = SlotPreference.ANY),
                                )
                                val res = BoundedBnBSolver.solve(tasks, gw, loadCap = d0 + d1 + d2)
                                assertEquals("格点 ($w0d,$w1d) 任务 ($d0,$d1,$d2) 不应漏排", SolveStatus.OPTIMAL_FULL, res.status)
                                assertEquals(3, res.blocks.size)
                            }
                        }
                    }
                }
            }
        }
        assertTrue("至少验证 400 组可行格点", feasibleCount >= 400)
    }

    // =========================================================================
    // Performance Benchmark: 30 deterministic random stress instances (5 windows, N = 8)
    // Median latency MUST be < 15 ms, and ALL solutions strictly pass H1..H9!
    // =========================================================================
    @Test
    fun benchmark_thirtyRandomInstancesFiveWindowsEightTasksMedianUnder15Ms() {
        val rng = Random(20261217L)
        val windows = listOf(
            TimeWindow("w0", wednesday, 0, hm(8, 0), hm(9, 30)),   // 90m AM
            TimeWindow("w1", wednesday, 0, hm(10, 0), hm(11, 15)), // 75m AM
            TimeWindow("w2", wednesday, 0, hm(13, 30), hm(14, 45)), // 75m PM
            TimeWindow("w3", wednesday, 0, hm(15, 30), hm(16, 45)), // 75m PM
            TimeWindow("w4", wednesday, 0, hm(19, 0), hm(20, 30)), // 90m EV
        )
        val domains = listOf("career", "learning", "health", "finance", "leisure")
        val prefs = SlotPreference.values()
        val energies = TaskEnergyDemand.values()

        // Warmup JVM JIT with 5 quick instances so benchmark measures steady-state solver speed
        repeat(5) { warmIdx ->
            val warmTasks = generateRandomTasks(Random(1000L + warmIdx), 8, domains, prefs, energies)
            BoundedBnBSolver.solve(warmTasks, windows, loadCap = 320)
        }

        val elapsedListMs = mutableListOf<Double>()
        repeat(30) { caseIdx ->
            val tasks = generateRandomTasks(rng, 8, domains, prefs, energies)
            val loadCap = rng.nextInt(220, 330)
            val budget = 200.0
            val rejected = if (caseIdx % 5 == 0) {
                setOf(RejectedAssignment(tasks[0].id, windows[caseIdx % windows.size].windowId))
            } else {
                emptySet()
            }

            val startNs = System.nanoTime()
            var result = BoundedBnBSolver.solve(
                tasks = tasks,
                todayWindows = windows,
                loadCap = loadCap,
                budgetRemaining = budget,
                rejectedPairs = rejected,
                nodeBudget = BoundedBnBSolver.DEFAULT_NODE_BUDGET,
                timeBudgetMs = BoundedBnBSolver.DEFAULT_TIME_BUDGET_MS,
            )
            if (result.status == SolveStatus.FEASIBLE_TIMEOUT) {
                result = LocalSearchRefiner.improve(
                    initial = result,
                    tasks = tasks,
                    todayWindows = windows,
                    loadCap = loadCap,
                    budgetRemaining = budget,
                    rejectedPairs = rejected,
                    timeBudgetMs = LocalSearchRefiner.DEFAULT_TIME_BUDGET_MS,
                )
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            elapsedListMs += elapsedMs

            assertHardConstraintsValid(
                tasks = tasks,
                windows = windows,
                blocks = result.blocks,
                loadCap = loadCap,
                budgetRemaining = budget,
                rejectedPairs = rejected,
            )
        }

        val sorted = elapsedListMs.sorted()
        val medianMs = (sorted[14] + sorted[15]) / 2.0
        assertTrue(
            "30 组 5 窗口 N=8 压力测试中位耗时应 < 15 ms，实际中位 = %.3f ms（max = %.3f ms）".format(
                medianMs,
                sorted.last(),
            ),
            medianMs < 15.0,
        )
    }

    private fun generateRandomTasks(
        rng: Random,
        count: Int,
        domains: List<String>,
        prefs: Array<SlotPreference>,
        energies: Array<TaskEnergyDemand>,
    ): List<PlannerTask> {
        val durations = listOf(25, 30, 40, 45, 50, 60, 75)
        return (0 until count).map { i ->
            val dur = durations[rng.nextInt(durations.size)]
            val splittable = dur >= 50 && rng.nextInt(100) < 40
            val dependsOn = if (i > 0 && rng.nextInt(100) < 15) listOf("t_${i - 1}") else emptyList()
            val intensity = if (rng.nextInt(100) < 15) TaskIntensity.VIGOROUS else TaskIntensity.LIGHT
            PlannerTask(
                id = "t_$i",
                title = "随机任务$i",
                domain = domains[rng.nextInt(domains.size)],
                priority = rng.nextInt(1, 6),
                estimatedMinutes = dur,
                energyDemand = energies[rng.nextInt(energies.size)],
                intensityLevel = intensity,
                splittable = splittable,
                minChunkMinutes = 25,
                maxChunks = 2,
                setupCommuteMinutes = if (rng.nextInt(100) < 20) 5 else 0,
                recoveryMinutes = if (intensity == TaskIntensity.VIGOROUS) 20 else 0,
                postponeCount = rng.nextInt(0, 5),
                dependsOn = dependsOn,
                estimatedCost = if (rng.nextInt(100) < 25) 20.0 else 0.0,
                preferredSlot = prefs[rng.nextInt(prefs.size)],
                deadlineDayOffset = if (rng.nextInt(100) < 30) rng.nextInt(0, 3) else null,
            )
        }
    }

    private fun assertHardConstraintsValid(
        tasks: List<PlannerTask>,
        windows: List<TimeWindow>,
        blocks: List<ScheduledBlock>,
        loadCap: Int,
        budgetRemaining: Double? = null,
        rejectedPairs: Set<RejectedAssignment> = emptySet(),
    ) {
        val taskById = tasks.associateBy { it.id }
        val windowById = windows.associateBy { it.windowId }

        // H8: load cap
        val totalMinutes = blocks.sumOf { it.durationMinutes }
        assertTrue("H8 violated: $totalMinutes > $loadCap", totalMinutes <= loadCap)

        // H7: budget cap
        val scheduledIds = blocks.map { it.taskId }.distinct()
        if (budgetRemaining != null) {
            val totalCost = scheduledIds.sumOf { taskById.getValue(it).estimatedCost }
            assertTrue("H7 violated: $totalCost > $budgetRemaining", totalCost <= budgetRemaining + 1e-9)
        }

        // H2 & H9: window boundaries and rejected pairs
        for (block in blocks) {
            val w = windowById.getValue(block.windowId)
            assertTrue("H2 start violated", block.startMin >= w.startMin)
            assertTrue("H2 end violated", block.endMin <= w.endMin)
            assertTrue("H2 positive duration violated", block.endMin > block.startMin)
            assertFalse("H9 global veto violated", RejectedAssignment(block.taskId, null) in rejectedPairs)
            assertFalse("H9 window veto violated", RejectedAssignment(block.taskId, block.windowId) in rejectedPairs)
        }

        // H3: non-overlap + dynamic transition buffer per window
        blocks.groupBy { it.windowId }.forEach { (_, wBlocks) ->
            val sorted = wBlocks.sortedBy { it.startMin }
            for (i in 0 until sorted.size - 1) {
                val a = sorted[i]
                val b = sorted[i + 1]
                val reqBuf = TransitionBufferPolicy.bufferMinutes(
                    taskById.getValue(a.taskId),
                    taskById.getValue(b.taskId),
                )
                assertTrue(
                    "H3 buffer violated between ${a.taskId} and ${b.taskId}: ${a.endMin} + $reqBuf > ${b.startMin}",
                    a.endMin + reqBuf <= b.startMin,
                )
            }
        }

        // H6: split rules & total duration match
        blocks.groupBy { it.taskId }.forEach { (taskId, tBlocks) ->
            val task = taskById.getValue(taskId)
            assertEquals("Task duration sum mismatch for $taskId", task.estimatedMinutes, tBlocks.sumOf { it.durationMinutes })
            if (tBlocks.size > 1) {
                assertTrue("H6 non-splittable task was split: $taskId", task.splittable)
                assertTrue("H6 maxChunks exceeded for $taskId", tBlocks.size <= task.maxChunks)
                val minChunk = BoundedBnBSolver.effectiveMinChunk(task)
                tBlocks.forEach { blk ->
                    assertTrue("H6 chunk < minChunk for $taskId", blk.durationMinutes >= minChunk)
                }
            }
        }

        // H5: DAG dependency ordering
        val startByTask = blocks.groupBy { it.taskId }.mapValues { (_, list) -> list.minOf { it.startMin } }
        val endByTask = blocks.groupBy { it.taskId }.mapValues { (_, list) -> list.maxOf { it.endMin } }
        for (taskId in scheduledIds) {
            val task = taskById.getValue(taskId)
            val myStart = startByTask.getValue(taskId)
            for (depId in task.dependsOn) {
                val depEnd = endByTask[depId]
                assertTrue("H5 dependency $depId missing for $taskId", depEnd != null)
                assertTrue("H5 dependency order violated: $depEnd > $myStart", depEnd!! <= myStart)
            }
        }
    }
}
