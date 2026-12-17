package com.project011.lifehealthplanner.domain.planner

import java.time.LocalDate
import java.time.ZoneId

object RhClpsPlanner {
    private const val POSTPONE_REFLECTION_THRESHOLD: Int = 3

    fun planOrReplanToday(input: PlanningInput): PlanningOutcome {
        // 1. Hard health safety gate (URGENT immediately blocks standard auto-planning)
        if (input.safetyGate.level == PlannerRiskLevel.URGENT) {
            val msg = input.safetyGate.message.ifBlank {
                "检测到紧急健康风险，已暂停自动日程排程，请优先关注身体安全并及时寻求专业医疗帮助"
            }
            return PlanningOutcome.UrgentBlocked(
                emergencyNumber = input.localEmergencyNumber,
                message = msg,
            )
        }

        // 2. Capture pre-replan snapshot for 1-click undo before any changes
        val preReplanSnapshot = buildPreReplanSnapshot(input)

        // 3. Separate H4 locked tasks from replannable tasks
        val explicitLockedIds = input.lockedOccupancies.map { it.taskId }.toSet()
        val derivedLocked = input.tasks
            .filter { it.isLocked && it.id !in explicitLockedIds && it.previousStartMin != null }
            .map { task ->
                val start = task.previousStartMin!!.coerceIn(0, MINUTES_PER_DAY)
                val end = (start + task.estimatedMinutes).coerceIn(start, MINUTES_PER_DAY)
                LockedOccupancy(
                    taskId = task.id,
                    title = task.title,
                    logicalDate = input.logicalDate,
                    startMin = start,
                    endMin = end,
                    estimatedMinutes = task.estimatedMinutes,
                    domain = task.domain,
                    recoveryMinutes = task.recoveryMinutes,
                    intensityLevel = task.intensityLevel,
                )
            }
        val effectiveLockedOccupancies = input.lockedOccupancies + derivedLocked
        val replannableTasks = input.tasks.filter { !it.isLocked && it.id !in explicitLockedIds }

        // 4. Extract multi-day free windows from all 6 sources
        val horizonWindows = WindowExtractor.extract(
            logicalDate = input.logicalDate,
            nowMin = input.nowMin,
            horizonDays = input.horizonDays,
            routineBusyWindows = input.routineBusyWindows,
            adHocBusyWindows = input.adHocBusyWindows,
            externalCalendarBusy = input.externalCalendarBusy,
            allDayPolicy = input.allDayPolicy,
            sleepWindow = input.sleepWindow,
            lockedOccupancies = effectiveLockedOccupancies,
        )

        // 5. Outer rolling-horizon week capacity lookahead
        val weekEnvelope = WeekCapacityAnalyzer.analyze(
            commitments = input.weekCommitments,
            horizonWindows = horizonWindows,
            tasks = replannableTasks,
        )

        // 6. Compute daily load cap & mandatory >= 20% slack floor
        val todayCutoffMin = (input.nowMin.coerceIn(0, MINUTES_PER_DAY) + WindowExtractor.DEFAULT_NOW_BUFFER_MINUTES)
            .coerceIn(0, MINUTES_PER_DAY)
        val todayLocks = effectiveLockedOccupancies.filter { it.logicalDate == input.logicalDate }
        var futureLockedMinutes = 0
        var pastCompletedLoadMinutes = 0
        val completedDependencyEndMin = HashMap<String, Int>()
        for (lock in effectiveLockedOccupancies) {
            if (lock.logicalDate < input.logicalDate) {
                completedDependencyEndMin[lock.taskId] = 0
            } else if (lock.logicalDate == input.logicalDate) {
                completedDependencyEndMin[lock.taskId] = lock.endMin
            }
        }
        for (lock in todayLocks) {
            val overlapFuture = (minOf(lock.endMin, MINUTES_PER_DAY) - maxOf(lock.startMin, todayCutoffMin))
                .coerceAtLeast(0)
            val overlapPast = (minOf(lock.endMin, todayCutoffMin) - maxOf(lock.startMin, 0))
                .coerceAtLeast(0)
            futureLockedMinutes += overlapFuture
            pastCompletedLoadMinutes += overlapPast
        }

        val cautionMode = input.safetyGate.level == PlannerRiskLevel.CAUTION || input.userRestMode
        val loadCapResult = LoadCapPolicy.compute(
            wakingFreeMinutes = horizonWindows.todayWakingFreeMinutes,
            historicalSustainableCap = input.sustainableDailyMinutes,
            cautionMode = cautionMode,
            sleepDeficitHours = input.freshSleepDeficitHours,
            cautionMaxMinutes = input.cautionMaxMinutes,
            futureLockedMinutes = futureLockedMinutes,
            pastCompletedLoadMinutes = pastCompletedLoadMinutes,
            minSlackRatio = input.minSlackRatio,
        )

        // 7. Select candidates for exact BnB (preserve dependency closure up to maxCandidatesForExact)
        val exactCandidates = selectCandidatesForExact(
            tasks = replannableTasks,
            scarcityBoostByTaskId = weekEnvelope.taskScarcityBoost,
            maxCandidates = input.maxCandidatesForExact.coerceAtLeast(1),
        )
        val overflowTaskIds = replannableTasks
            .map { it.id }
            .filterNot { id -> exactCandidates.any { it.id == id } }

        // 8. Inner bounded Branch-and-Bound solver
        val rawPrimary = BoundedBnBSolver.solve(
            tasks = exactCandidates,
            todayWindows = horizonWindows.today,
            loadCap = loadCapResult.remainingSchedulableCapMinutes,
            budgetRemaining = input.weeklyBudgetRemaining,
            rejectedPairs = input.rejectedPairs,
            nodeBudget = input.nodeBudget,
            timeBudgetMs = input.timeBudgetMs,
            safetyGate = input.safetyGate,
            cautionMode = cautionMode,
            scarcityBoostByTaskId = weekEnvelope.taskScarcityBoost,
            energyProfile = input.energyProfile,
            completedDependencyEndMin = completedDependencyEndMin,
        )

        // 9. Deterministic 20ms Local Search refinement if BnB hit budget (or overflow tasks exist)
        val refinedRaw = if (rawPrimary.status == SolveStatus.FEASIBLE_TIMEOUT || overflowTaskIds.isNotEmpty()) {
            val fullInputForRefine = if (overflowTaskIds.isNotEmpty()) replannableTasks else exactCandidates
            val refined = LocalSearchRefiner.improve(
                initial = rawPrimary,
                tasks = fullInputForRefine,
                todayWindows = horizonWindows.today,
                loadCap = loadCapResult.remainingSchedulableCapMinutes,
                budgetRemaining = input.weeklyBudgetRemaining,
                rejectedPairs = input.rejectedPairs,
                safetyGate = input.safetyGate,
                cautionMode = cautionMode,
                scarcityBoostByTaskId = weekEnvelope.taskScarcityBoost,
                energyProfile = input.energyProfile,
                completedDependencyEndMin = completedDependencyEndMin,
                timeBudgetMs = input.localSearchBudgetMs,
            )
            // If overflow tasks weren't explored by exact BnB, adjust status honestly
            if (overflowTaskIds.isNotEmpty() && refined.unscheduledTaskIds.isNotEmpty() &&
                refined.status == SolveStatus.OPTIMAL_FULL
            ) {
                refined.copy(status = SolveStatus.OPTIMAL_PARTIAL)
            } else {
                refined
            }
        } else {
            rawPrimary
        }

        // Ensure all replannable unscheduled tasks are listed
        val scheduledSet = refinedRaw.blocks.map { it.taskId }.toSet()
        val completeUnscheduled = replannableTasks
            .filter { it.id !in scheduledSet }
            .map { it.id }
        val finalPrimaryRaw = refinedRaw.copy(unscheduledTaskIds = completeUnscheduled)

        val primaryOption = PlanArtifactBuilder.toPlanOption(
            id = "primary_balanced",
            label = "推荐平衡方案",
            strategyTag = "balanced_optimal",
            solverResult = finalPrimaryRaw,
            tasks = replannableTasks,
            horizonWindows = horizonWindows,
            weekEnvelope = weekEnvelope,
            loadCapReasons = loadCapResult.reasons,
            futureLockedMinutes = futureLockedMinutes,
        )

        // 10. Generate up to 2 distinct Pareto trade-off alternatives
        val alternatives = AlternativeGenerator.generate(
            primaryOption = primaryOption,
            tasks = exactCandidates,
            horizonWindows = horizonWindows,
            weekEnvelope = weekEnvelope,
            loadCapResult = loadCapResult,
            futureLockedMinutes = futureLockedMinutes,
            input = input,
            completedDependencyEndMin = completedDependencyEndMin,
            cautionMode = cautionMode,
        )

        return PlanningOutcome.Ready(
            primaryOption = primaryOption,
            alternatives = alternatives,
            weekShortfalls = weekEnvelope.shortfalls,
            calendarVerified = input.calendarReadStatus == PlannerCalendarReadStatus.VERIFIED,
            todayWindows = horizonWindows.today,
            preReplanSnapshot = preReplanSnapshot,
        )
    }

