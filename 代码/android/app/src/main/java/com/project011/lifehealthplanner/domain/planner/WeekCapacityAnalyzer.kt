package com.project011.lifehealthplanner.domain.planner

data class WeekCapacityEnvelope(
    val shortfalls: List<WeekCapacityShortfall>,
    val taskFutureFitWindows: Map<String, Int>,
    val taskScarcityBoost: Map<String, Double>,
    val commitmentFutureFitWindows: Map<String, Int>,
)

object WeekCapacityAnalyzer {
    private val BASE_THRESHOLDS: List<Int> = listOf(90, 60, 45, 30)

    fun analyze(
        commitments: List<WeekCommitmentDemand>,
        horizonWindows: HorizonWindows,
        tasks: List<PlannerTask> = emptyList(),
    ): WeekCapacityEnvelope {
        val allWindows = horizonWindows.allDays
        val maxDayOffset = allWindows.maxOfOrNull { it.dayOffset } ?: 0

        val activeDemands = if (commitments.isNotEmpty()) {
            commitments.filter { it.remainingMinutes > 0 }
        } else {
            tasks
                .filter { !it.isLocked && it.estimatedMinutes > 0 }
                .map { task ->
                    WeekCommitmentDemand(
                        commitmentId = task.commitmentId ?: task.id,
                        title = task.title,
                        domain = task.domain,
                        priority = task.priority,
                        remainingMinutes = task.estimatedMinutes,
                        minChunkMinutes = task.minChunkMinutes,
                        splittable = task.splittable,
                        deadlineDayOffset = task.deadlineDayOffset,
                    )
                }
        }

        // 1. Per-commitment fit slot count across remaining horizon
        val commitmentFitMap = LinkedHashMap<String, Int>()
        for (demand in activeDemands) {
            val deadlineLimit = demand.deadlineDayOffset ?: Int.MAX_VALUE
            val eligibleWindows = allWindows.filter { it.dayOffset <= deadlineLimit }
            val fitCount = computeFitSlots(
                durationMinutes = demand.remainingMinutes,
                splittable = demand.splittable,
                minChunkMinutes = demand.minChunkMinutes,
                windows = eligibleWindows,
            )
            commitmentFitMap[demand.commitmentId] = fitCount
        }

        // 2. Per-task fit count & scarcity boost
        val taskFitMap = LinkedHashMap<String, Int>()
        val taskScarcityMap = LinkedHashMap<String, Double>()
        for (task in tasks) {
            val deadlineLimit = task.deadlineDayOffset ?: Int.MAX_VALUE
            val eligibleWindows = allWindows.filter { it.dayOffset <= deadlineLimit }
            val fitSlots = computeFitSlots(
                durationMinutes = task.estimatedMinutes,
                splittable = task.splittable,
                minChunkMinutes = task.minChunkMinutes,
                windows = eligibleWindows,
            )
            taskFitMap[task.id] = fitSlots
            taskScarcityMap[task.id] = scarcityBoostForFitCount(fitSlots)
        }

        // 3. Suffix capacity bucket matching for non-splittable demands
        val nonSplittableDemands = activeDemands.filter { !it.splittable }
        val thresholds = (BASE_THRESHOLDS + nonSplittableDemands.map { it.remainingMinutes })
            .filter { it > 0 }
            .distinct()
            .sortedDescending()

        val shortfalls = mutableListOf<WeekCapacityShortfall>()
        val reportedDemandSets = mutableSetOf<Set<String>>()

        for (threshold in thresholds) {
            val bucketDemands = nonSplittableDemands.filter { it.remainingMinutes >= threshold }
            if (bucketDemands.isEmpty()) continue

            val deadlineLimits = bucketDemands
                .map { it.deadlineDayOffset ?: maxDayOffset }
                .distinct()
                .sorted()

            for (deadlineLimit in deadlineLimits) {
                val scopedDemands = bucketDemands.filter { (it.deadlineDayOffset ?: maxDayOffset) <= deadlineLimit }
                val demandIdSet = scopedDemands.map { it.commitmentId }.toSet()
                if (demandIdSet in reportedDemandSets) continue

                val eligibleWindows = allWindows.filter {
                    it.dayOffset <= deadlineLimit && it.durationMinutes >= threshold
                }
                val requiredMinutes = scopedDemands.sumOf { it.remainingMinutes }
                val availableMinutes = eligibleWindows.sumOf { it.durationMinutes }
                val requiredLongWindows = scopedDemands.size
                val availableLongWindows = eligibleWindows.sumOf { it.durationMinutes / threshold }

                if (requiredMinutes > availableMinutes || requiredLongWindows > availableLongWindows) {
                    reportedDemandSets += demandIdSet
                    val deficitMinutes = (requiredMinutes - availableMinutes).coerceAtLeast(0)
                    val deficitWindows = (requiredLongWindows - availableLongWindows).coerceAtLeast(0)
                    val sortedIds = scopedDemands
                        .sortedWith(compareByDescending<WeekCommitmentDemand> { it.priority }.thenBy { it.commitmentId })
                        .map { it.commitmentId }
                    val message = buildBucketShortfallMessage(
                        threshold = threshold,
                        requiredMinutes = requiredMinutes,
                        availableMinutes = availableMinutes,
                        requiredLongWindows = requiredLongWindows,
                        availableLongWindows = availableLongWindows,
                        deficitMinutes = deficitMinutes,
                        deficitWindows = deficitWindows,
                    )
                    shortfalls += WeekCapacityShortfall(
                        commitmentIds = sortedIds,
                        bucketThresholdMinutes = threshold,
                        requiredMinutes = requiredMinutes,
                        availableMinutes = availableMinutes,
                        requiredLongWindows = requiredLongWindows,
                        availableLongWindows = availableLongWindows,
                        message = message,
                        suggestedDecisions = buildSuggestedDecisions(
                            threshold = threshold,
                            deficitMinutes = deficitMinutes,
                            deficitWindows = deficitWindows,
                        ),
                    )
                }
            }
        }

        // 4. Overall weekly volume check (splittable + non-splittable combined)
        if (activeDemands.isNotEmpty()) {
            val allDemandIds = activeDemands.map { it.commitmentId }.toSet()
            if (allDemandIds !in reportedDemandSets) {
                val minUsableThreshold = activeDemands.minOf { demand ->
                    if (demand.splittable) {
                        demand.minChunkMinutes.coerceAtMost(demand.remainingMinutes)
                    } else {
                        demand.remainingMinutes
                    }
                }
                val usableWindows = allWindows.filter { it.durationMinutes >= minUsableThreshold }
                val requiredTotal = activeDemands.sumOf { it.remainingMinutes }
                val availableTotal = usableWindows.sumOf { it.durationMinutes }
                if (requiredTotal > availableTotal) {
                    val deficitMinutes = requiredTotal - availableTotal
                    val sortedIds = activeDemands
                        .sortedWith(compareByDescending<WeekCommitmentDemand> { it.priority }.thenBy { it.commitmentId })
                        .map { it.commitmentId }
                    shortfalls += WeekCapacityShortfall(
                        commitmentIds = sortedIds,
                        bucketThresholdMinutes = minUsableThreshold,
                        requiredMinutes = requiredTotal,
                        availableMinutes = availableTotal,
                        requiredLongWindows = activeDemands.size,
                        availableLongWindows = usableWindows.size,
                        message = "本周剩余总承诺需求 ${requiredTotal}m 超过可用空闲容量 ${availableTotal}m（净缺口 ${deficitMinutes}m）",
                        suggestedDecisions = buildSuggestedDecisions(
                            threshold = minUsableThreshold,
                            deficitMinutes = deficitMinutes,
                            deficitWindows = 0,
                        ),
                    )
                }
            }
        }

        return WeekCapacityEnvelope(
            shortfalls = shortfalls,
            taskFutureFitWindows = taskFitMap,
            taskScarcityBoost = taskScarcityMap,
            commitmentFutureFitWindows = commitmentFitMap,
        )
    }

