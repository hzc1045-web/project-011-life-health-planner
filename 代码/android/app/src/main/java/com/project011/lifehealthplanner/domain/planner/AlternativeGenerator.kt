package com.project011.lifehealthplanner.domain.planner

import kotlin.math.floor

object AlternativeGenerator {
    private const val MAX_ALTERNATIVES: Int = 2
    private const val ALT_NODE_BUDGET: Int = 3_000
    private const val ALT_TIME_BUDGET_MS: Long = 40L

    internal fun generate(
        primaryOption: PlanOption,
        tasks: List<PlannerTask>,
        horizonWindows: HorizonWindows,
        weekEnvelope: WeekCapacityEnvelope,
        loadCapResult: LoadCapResult,
        futureLockedMinutes: Int,
        input: PlanningInput,
        completedDependencyEndMin: Map<String, Int>,
        cautionMode: Boolean,
    ): List<PlanOption> {
        if (tasks.isEmpty() || horizonWindows.today.isEmpty() || loadCapResult.remainingSchedulableCapMinutes <= 0) {
            return emptyList()
        }

        val seenSignatures = LinkedHashSet<String>()
        seenSignatures += scheduleSignature(primaryOption.blocks)
        val alternatives = mutableListOf<PlanOption>()

        val altNodeBudget = minOf(input.nodeBudget, ALT_NODE_BUDGET)
        val altTimeBudgetMs = minOf(input.timeBudgetMs, ALT_TIME_BUDGET_MS)

        fun tryAddAlternative(
            id: String,
            label: String,
            strategyTag: String,
            altTasks: List<PlannerTask> = tasks,
            altLoadCap: Int = loadCapResult.remainingSchedulableCapMinutes,
            altRejected: Set<RejectedAssignment> = input.rejectedPairs,
            stabilityFirst: Boolean = false,
            requireNonEmpty: Boolean = true,
        ) {
            if (alternatives.size >= MAX_ALTERNATIVES) return
            if (altLoadCap <= 0) return

            val solved = BoundedBnBSolver.solve(
                tasks = altTasks,
                todayWindows = horizonWindows.today,
                loadCap = altLoadCap,
                budgetRemaining = input.weeklyBudgetRemaining,
                rejectedPairs = altRejected,
                nodeBudget = altNodeBudget,
                timeBudgetMs = altTimeBudgetMs,
                safetyGate = input.safetyGate,
                cautionMode = cautionMode,
                scarcityBoostByTaskId = weekEnvelope.taskScarcityBoost,
                energyProfile = input.energyProfile,
                completedDependencyEndMin = completedDependencyEndMin,
                stabilityFirst = stabilityFirst,
            )
            if (requireNonEmpty && solved.blocks.isEmpty()) return

            val sig = scheduleSignature(solved.blocks)
            if (!seenSignatures.add(sig)) return

            // If stabilityFirst reordered score axes, recompute standard (J1, J2, J3) for fair option comparison
            val normalizedResult = if (stabilityFirst) {
                solved.copy(
                    objectiveScore = computeStandardScore(
                        tasks = tasks,
                        blocks = solved.blocks,
                        windows = horizonWindows.today,
                        scarcityBoostByTaskId = weekEnvelope.taskScarcityBoost,
                        energyProfile = input.energyProfile,
                    ),
                )
            } else {
                solved
            }

            alternatives += PlanArtifactBuilder.toPlanOption(
                id = id,
                label = label,
                strategyTag = strategyTag,
                solverResult = normalizedResult,
                tasks = tasks,
                horizonWindows = horizonWindows,
                weekEnvelope = weekEnvelope,
                loadCapReasons = loadCapResult.reasons,
                futureLockedMinutes = futureLockedMinutes,
            )
        }

        // Strategy 1: Stability-first (minimal perturbation) when primary altered any previously confirmed task
        val hasPreviousTasks = tasks.any { it.wasInPreviousPlan }
        val primaryPerturbedPrevious = primaryOption.diffs.any {
            it.kind == ScheduleDiffKind.MOVED || it.kind == ScheduleDiffKind.SPLIT || it.kind == ScheduleDiffKind.DROPPED
        }
        if (hasPreviousTasks && primaryPerturbedPrevious) {
            tryAddAlternative(
                id = "alt_stability_first",
                label = "最小扰动稳定优先",
                strategyTag = "stability_first",
                stabilityFirst = true,
            )
        }

        // Strategy 2: Whole-blocks only (no split) if primary split any task
        if (primaryOption.blocks.any { it.totalChunks > 1 }) {
            val noSplitTasks = tasks.map { it.copy(splittable = false) }
            tryAddAlternative(
                id = "alt_no_split",
                label = "整块专注（不拆分）",
                strategyTag = "no_split_whole_blocks",
                altTasks = noSplitTasks,
            )
        }

        // Strategy 3: Light slack / reduced load (~20% lighter than primary scheduled load)
        val primaryScheduledMinutes = primaryOption.blocks.sumOf { it.durationMinutes }
        val scheduledTaskIds = primaryOption.blocks.map { it.taskId }.distinct()
        if (primaryScheduledMinutes > 0 && scheduledTaskIds.size >= 2) {
            val reducedCap = minOf(
                floor(primaryScheduledMinutes * 0.78 + 1e-9).toInt(),
                floor(loadCapResult.remainingSchedulableCapMinutes * 0.80 + 1e-9).toInt(),
            )
            if (reducedCap > 0 && reducedCap < primaryScheduledMinutes) {
                tryAddAlternative(
                    id = "alt_light_slack",
                    label = "轻量留白减负方案",
                    strategyTag = "light_slack",
                    altLoadCap = reducedCap,
                )
            }
        }

        // Strategy 4: Core-only trade-off (drop lowest-J1 scheduled task to maximize breathing room)
        if (alternatives.size < MAX_ALTERNATIVES && scheduledTaskIds.size >= 2) {
            val taskById = tasks.associateBy { it.id }
            val lowestScheduledId = scheduledTaskIds
                .mapNotNull { taskById[it] }
                .minWithOrNull(
                    compareBy<PlannerTask> {
                        BoundedBnBSolver.computeTaskJ1(it, weekEnvelope.taskScarcityBoost[it.id] ?: 1.0)
                    }.thenBy { it.priority }.thenBy { it.id },
                )
                ?.id
            if (lowestScheduledId != null) {
                tryAddAlternative(
                    id = "alt_core_only",
                    label = "仅保核心承诺（延后次要项）",
                    strategyTag = "core_focus_only",
                    altRejected = input.rejectedPairs + RejectedAssignment(lowestScheduledId, null),
                )
            }
        }

        // Strategy 5: Preference-first trade-off when primary sacrificed a task's preferred slot
        if (alternatives.size < MAX_ALTERNATIVES &&
            primaryOption.explanation.sacrificedPreferences.isNotEmpty() &&
            scheduledTaskIds.size >= 2
        ) {
            val taskById = tasks.associateBy { it.id }
            val displacedTask = scheduledTaskIds
                .mapNotNull { taskById[it] }
                .firstOrNull { task ->
                    task.preferredSlot != SlotPreference.ANY &&
                        primaryOption.blocks.any { blk ->
                            blk.taskId == task.id &&
                                SlotPreference.fromMinuteOfDay(blk.startMin) != task.preferredSlot
                        }
                }
            if (displacedTask != null) {
                val occupantInPreferredSlot = primaryOption.blocks.firstOrNull { blk ->
                    blk.taskId != displacedTask.id &&
                        SlotPreference.fromMinuteOfDay(blk.startMin) == displacedTask.preferredSlot
                }
                if (occupantInPreferredSlot != null) {
                    tryAddAlternative(
                        id = "alt_slot_comfort",
                        label = "顺应时段偏好方案",
                        strategyTag = "slot_preference_first",
                        altRejected = input.rejectedPairs + RejectedAssignment(
                            occupantInPreferredSlot.taskId,
                            occupantInPreferredSlot.windowId,
                        ),
                    )
                }
            }
        }

        return alternatives
    }