    private fun selectCandidatesForExact(
        tasks: List<PlannerTask>,
        scarcityBoostByTaskId: Map<String, Double>,
        maxCandidates: Int,
    ): List<PlannerTask> {
        if (tasks.size <= maxCandidates) return tasks

        val taskById = tasks.associateBy { it.id }
        val ranked = tasks.sortedWith(
            compareByDescending<PlannerTask> {
                BoundedBnBSolver.computeTaskJ1(it, scarcityBoostByTaskId[it.id] ?: 1.0)
            }.thenByDescending { if (it.wasInPreviousPlan) 1 else 0 }
                .thenBy { it.id },
        )

        val selected = LinkedHashSet<String>()
        fun addWithDeps(task: PlannerTask) {
            if (task.id in selected) return
            val needed = mutableListOf<PlannerTask>()
            val visited = HashSet<String>()
            fun collect(cur: PlannerTask) {
                if (!visited.add(cur.id)) return
                for (depId in cur.dependsOn) {
                    val dep = taskById[depId]
                    if (dep != null && dep.id !in selected) collect(dep)
                }
                if (cur.id !in selected) needed += cur
            }
            collect(task)
            if (selected.size + needed.size <= maxCandidates) {
                needed.forEach { selected += it.id }
            }
        }

        for (task in ranked) {
            if (selected.size >= maxCandidates) break
            addWithDeps(task)
        }
        return tasks.filter { it.id in selected }
    }