    fun scarcityBoostForFitCount(fitSlots: Int): Double = when {
        fitSlots <= 1 -> 1.45
        fitSlots == 2 -> 1.20
        fitSlots == 3 -> 1.08
        else -> 1.00
    }

    private fun computeFitSlots(
        durationMinutes: Int,
        splittable: Boolean,
        minChunkMinutes: Int,
        windows: List<TimeWindow>,
    ): Int {
        if (durationMinutes <= 0 || windows.isEmpty()) return 0
        return if (!splittable) {
            windows.sumOf { it.durationMinutes / durationMinutes }
        } else {
            val effectiveMinChunk = minChunkMinutes.coerceAtLeast(15).coerceAtMost(durationMinutes)
            val usableMinutes = windows
                .filter { it.durationMinutes >= effectiveMinChunk }
                .sumOf { it.durationMinutes }
            usableMinutes / durationMinutes
        }
    }

    private fun buildBucketShortfallMessage(
        threshold: Int,
        requiredMinutes: Int,
        availableMinutes: Int,
        requiredLongWindows: Int,
        availableLongWindows: Int,
        deficitMinutes: Int,
        deficitWindows: Int,
    ): String {
        val windowPart = if (deficitWindows > 0) {
            "需要 $requiredLongWindows 个 ≥${threshold}m 长窗，但剩余周期仅可容纳 $availableLongWindows 个（缺 $deficitWindows 个长窗）"
        } else {
            "≥${threshold}m 不可拆任务总需求 ${requiredMinutes}m 超过长窗供给 ${availableMinutes}m"
        }
        return if (deficitMinutes > 0) {
            "周容量预警：$windowPart，时长净缺口 ${deficitMinutes}m"
        } else {
            "周容量预警：$windowPart"
        }
    }

    private fun buildSuggestedDecisions(
        threshold: Int,
        deficitMinutes: Int,
        deficitWindows: Int,
    ): List<String> {
        val splitTarget = (threshold / 2).coerceIn(25, 45)
        val deficitHint = when {
            deficitMinutes > 0 && deficitWindows > 0 -> "当前缺口 ${deficitMinutes}m / $deficitWindows 个长窗"
            deficitMinutes > 0 -> "当前缺口 ${deficitMinutes}m"
            deficitWindows > 0 -> "当前缺少 $deficitWindows 个 ≥${threshold}m 长窗"
            else -> "缓解长窗瓶颈"
        }
        return listOf(
            "拆分任务：将部分 ≥${threshold}m 不可拆任务改为可拆（每段 ${splitTarget}m），利用其余短空隙完成",
            "缩减范围：下调本周部分承诺目标时长或频次（$deficitHint）",
            "跨周顺延或放弃低优先项：优先保住高优先级核心承诺，将低优先项顺延至下周或主动搁置",
        )
    }
}