    fun scheduleSignature(blocks: List<ScheduledBlock>): String = blocks
        .sortedWith(compareBy<ScheduledBlock> { it.startMin }.thenBy { it.endMin }.thenBy { it.taskId })
        .joinToString("|") { "${it.taskId}@${it.windowId}:${it.startMin}-${it.endMin}#${it.chunkIndex}/${it.totalChunks}" }

    private fun computeStandardScore(
        tasks: List<PlannerTask>,
        blocks: List<ScheduledBlock>,
        windows: List<TimeWindow>,
        scarcityBoostByTaskId: Map<String, Double>,
        energyProfile: EnergyProfile,
    ): LexicographicScore {
        val windowById = windows.associateBy { it.windowId }
        val blocksByWindow = blocks.groupBy { it.windowId }
        val layouts = Array<WindowLayoutResult?>(windows.size) { wIdx ->
            val w = windows[wIdx]
            val wBlocks = blocksByWindow[w.windowId]?.sortedBy { it.startMin } ?: return@Array null
            val taskById = tasks.associateBy { it.id }
            val entries = wBlocks.mapNotNull { blk ->
                val t = taskById[blk.taskId] ?: return@mapNotNull null
                ChunkEntry(t, blk.durationMinutes, blk.chunkIndex, blk.totalChunks)
            }
            var slivers = 0
            if (wBlocks.isNotEmpty()) {
                val head = wBlocks.first().startMin - w.startMin
                if (head in 1 until 25) slivers++
                for (k in 0 until wBlocks.size - 1) {
                    val tPrev = taskById[wBlocks[k].taskId]
                    val tNext = taskById[wBlocks[k + 1].taskId]
                    val buf = if (tPrev != null && tNext != null) {
                        TransitionBufferPolicy.bufferMinutes(tPrev, tNext)
                    } else {
                        0
                    }
                    val gap = (wBlocks[k + 1].startMin - wBlocks[k].endMin) - buf
                    if (gap in 1 until 25) slivers++
                }
                val tail = w.endMin - wBlocks.last().endMin
                if (tail in 1 until 25) slivers++
            }
            WindowLayoutResult(
                entries = entries,
                blocks = wBlocks,
                totalTaskMinutes = wBlocks.sumOf { it.durationMinutes },
                sliverCount = slivers,
            )
        }
        return BoundedBnBSolver.evaluateSchedule(
            allTasks = tasks,
            windowLayouts = layouts,
            windows = windows,
            scarcityBoostByTaskId = scarcityBoostByTaskId,
            energyProfile = energyProfile,
            stabilityFirst = false,
        )
    }
}