    private fun buildPreReplanSnapshot(input: PlanningInput): PreReplanSnapshot {
        val items = if (input.previousSnapshotItems.isNotEmpty()) {
            input.previousSnapshotItems
        } else {
            input.tasks
                .filter { it.wasInPreviousPlan && it.previousStartMin != null }
                .map { task ->
                    val startMin = task.previousStartMin!!.coerceIn(0, MINUTES_PER_DAY)
                    val endMin = (startMin + task.estimatedMinutes).coerceIn(startMin, MINUTES_PER_DAY)
                    SnapshotItem(
                        taskId = task.id,
                        startAtEpochMs = toEpochMillis(input.logicalDate, startMin, input.zoneId),
                        endAtEpochMs = toEpochMillis(input.logicalDate, endMin, input.zoneId),
                        status = "planned",
                        version = 1,
                    )
                }
        }
        return PreReplanSnapshot(
            snapshotId = "snap_${input.logicalDate}_${input.createdAtEpochMs}",
            createdAtEpochMs = input.createdAtEpochMs,
            logicalDate = input.logicalDate,
            previousItems = items,
        )
    }

    private fun toEpochMillis(date: LocalDate, minuteOfDay: Int, zoneId: ZoneId): Long {
        val clamped = minuteOfDay.coerceIn(0, MINUTES_PER_DAY)
        val zdt = if (clamped == MINUTES_PER_DAY) {
            date.plusDays(1).atStartOfDay(zoneId)
        } else {
            date.atTime(clamped / 60, clamped % 60).atZone(zoneId)
        }
        return zdt.toInstant().toEpochMilli()
    }

    internal const val POSTPONE_THRESHOLD: Int = POSTPONE_REFLECTION_THRESHOLD
}

internal object PlanArtifactBuilder {
    fun toPlanOption(
        id: String,
        label: String,
        strategyTag: String,
        solverResult: SolverResult,
        tasks: List<PlannerTask>,
        horizonWindows: HorizonWindows,
        weekEnvelope: WeekCapacityEnvelope,
        loadCapReasons: List<String>,
        futureLockedMinutes: Int,
    ): PlanOption {
        val diffs = buildDiffs(tasks, solverResult.blocks, horizonWindows.today)
        val explanation = buildExplanation(
            label = label,
            status = solverResult.status,
            tasks = tasks,
            blocks = solverResult.blocks,
            unscheduledTaskIds = solverResult.unscheduledTaskIds,
            blockedReasons = solverResult.blockedReasons,
            todayWakingFreeMinutes = horizonWindows.todayWakingFreeMinutes,
            futureLockedMinutes = futureLockedMinutes,
            weekEnvelope = weekEnvelope,
            loadCapReasons = loadCapReasons,
            diffs = diffs,
        )
        return PlanOption(
            id = id,
            label = label,
            strategyTag = strategyTag,
            status = solverResult.status,
            blocks = solverResult.blocks,
            unscheduledTaskIds = solverResult.unscheduledTaskIds,
            objectiveScore = solverResult.objectiveScore,
            diffs = diffs,
            explanation = explanation,
            exploredNodes = solverResult.exploredNodes,
            elapsedMs = solverResult.elapsedMs,
        )
    }

    fun buildDiffs(
        tasks: List<PlannerTask>,
        blocks: List<ScheduledBlock>,
        todayWindows: List<TimeWindow>,
    ): List<ScheduleDiffItem> {
        val blocksByTask = blocks.groupBy { it.taskId }.mapValues { (_, list) -> list.sortedBy { it.startMin } }
        val windowById = todayWindows.associateBy { it.windowId }
        val diffs = mutableListOf<ScheduleDiffItem>()

        for (task in tasks) {
            val taskBlocks = blocksByTask[task.id].orEmpty()
            if (task.wasInPreviousPlan) {
                if (taskBlocks.isEmpty()) {
                    diffs += ScheduleDiffItem(
                        taskId = task.id,
                        title = task.title,
                        kind = ScheduleDiffKind.DROPPED,
                        previousStartMin = task.previousStartMin,
                        newStartMin = null,
                        previousWindowId = task.previousWindowId,
                        newWindowId = null,
                        summary = "「${task.title}」因容量或约束移出今日安排",
                    )
                } else if (taskBlocks.size > 1) {
                    val slotDesc = taskBlocks.joinToString(" + ") {
                        "${formatMinuteOfDay(it.startMin)}–${formatMinuteOfDay(it.endMin)}"
                    }
                    diffs += ScheduleDiffItem(
                        taskId = task.id,
                        title = task.title,
                        kind = ScheduleDiffKind.SPLIT,
                        previousStartMin = task.previousStartMin,
                        newStartMin = taskBlocks.first().startMin,
                        previousWindowId = task.previousWindowId,
                        newWindowId = taskBlocks.first().windowId,
                        summary = "「${task.title}」自动拆分为 ${taskBlocks.size} 段：$slotDesc",
                    )
                } else {
                    val blk = taskBlocks.first()
                    val win = windowById[blk.windowId]
                    val sameStart = task.previousStartMin == null || blk.startMin == task.previousStartMin
                    val sameWindow = (task.previousWindowId != null && blk.windowId == task.previousWindowId) ||
                        (win != null && BoundedBnBSolver.isSameWindow(task, win))
                    if (sameStart && sameWindow) {
                        diffs += ScheduleDiffItem(
                            taskId = task.id,
                            title = task.title,
                            kind = ScheduleDiffKind.UNCHANGED,
                            previousStartMin = task.previousStartMin,
                            newStartMin = blk.startMin,
                            previousWindowId = task.previousWindowId,
                            newWindowId = blk.windowId,
                            summary = "「${task.title}」保持原时段 ${formatMinuteOfDay(blk.startMin)}–${formatMinuteOfDay(blk.endMin)} 不动",
                        )
                    } else {
                        val prevText = task.previousStartMin?.let(::formatMinuteOfDay) ?: "原时段"
                        diffs += ScheduleDiffItem(
                            taskId = task.id,
                            title = task.title,
                            kind = ScheduleDiffKind.MOVED,
                            previousStartMin = task.previousStartMin,
                            newStartMin = blk.startMin,
                            previousWindowId = task.previousWindowId,
                            newWindowId = blk.windowId,
                            summary = "「${task.title}」由 $prevText 调整至 ${formatMinuteOfDay(blk.startMin)}–${formatMinuteOfDay(blk.endMin)}",
                        )
                    }
                }
            } else if (taskBlocks.isNotEmpty()) {
                val first = taskBlocks.first()
                val slotDesc = if (taskBlocks.size > 1) {
                    taskBlocks.joinToString(" + ") {
                        "${formatMinuteOfDay(it.startMin)}–${formatMinuteOfDay(it.endMin)}"
                    }
                } else {
                    "${formatMinuteOfDay(first.startMin)}–${formatMinuteOfDay(first.endMin)}"
                }
                diffs += ScheduleDiffItem(
                    taskId = task.id,
                    title = task.title,
                    kind = if (taskBlocks.size > 1) ScheduleDiffKind.SPLIT else ScheduleDiffKind.ADDED,
                    previousStartMin = null,
                    newStartMin = first.startMin,
                    previousWindowId = null,
                    newWindowId = first.windowId,
                    summary = if (taskBlocks.size > 1) {
                        "新增「${task.title}」并拆分为 ${taskBlocks.size} 段：$slotDesc"
                    } else {
                        "新增「${task.title}」至 $slotDesc"
                    },
                )
            }
        }

        return diffs
    }

    private fun buildExplanation(
        label: String,
        status: SolveStatus,
        tasks: List<PlannerTask>,
        blocks: List<ScheduledBlock>,
        unscheduledTaskIds: List<String>,
        blockedReasons: Map<String, String>,
        todayWakingFreeMinutes: Int,
        futureLockedMinutes: Int,
        weekEnvelope: WeekCapacityEnvelope,
        loadCapReasons: List<String>,
        diffs: List<ScheduleDiffItem>,
    ): PlanExplanation {
        val taskById = tasks.associateBy { it.id }
        val blocksByTask = blocks.groupBy { it.taskId }.mapValues { (_, list) -> list.sortedBy { it.startMin } }

        val scheduledMinutes = blocks.sumOf { it.durationMinutes }
        val totalUsedWaking = scheduledMinutes + futureLockedMinutes
        val reservedSlackMinutes = (todayWakingFreeMinutes - totalUsedWaking).coerceAtLeast(0)
        val reservedSlackRatio = if (todayWakingFreeMinutes > 0) {
            reservedSlackMinutes.toDouble() / todayWakingFreeMinutes.toDouble()
        } else {
            0.0
        }

        val placementReasons = mutableListOf<String>()
        val sacrificedPreferences = mutableListOf<String>()

        for ((taskId, taskBlocks) in blocksByTask) {
            val task = taskById[taskId] ?: continue
            val timeSummary = taskBlocks.joinToString(" + ") {
                "${formatMinuteOfDay(it.startMin)}–${formatMinuteOfDay(it.endMin)}"
            }
            val tags = mutableListOf<String>()
            tags += "P${task.priority}"
            if (task.deadlineDayOffset != null && task.deadlineDayOffset <= 0) {
                tags += "今日截止"
            }
            val fitSlots = weekEnvelope.taskFutureFitWindows[task.id]
            if (fitSlots != null && fitSlots <= 1) {
                tags += "周内仅剩稀缺窗口"
            }
            if (taskBlocks.size > 1) {
                tags += "拆分 ${taskBlocks.size} 段保底"
            }
            val diff = diffs.firstOrNull { it.taskId == task.id }
            if (diff?.kind == ScheduleDiffKind.UNCHANGED) {
                tags += "原位零扰动"
            }
            placementReasons += "「${task.title}」排在 $timeSummary（${tags.joinToString("、")}）"

            // Detect sacrificed slot preference explicitly
            if (task.preferredSlot != SlotPreference.ANY) {
                val displacedBlock = taskBlocks.firstOrNull {
                    SlotPreference.fromMinuteOfDay(it.startMin) != task.preferredSlot
                }
                if (displacedBlock != null) {
                    val actualSlot = SlotPreference.fromMinuteOfDay(displacedBlock.startMin)
                    val blocker = blocks.firstOrNull {
                        it.taskId != task.id &&
                            SlotPreference.fromMinuteOfDay(it.startMin) == task.preferredSlot
                    }
                    val reasonDetail = if (blocker != null) {
                        "为让出${task.preferredSlot.displayLabel()}窗口给「${blocker.title}」以避免漏排"
                    } else {
                        "因${task.preferredSlot.displayLabel()}空闲窗口不足"
                    }
                    sacrificedPreferences += "牺牲了「${task.title}」的${task.preferredSlot.displayLabel()}时段偏好：$reasonDetail，改排至${actualSlot.displayLabel()}（${formatMinuteOfDay(displacedBlock.startMin)}–${formatMinuteOfDay(displacedBlock.endMin)}）"
                }
            }
        }

        // Record blocked or unscheduled explanations
        for (unscheduledId in unscheduledTaskIds) {
            val task = taskById[unscheduledId] ?: continue
            val blockedReason = blockedReasons[unscheduledId]
            if (blockedReason != null) {
                placementReasons += "「${task.title}」未排入：$blockedReason"
            } else {
                placementReasons += "「${task.title}」未排入：受今日空闲窗口形状、负荷上限或周预算约束"
            }
        }

        // Also explain if any previously planned task had to move or split
        diffs.filter { it.kind == ScheduleDiffKind.MOVED || it.kind == ScheduleDiffKind.SPLIT }.forEach { diff ->
            sacrificedPreferences += "调整原计划：${diff.summary}"
        }

        // Postpone reflection alerts for tasks postponed >= 3 times
        val postponeReflections = tasks
            .filter { it.postponeCount >= RhClpsPlanner.POSTPONE_THRESHOLD }
            .map { task ->
                "连续延期提醒：「${task.title}」已连续延期 ${task.postponeCount} 次（延期加权已封顶 1.25x 防挤压核心任务），建议拆小、降级或主动放弃"
            }

        val shortfallSummaries = weekEnvelope.shortfalls.map { it.message }
        val statusLabel = when (status) {
            SolveStatus.OPTIMAL_FULL -> "已完整排入全部可排任务"
            SolveStatus.OPTIMAL_PARTIAL -> "已找到当前容量下的最优子集"
            SolveStatus.FEASIBLE_TIMEOUT -> "在预算内给出可行优化方案"
            SolveStatus.PROVEN_INFEASIBLE -> "当前硬约束下无可排入任务"
        }
        val slackPct = (reservedSlackRatio * 100.0).toInt()
        val capHint = if (loadCapReasons.isNotEmpty()) "；${loadCapReasons.last()}" else ""
        val summary = "$label（$statusLabel）：排入 ${blocksByTask.size}/${tasks.size} 项（共 ${scheduledMinutes}m），保留留白 ${reservedSlackMinutes}m（$slackPct%）$capHint"

        return PlanExplanation(
            summary = summary,
            placementReasons = placementReasons,
            sacrificedPreferences = sacrificedPreferences,
            reservedSlackMinutes = reservedSlackMinutes,
            reservedSlackRatio = reservedSlackRatio,
            postponeReflections = postponeReflections,
            shortfallSummaries = shortfallSummaries,
        )
    }
}
