package com.project011.lifehealthplanner.domain.planner

import kotlin.math.abs

data class SolverResult(
    val status: SolveStatus,
    val blocks: List<ScheduledBlock>,
    val unscheduledTaskIds: List<String>,
    val blockedReasons: Map<String, String>,
    val objectiveScore: LexicographicScore,
    val exploredNodes: Int,
    val elapsedMs: Long,
)

internal data class ChunkEntry(
    val task: PlannerTask,
    val durationMinutes: Int,
    val chunkIndex: Int,
    val totalChunks: Int,
)

internal data class WindowLayoutResult(
    val entries: List<ChunkEntry>,
    val blocks: List<ScheduledBlock>,
    val totalTaskMinutes: Int,
    val sliverCount: Int,
)

internal data class SolverProblemContext(
    val allTasks: List<PlannerTask>,
    val eligibleTasks: List<PlannerTask>,
    val blockedReasons: Map<String, String>,
    val todayWindows: List<TimeWindow>,
    val loadCap: Int,
    val budgetRemaining: Double?,
    val rejectedPairs: Set<RejectedAssignment>,
    val scarcityBoostByTaskId: Map<String, Double>,
    val energyProfile: EnergyProfile,
    val completedDependencyEndMin: Map<String, Int>,
    val stabilityFirst: Boolean = false,
)

object BoundedBnBSolver {
    const val DEFAULT_NODE_BUDGET: Int = 15_000
    const val DEFAULT_TIME_BUDGET_MS: Long = 150L
    const val MAX_POSTPONE_MULTIPLIER: Double = 1.25
    private const val SLIVER_THRESHOLD_MINUTES: Int = 25
    private const val SLIVER_PENALTY: Double = 0.15
    private const val SPLIT_PENALTY: Double = 0.35

    private val HIGH_INTENSITY_BLOCKERS = listOf("避免剧烈", "近期手术", "心脏", "胸痛", "骨折", "怀孕")
    private val FASTING_BLOCKERS = listOf("糖尿病", "低血糖", "怀孕")

    fun solve(
        tasks: List<PlannerTask>,
        todayWindows: List<TimeWindow>,
        loadCap: Int,
        budgetRemaining: Double? = null,
        rejectedPairs: Set<RejectedAssignment> = emptySet(),
        nodeBudget: Int = DEFAULT_NODE_BUDGET,
        timeBudgetMs: Long = DEFAULT_TIME_BUDGET_MS,
        safetyGate: PlannerSafetyGate = PlannerSafetyGate(),
        cautionMode: Boolean = safetyGate.level == PlannerRiskLevel.CAUTION,
        scarcityBoostByTaskId: Map<String, Double> = emptyMap(),
        energyProfile: EnergyProfile = EnergyProfile.DEFAULT,
        completedDependencyEndMin: Map<String, Int> = emptyMap(),
        stabilityFirst: Boolean = false,
    ): SolverResult {
        val context = prepareContext(
            tasks = tasks,
            todayWindows = todayWindows,
            loadCap = loadCap,
            budgetRemaining = budgetRemaining,
            rejectedPairs = rejectedPairs,
            safetyGate = safetyGate,
            cautionMode = cautionMode,
            scarcityBoostByTaskId = scarcityBoostByTaskId,
            energyProfile = energyProfile,
            completedDependencyEndMin = completedDependencyEndMin,
            stabilityFirst = stabilityFirst,
        )
        return solvePrepared(
            context = context,
            nodeBudget = nodeBudget.coerceAtLeast(1),
            timeBudgetMs = timeBudgetMs.coerceAtLeast(1L),
        )
    }

    internal fun prepareContext(
        tasks: List<PlannerTask>,
        todayWindows: List<TimeWindow>,
        loadCap: Int,
        budgetRemaining: Double?,
        rejectedPairs: Set<RejectedAssignment>,
        safetyGate: PlannerSafetyGate,
        cautionMode: Boolean,
        scarcityBoostByTaskId: Map<String, Double>,
        energyProfile: EnergyProfile,
        completedDependencyEndMin: Map<String, Int>,
        stabilityFirst: Boolean = false,
    ): SolverProblemContext {
        val sortedWindows = todayWindows
            .filter { it.durationMinutes > 0 }
            .sortedWith(compareBy<TimeWindow> { it.startMin }.thenBy { it.endMin })

        val blockedReasons = LinkedHashMap<String, String>()
        val preFiltered = mutableListOf<PlannerTask>()

        for (task in tasks) {
            val safetyBlock = checkHealthSafetyBlock(task, safetyGate, cautionMode)
            if (safetyBlock != null) {
                blockedReasons[task.id] = safetyBlock
                continue
            }
            if (RejectedAssignment(task.id, null) in rejectedPairs) {
                blockedReasons[task.id] = "用户已选择今日不安排此任务"
                continue
            }
            if (budgetRemaining != null && task.estimatedCost > budgetRemaining + 1e-9) {
                blockedReasons[task.id] = "预计费用超出本周剩余预算"
                continue
            }
            preFiltered += task
        }

        // H5: Topological sort + missing/cycle dependency filtering
        val preFilteredById = preFiltered.associateBy { it.id }
        val (orderedEligible, depBlocked) = topologicalFilterAndOrder(
            tasks = preFiltered,
            taskById = preFilteredById,
            completedDependencyEndMin = completedDependencyEndMin,
            windows = sortedWindows,
            rejectedPairs = rejectedPairs,
            scarcityBoostByTaskId = scarcityBoostByTaskId,
        )
        blockedReasons.putAll(depBlocked)

        return SolverProblemContext(
            allTasks = tasks,
            eligibleTasks = orderedEligible,
            blockedReasons = blockedReasons,
            todayWindows = sortedWindows,
            loadCap = loadCap.coerceAtLeast(0),
            budgetRemaining = budgetRemaining,
            rejectedPairs = rejectedPairs,
            scarcityBoostByTaskId = scarcityBoostByTaskId,
            energyProfile = energyProfile,
            completedDependencyEndMin = completedDependencyEndMin,
            stabilityFirst = stabilityFirst,
        )
    }

    internal fun solvePrepared(
        context: SolverProblemContext,
        nodeBudget: Int,
        timeBudgetMs: Long,
    ): SolverResult {
        val startNs = System.nanoTime()
        val deadlineNs = startNs + timeBudgetMs * 1_000_000L

        val replannableAll = context.allTasks
        if (replannableAll.isEmpty()) {
            return SolverResult(
                status = SolveStatus.OPTIMAL_FULL,
                blocks = emptyList(),
                unscheduledTaskIds = emptyList(),
                blockedReasons = emptyMap(),
                objectiveScore = LexicographicScore.ZERO,
                exploredNodes = 0,
                elapsedMs = elapsedMillis(startNs),
            )
        }

        val eligible = context.eligibleTasks
        val windows = context.todayWindows
        if (eligible.isEmpty() || windows.isEmpty() || context.loadCap <= 0) {
            val emptyScore = evaluateSchedule(
                allTasks = replannableAll,
                windowLayouts = emptyArray(),
                windows = windows,
                scarcityBoostByTaskId = context.scarcityBoostByTaskId,
                energyProfile = context.energyProfile,
                stabilityFirst = context.stabilityFirst,
            )
            return SolverResult(
                status = SolveStatus.PROVEN_INFEASIBLE,
                blocks = emptyList(),
                unscheduledTaskIds = replannableAll.map { it.id },
                blockedReasons = context.blockedReasons,
                objectiveScore = emptyScore,
                exploredNodes = 1,
                elapsedMs = elapsedMillis(startNs),
            )
        }

        val n = eligible.size
        val wCount = windows.size
        val taskIndexById = HashMap<String, Int>(n * 2)
        eligible.forEachIndexed { idx, task -> taskIndexById[task.id] = idx }

        val j1Values = DoubleArray(n) { idx ->
            val task = eligible[idx]
            computeTaskJ1(task, context.scarcityBoostByTaskId[task.id] ?: 1.0)
        }

        // Pre-sort task indices by fractional knapsack density (j1 / duration) descending
        val densityOrder = (0 until n).sortedWith(
            compareByDescending<Int> { j1Values[it] / eligible[it].estimatedMinutes.toDouble() }
                .thenByDescending { j1Values[it] }
                .thenBy { it },
        ).toIntArray()

        // Precompute rejected window bitset/boolean table per task
        val rejectedWin = Array(n) { tIdx ->
            val taskId = eligible[tIdx].id
            BooleanArray(wCount) { wIdx ->
                RejectedAssignment(taskId, windows[wIdx].windowId) in context.rejectedPairs
            }
        }

        // Precompute max possible positive J3 per (task, window)
        val maxWindowJ3 = Array(n) { tIdx ->
            val task = eligible[tIdx]
            DoubleArray(wCount) { wIdx ->
                maxPositiveJ3InWindow(task, windows[wIdx], context.energyProfile)
            }
        }

        // Precompute predecessor indices within eligible list (only predecessors inside eligible)
        val predIndices = Array(n) { tIdx ->
            eligible[tIdx].dependsOn.mapNotNull { depId -> taskIndexById[depId] }.toIntArray()
        }
        val fixedDepMinStart = IntArray(n) { tIdx ->
            var maxEnd = 0
            for (depId in eligible[tIdx].dependsOn) {
                val fixedEnd = context.completedDependencyEndMin[depId]
                if (fixedEnd != null && fixedEnd > maxEnd) maxEnd = fixedEnd
            }
            maxEnd
        }

        // Precompute base penalty for already-blocked previous-plan tasks
        val blockedPrevPenalty = replannableAll
            .filter { it.id in context.blockedReasons && it.wasInPreviousPlan }
            .size * 3.0

        // Mutable search state
        val windowEntries = Array(wCount) { mutableListOf<ChunkEntry>() }
        val windowLayouts = arrayOfNulls<WindowLayoutResult>(wCount)
        val windowUsedTaskMinutes = IntArray(wCount)
        val scheduledFlag = BooleanArray(n)
        val taskEndMin = IntArray(n) { -1 }
        val taskMaxJ3Assigned = DoubleArray(n)

        // Best incumbent initialized to empty schedule (or NEG_INFINITY until first leaf)
        var bestScore = LexicographicScore.NEG_INFINITY
        var bestBlocks: List<ScheduledBlock> = emptyList()
        var bestScheduledIds: Set<String> = emptySet()

        var exploredNodes = 0
        var budgetExceeded = false

        fun recordLeaf() {
            val score = evaluateSchedule(
                allTasks = replannableAll,
                windowLayouts = windowLayouts,
                windows = windows,
                scarcityBoostByTaskId = context.scarcityBoostByTaskId,
                energyProfile = context.energyProfile,
                stabilityFirst = context.stabilityFirst,
            )
            if (score > bestScore) {
                bestScore = score
                val blocks = mutableListOf<ScheduledBlock>()
                val schedIds = LinkedHashSet<String>()
                for (w in 0 until wCount) {
                    val layout = windowLayouts[w] ?: continue
                    blocks += layout.blocks
                    layout.blocks.forEach { schedIds += it.taskId }
                }
                blocks.sortWith(compareBy<ScheduledBlock> { it.startMin }.thenBy { it.endMin }.thenBy { it.taskId })
                bestBlocks = blocks
                bestScheduledIds = schedIds
            }
        }

        fun checkBudget(): Boolean {
            if (budgetExceeded) return true
            if (exploredNodes >= nodeBudget || ((exploredNodes and 31) == 0 && System.nanoTime() >= deadlineNs)) {
                budgetExceeded = true
                // Capture current valid partial schedule so timeout never loses incumbent progress
                recordLeaf()
                return true
            }
            return false
        }

        fun totalRemainingWindowMinutes(): Int {
            var sum = 0
            for (w in 0 until wCount) {
                val rem = windows[w].durationMinutes - windowUsedTaskMinutes[w]
                if (rem > 0) sum += rem
            }
            return sum
        }

        fun computeUpperBounds(
            fromIdx: Int,
            currentMinutes: Int,
            currentCost: Double,
            currentSplits: Int,
        ): Pair<Double, Double> {
            val remLoad = context.loadCap - currentMinutes
            val remWinTotal = totalRemainingWindowMinutes()
            var capLeft = minOf(remLoad, remWinTotal)
            if (capLeft <= 0) {
                var assignedJ3 = 0.0
                for (i in 0 until fromIdx) {
                    if (scheduledFlag[i]) assignedJ3 += taskMaxJ3Assigned[i]
                }
                return 0.0 to (assignedJ3 - SPLIT_PENALTY * currentSplits)
            }

            // Determine eligible remaining tasks via forward check
            val canFit = BooleanArray(n)
            val taskBestRemJ3 = DoubleArray(n)
            for (k in fromIdx until n) {
                val t = eligible[k]
                if (t.estimatedMinutes > capLeft) continue
                if (context.budgetRemaining != null && currentCost + t.estimatedCost > context.budgetRemaining + 1e-9) {
                    continue
                }
                // Check dependencies: any already-decided predecessor that was skipped blocks k
                var depOk = true
                for (p in predIndices[k]) {
                    if (p < fromIdx && !scheduledFlag[p]) {
                        depOk = false
                        break
                    }
                }
                if (!depOk) continue

                // Check window capacity availability
                var maxSingleRem = 0
                var sumSplitRem = 0
                var bestPosJ3 = Double.NEGATIVE_INFINITY
                val minChunk = effectiveMinChunk(t)
                for (w in 0 until wCount) {
                    if (rejectedWin[k][w]) continue
                    val rem = windows[w].durationMinutes - windowUsedTaskMinutes[w]
                    if (rem > maxSingleRem) maxSingleRem = rem
                    if (t.splittable && rem >= minChunk) {
                        sumSplitRem += rem
                        if (maxWindowJ3[k][w] > bestPosJ3) bestPosJ3 = maxWindowJ3[k][w]
                    } else if (!t.splittable && rem >= t.estimatedMinutes) {
                        if (maxWindowJ3[k][w] > bestPosJ3) bestPosJ3 = maxWindowJ3[k][w]
                    }
                }
                val fitsSingle = maxSingleRem >= t.estimatedMinutes
                val fitsSplit = t.splittable && t.maxChunks >= 2 &&
                    t.estimatedMinutes >= 2 * minChunk && sumSplitRem >= t.estimatedMinutes
                if (fitsSingle || fitsSplit) {
                    canFit[k] = true
                    val splitDeduct = if (!fitsSingle) SPLIT_PENALTY else 0.0
                    taskBestRemJ3[k] = (if (bestPosJ3.isFinite()) bestPosJ3 else 1.1) - splitDeduct
                }
            }

            // Fractional knapsack upper bound for J1
            var ubJ1 = 0.0
            for (k in densityOrder) {
                if (k < fromIdx || !canFit[k]) continue
                val dur = eligible[k].estimatedMinutes
                if (dur <= capLeft) {
                    ubJ1 += j1Values[k]
                    capLeft -= dur
                    if (capLeft == 0) break
                } else {
                    ubJ1 += j1Values[k] * (capLeft.toDouble() / dur.toDouble())
                    break
                }
            }

            // Admissible J3 upper bound
            var ubJ3 = -SPLIT_PENALTY * currentSplits
            for (i in 0 until fromIdx) {
                if (scheduledFlag[i]) ubJ3 += taskMaxJ3Assigned[i]
            }
            for (k in fromIdx until n) {
                if (canFit[k] && taskBestRemJ3[k] > 0.0) {
                    ubJ3 += taskBestRemJ3[k]
                }
            }
            return ubJ1 to ubJ3
        }

        fun buildCurrentDepMinStarts(): Map<String, Int> {
            val map = HashMap<String, Int>(n)
            for (i in 0 until n) {
                var req = fixedDepMinStart[i]
                for (p in predIndices[i]) {
                    if (scheduledFlag[p] && taskEndMin[p] > req) {
                        req = taskEndMin[p]
                    }
                }
                if (req > 0) map[eligible[i].id] = req
            }
            return map
        }

        fun buildCurrentDependentMaxEnds(): Map<String, Int> {
            // For any task p already placed, if any dependent child c is ALREADY placed,
            // p must finish <= earliest startMin of c.
            // Because we traverse in topological order, no dependent c of p is placed before p;
            // however an unrelated task placed later in p's window could shift p if we don't clamp p.
            val maxEnd = HashMap<String, Int>()
            for (w in 0 until wCount) {
                val layout = windowLayouts[w] ?: continue
                for (block in layout.blocks) {
                    val idx = taskIndexById[block.taskId] ?: continue
                    for (p in predIndices[idx]) {
                        val predId = eligible[p].id
                        val cur = maxEnd[predId]
                        if (cur == null || block.startMin < cur) {
                            maxEnd[predId] = block.startMin
                        }
                    }
                }
            }
            return maxEnd
        }

        fun tryInsertIntoWindow(
            wIdx: Int,
            entry: ChunkEntry,
            depMinStarts: Map<String, Int>,
            depMaxEnds: Map<String, Int>,
        ): WindowLayoutResult? {
            val window = windows[wIdx]
            val existing = windowEntries[wIdx]
            if (windowUsedTaskMinutes[wIdx] + entry.durationMinutes > window.durationMinutes) {
                return null
            }

            var bestLayout: WindowLayoutResult? = null
            var bestLocalJ2 = Double.NEGATIVE_INFINITY
            var bestLocalJ3 = Double.NEGATIVE_INFINITY

            // Try inserting at every position from end to start (handles asymmetric transition buffers!)
            for (pos in existing.size downTo 0) {
                val candidateEntries = ArrayList<ChunkEntry>(existing.size + 1)
                for (i in 0 until pos) candidateEntries += existing[i]
                candidateEntries += entry
                for (i in pos until existing.size) candidateEntries += existing[i]

                val layout = layoutWindow(
                    window = window,
                    entries = candidateEntries,
                    depMinStartByTaskId = depMinStarts,
                    depMaxEndByTaskId = depMaxEnds,
                ) ?: continue

                // Score local layout to prefer zero perturbation + lower slivers + better slot match
                var localJ2 = 0.0
                var localJ3 = -SLIVER_PENALTY * layout.sliverCount
                for (block in layout.blocks) {
                    val t = candidateEntries.first { it.task.id == block.taskId && it.chunkIndex == block.chunkIndex }.task
                    if (t.wasInPreviousPlan && t.previousStartMin != null && block.totalChunks == 1) {
                        localJ2 -= 0.25 * (abs(block.startMin - t.previousStartMin) / 60.0)
                    }
                    localJ3 += blockPositiveJ3(t, block, context.energyProfile)
                }

                if (bestLayout == null ||
                    localJ2 > bestLocalJ2 + LexicographicScore.EPSILON ||
                    (abs(localJ2 - bestLocalJ2) <= LexicographicScore.EPSILON && localJ3 > bestLocalJ3 + LexicographicScore.EPSILON)
                ) {
                    bestLayout = layout
                    bestLocalJ2 = localJ2
                    bestLocalJ3 = localJ3
                }
            }
            return bestLayout
        }

        fun computeJ2PenaltyForSingleTaskPlacement(
            task: PlannerTask,
            window: TimeWindow,
            block: ScheduledBlock,
            isSplit: Boolean,
        ): Double {
            if (!task.wasInPreviousPlan) return 0.0
            val samePlace = !isSplit && isSameWindow(task, window)
            val windowPenalty = if (samePlace) 0.0 else 1.0
            val deltaMin = if (task.previousStartMin != null) abs(block.startMin - task.previousStartMin) else 0
            return windowPenalty + 0.25 * (deltaMin / 60.0)
        }

        fun dfs(
            idx: Int,
            currentJ1: Double,
            currentJ2: Double,
            currentMinutes: Int,
            currentCost: Double,
            currentSplits: Int,
        ) {
            if (checkBudget()) return
            exploredNodes++

            if (idx == n) {
                recordLeaf()
                return
            }

            // Pruning via admissible upper bounds (only when we have an incumbent)
            if (bestScore.j1 > Double.NEGATIVE_INFINITY) {
                val (ubJ1, ubJ3) = computeUpperBounds(idx, currentMinutes, currentCost, currentSplits)
                val maxPossibleJ1 = currentJ1 + ubJ1
                if (!context.stabilityFirst) {
                    if (maxPossibleJ1 < bestScore.j1 - LexicographicScore.EPSILON) return
                    if (abs(maxPossibleJ1 - bestScore.j1) <= LexicographicScore.EPSILON) {
                        if (currentJ2 < bestScore.j2 - LexicographicScore.EPSILON) return
                        if (abs(currentJ2 - bestScore.j2) <= LexicographicScore.EPSILON &&
                            ubJ3 < bestScore.j3 - LexicographicScore.EPSILON
                        ) {
                            return
                        }
                    }
                } else {
                    // Stability-first lexicographic order: (J2, J1, J3)
                    if (currentJ2 < bestScore.j1 - LexicographicScore.EPSILON) return
                    if (abs(currentJ2 - bestScore.j1) <= LexicographicScore.EPSILON &&
                        maxPossibleJ1 < bestScore.j2 - LexicographicScore.EPSILON
                    ) {
                        return
                    }
                }
            }

            val task = eligible[idx]

            // Check H5 dependencies: all predecessors must be scheduled!
            var depsSatisfied = true
            var requiredStartMin = fixedDepMinStart[idx]
            for (p in predIndices[idx]) {
                if (!scheduledFlag[p]) {
                    depsSatisfied = false
                    break
                }
                if (taskEndMin[p] > requiredStartMin) {
                    requiredStartMin = taskEndMin[p]
                }
            }

            val canAffordLoad = currentMinutes + task.estimatedMinutes <= context.loadCap
            val canAffordBudget = context.budgetRemaining == null ||
                currentCost + task.estimatedCost <= context.budgetRemaining + 1e-9

            if (depsSatisfied && canAffordLoad && canAffordBudget) {
                val depMinStarts = buildCurrentDepMinStarts()
                val depMaxEnds = buildCurrentDependentMaxEnds()

                // 1. Single-window placements (ordered: previousWindow first, then best J3 fit)
                val singleWindowOrder = (0 until wCount)
                    .filter { wIdx ->
                        !rejectedWin[idx][wIdx] &&
                            windows[wIdx].endMin >= requiredStartMin + task.estimatedMinutes &&
                            windows[wIdx].durationMinutes - windowUsedTaskMinutes[wIdx] >= task.estimatedMinutes
                    }
                    .sortedWith(
                        compareByDescending<Int> { wIdx ->
                            if (task.wasInPreviousPlan && isSameWindow(task, windows[wIdx])) 1 else 0
                        }.thenByDescending { wIdx ->
                            maxWindowJ3[idx][wIdx]
                        }.thenBy { wIdx ->
                            windows[wIdx].durationMinutes - windowUsedTaskMinutes[wIdx] - task.estimatedMinutes
                        }.thenBy { it },
                    )

                for (wIdx in singleWindowOrder) {
                    if (budgetExceeded) return
                    val entry = ChunkEntry(
                        task = task,
                        durationMinutes = task.estimatedMinutes,
                        chunkIndex = 1,
                        totalChunks = 1,
                    )
                    val newLayout = tryInsertIntoWindow(wIdx, entry, depMinStarts, depMaxEnds) ?: continue
                    val placedBlock = newLayout.blocks.first { it.taskId == task.id }

                    // Save old window state
                    val prevEntries = ArrayList(windowEntries[wIdx])
                    val prevLayout = windowLayouts[wIdx]
                    val prevUsed = windowUsedTaskMinutes[wIdx]

                    // Apply
                    windowEntries[wIdx].clear()
                    windowEntries[wIdx].addAll(newLayout.entries)
                    windowLayouts[wIdx] = newLayout
                    windowUsedTaskMinutes[wIdx] = newLayout.totalTaskMinutes
                    scheduledFlag[idx] = true
                    taskEndMin[idx] = placedBlock.endMin
                    taskMaxJ3Assigned[idx] = maxWindowJ3[idx][wIdx]

                    // Refresh endMin of any shifted tasks in the same window
                    val savedEndMins = saveWindowEndMins(prevEntries, taskIndexById, taskEndMin)
                    updateWindowEndMins(newLayout, taskIndexById, taskEndMin)

                    val j2Step = -computeJ2PenaltyForSingleTaskPlacement(task, windows[wIdx], placedBlock, isSplit = false)
                    dfs(
                        idx = idx + 1,
                        currentJ1 = currentJ1 + j1Values[idx],
                        currentJ2 = currentJ2 + j2Step,
                        currentMinutes = currentMinutes + task.estimatedMinutes,
                        currentCost = currentCost + task.estimatedCost,
                        currentSplits = currentSplits,
                    )

                    // Undo
                    restoreWindowEndMins(savedEndMins, taskEndMin)
                    scheduledFlag[idx] = false
                    taskEndMin[idx] = -1
                    taskMaxJ3Assigned[idx] = 0.0
                    windowEntries[wIdx].clear()
                    windowEntries[wIdx].addAll(prevEntries)
                    windowLayouts[wIdx] = prevLayout
                    windowUsedTaskMinutes[wIdx] = prevUsed
                }

                // 2. Multi-window split placements (H6: only if splittable & feasible chunks >= minChunkMinutes)
                val minChunk = effectiveMinChunk(task)
                if (task.splittable && task.maxChunks >= 2 && task.estimatedMinutes >= 2 * minChunk) {
                    val splitPlans = generateSplitCandidates(
                        task = task,
                        minChunk = minChunk,
                        requiredStartMin = requiredStartMin,
                        windows = windows,
                        windowUsedTaskMinutes = windowUsedTaskMinutes,
                        rejectedWinForTask = rejectedWin[idx],
                        maxWindowJ3ForTask = maxWindowJ3[idx],
                    )
                    for (splitPlan in splitPlans) {
                        if (budgetExceeded) return
                        val kChunks = splitPlan.size

                        // Save state for involved windows
                        val savedWindows = splitPlan.map { (wIdx, _) ->
                            Triple(wIdx, ArrayList(windowEntries[wIdx]), windowLayouts[wIdx])
                        }
                        val savedUsed = splitPlan.map { (wIdx, _) -> wIdx to windowUsedTaskMinutes[wIdx] }
                        val savedEnds = mutableListOf<Pair<Int, Int>>()

                        var allFit = true
                        var maxChunkEnd = -1
                        var firstChunkBlock: ScheduledBlock? = null
                        var weightedMaxJ3 = 0.0
                        var prevChunkEnd = requiredStartMin

                        for (cIdx in 0 until kChunks) {
                            val (wIdx, chunkDur) = splitPlan[cIdx]
                            val chunkEntry = ChunkEntry(
                                task = task,
                                durationMinutes = chunkDur,
                                chunkIndex = cIdx + 1,
                                totalChunks = kChunks,
                            )
                            val chunkDepMin = HashMap(depMinStarts)
                            val curMin = chunkDepMin[task.id] ?: 0
                            if (prevChunkEnd > curMin) chunkDepMin[task.id] = prevChunkEnd

                            val newLayout = tryInsertIntoWindow(wIdx, chunkEntry, chunkDepMin, depMaxEnds)
                            if (newLayout == null) {
                                allFit = false
                                break
                            }
                            val placedBlock = newLayout.blocks.first {
                                it.taskId == task.id && it.chunkIndex == cIdx + 1
                            }
                            savedEnds += saveWindowEndMins(windowEntries[wIdx], taskIndexById, taskEndMin)
                            windowEntries[wIdx].clear()
                            windowEntries[wIdx].addAll(newLayout.entries)
                            windowLayouts[wIdx] = newLayout
                            windowUsedTaskMinutes[wIdx] = newLayout.totalTaskMinutes
                            updateWindowEndMins(newLayout, taskIndexById, taskEndMin)

                            if (cIdx == 0) firstChunkBlock = placedBlock
                            prevChunkEnd = placedBlock.endMin
                            if (placedBlock.endMin > maxChunkEnd) maxChunkEnd = placedBlock.endMin
                            weightedMaxJ3 += maxWindowJ3[idx][wIdx] * (chunkDur.toDouble() / task.estimatedMinutes.toDouble())
                        }

                        if (allFit && firstChunkBlock != null) {
                            scheduledFlag[idx] = true
                            taskEndMin[idx] = maxChunkEnd
                            taskMaxJ3Assigned[idx] = weightedMaxJ3

                            val firstWindow = windows[splitPlan[0].first]
                            val j2Step = -computeJ2PenaltyForSingleTaskPlacement(
                                task = task,
                                window = firstWindow,
                                block = firstChunkBlock,
                                isSplit = true,
                            )

                            dfs(
                                idx = idx + 1,
                                currentJ1 = currentJ1 + j1Values[idx],
                                currentJ2 = currentJ2 + j2Step,
                                currentMinutes = currentMinutes + task.estimatedMinutes,
                                currentCost = currentCost + task.estimatedCost,
                                currentSplits = currentSplits + (kChunks - 1),
                            )
                        }

                        // Undo all involved windows
                        scheduledFlag[idx] = false
                        taskEndMin[idx] = -1
                        taskMaxJ3Assigned[idx] = 0.0
                        for ((wIdx, oldEntries, oldLayout) in savedWindows) {
                            windowEntries[wIdx].clear()
                            windowEntries[wIdx].addAll(oldEntries)
                            windowLayouts[wIdx] = oldLayout
                        }
                        for ((wIdx, oldUsed) in savedUsed) {
                            windowUsedTaskMinutes[wIdx] = oldUsed
                        }
                        restoreWindowEndMins(savedEnds, taskEndMin)
                    }
                }
            }

            // 3. Skip branch (do not schedule task today)
            if (!budgetExceeded) {
                val skipJ2Penalty = if (task.wasInPreviousPlan) -3.0 else 0.0
                dfs(
                    idx = idx + 1,
                    currentJ1 = currentJ1,
                    currentJ2 = currentJ2 + skipJ2Penalty,
                    currentMinutes = currentMinutes,
                    currentCost = currentCost,
                    currentSplits = currentSplits,
                )
            }
        }

        dfs(
            idx = 0,
            currentJ1 = 0.0,
            currentJ2 = -blockedPrevPenalty,
            currentMinutes = 0,
            currentCost = 0.0,
            currentSplits = 0,
        )

        val finalScore = if (bestScore.j1 > Double.NEGATIVE_INFINITY) {
            bestScore
        } else {
            evaluateSchedule(
                allTasks = replannableAll,
                windowLayouts = emptyArray(),
                windows = windows,
                scarcityBoostByTaskId = context.scarcityBoostByTaskId,
                energyProfile = context.energyProfile,
                stabilityFirst = context.stabilityFirst,
            )
        }
        val unscheduledIds = replannableAll
            .filter { it.id !in bestScheduledIds }
            .map { it.id }

        val status = when {
            budgetExceeded -> SolveStatus.FEASIBLE_TIMEOUT
            bestBlocks.isEmpty() -> SolveStatus.PROVEN_INFEASIBLE
            unscheduledIds.isEmpty() -> SolveStatus.OPTIMAL_FULL
            else -> SolveStatus.OPTIMAL_PARTIAL
        }

        return SolverResult(
            status = status,
            blocks = bestBlocks,
            unscheduledTaskIds = unscheduledIds,
            blockedReasons = context.blockedReasons,
            objectiveScore = finalScore,
            exploredNodes = exploredNodes,
            elapsedMs = elapsedMillis(startNs),
        )
    }

    internal fun checkHealthSafetyBlock(
        task: PlannerTask,
        safetyGate: PlannerSafetyGate,
        cautionMode: Boolean,
    ): String? {
        if (cautionMode && task.intensityLevel == TaskIntensity.VIGOROUS) {
            return "谨慎/恢复模式禁排高强度任务"
        }
        val hitTag = task.healthContraindicationTags.firstOrNull { it in safetyGate.contraindicatedTags }
        if (hitTag != null) {
            return "与健康禁忌标签「$hitTag」冲突"
        }
        if (safetyGate.healthConstraintsText.isNotEmpty()) {
            val normalized = safetyGate.healthConstraintsText.joinToString(" ").lowercase()
            if ("requires_medical_clearance" in task.healthContraindicationTags) {
                return "存在健康约束，需先经专业人员确认"
            }
            val isHighIntensity = task.intensityLevel == TaskIntensity.VIGOROUS ||
                "high_intensity" in task.healthContraindicationTags
            if (isHighIntensity && HIGH_INTENSITY_BLOCKERS.any(normalized::contains)) {
                return "与已记录的避免剧烈运动健康约束冲突"
            }
            if ("fasting" in task.healthContraindicationTags && FASTING_BLOCKERS.any(normalized::contains)) {
                return "与已记录的禁食相关健康约束冲突"
            }
        }
        return null
    }

    internal fun priorityWeight(priority: Int): Double = when (priority.coerceIn(1, 5)) {
        1 -> 1.0
        2 -> 2.0
        3 -> 3.5
        4 -> 5.5
        else -> 8.0
    }

    internal fun deadlineBoost(deadlineDayOffset: Int?): Double = when {
        deadlineDayOffset == null -> 1.00
        deadlineDayOffset <= 0 -> 1.50
        deadlineDayOffset == 1 -> 1.25
        deadlineDayOffset == 2 -> 1.10
        else -> 1.00
    }

    fun postponeBoost(postponeCount: Int): Double =
        minOf(MAX_POSTPONE_MULTIPLIER, 1.0 + 0.1 * postponeCount.coerceAtLeast(0))

    internal fun computeTaskJ1(
        task: PlannerTask,
        scarcityBoost: Double,
    ): Double = priorityWeight(task.priority) *
        scarcityBoost.coerceAtLeast(1.0) *
        deadlineBoost(task.deadlineDayOffset) *
        postponeBoost(task.postponeCount)

    fun effectiveMinChunk(task: PlannerTask): Int =
        task.minChunkMinutes.coerceAtLeast(15).coerceAtMost(task.estimatedMinutes)

    internal fun isSameWindow(task: PlannerTask, window: TimeWindow): Boolean {
        if (task.previousWindowId != null && task.previousWindowId == window.windowId) return true
        val prevStart = task.previousStartMin ?: return false
        return prevStart >= window.startMin && prevStart + task.estimatedMinutes <= window.endMin
    }

    internal fun blockPositiveJ3(
        task: PlannerTask,
        block: ScheduledBlock,
        energyProfile: EnergyProfile,
    ): Double {
        val weight = block.durationMinutes.toDouble() / task.estimatedMinutes.toDouble()
        val energyFit = (1.0 - abs(task.energyDemand.numericLevel() - energyProfile.levelAt(block.startMin)))
            .coerceIn(0.0, 1.0)
        val prefMatch = when (task.preferredSlot) {
            SlotPreference.ANY -> 0.5
            else -> if (SlotPreference.fromMinuteOfDay(block.startMin) == task.preferredSlot) 1.0 else 0.0
        }
        return (0.6 * energyFit + 0.5 * prefMatch) * weight
    }

    internal fun maxPositiveJ3InWindow(
        task: PlannerTask,
        window: TimeWindow,
        energyProfile: EnergyProfile,
    ): Double {
        val startSlot = SlotPreference.fromMinuteOfDay(window.startMin)
        val endSlot = SlotPreference.fromMinuteOfDay((window.endMin - 1).coerceAtLeast(window.startMin))
        val candidateMinutes = buildList {
            add(window.startMin)
            if (startSlot != endSlot) {
                if (window.startMin < 12 * 60 && window.endMin > 12 * 60) add(12 * 60)
                if (window.startMin < 18 * 60 && window.endMin > 18 * 60) add(18 * 60)
            }
        }
        var best = 0.0
        for (minute in candidateMinutes) {
            val energyFit = (1.0 - abs(task.energyDemand.numericLevel() - energyProfile.levelAt(minute)))
                .coerceIn(0.0, 1.0)
            val prefMatch = when (task.preferredSlot) {
                SlotPreference.ANY -> 0.5
                else -> if (SlotPreference.fromMinuteOfDay(minute) == task.preferredSlot) 1.0 else 0.0
            }
            val score = 0.6 * energyFit + 0.5 * prefMatch
            if (score > best) best = score
        }
        return best
    }

    internal fun layoutWindow(
        window: TimeWindow,
        entries: List<ChunkEntry>,
        depMinStartByTaskId: Map<String, Int>,
        depMaxEndByTaskId: Map<String, Int>,
    ): WindowLayoutResult? {
        val m = entries.size
        if (m == 0) {
            return WindowLayoutResult(emptyList(), emptyList(), 0, 0)
        }

        val es = IntArray(m)
        val ls = IntArray(m)
        val durs = IntArray(m) { entries[it].durationMinutes }
        val maxEndLimits = IntArray(m) { k ->
            minOf(window.endMin, depMaxEndByTaskId[entries[k].task.id] ?: window.endMin)
        }

        // Pass 1: forward earliest start
        for (k in 0 until m) {
            val depMin = depMinStartByTaskId[entries[k].task.id] ?: window.startMin
            val prevConstraint = if (k == 0) {
                window.startMin
            } else {
                es[k - 1] + durs[k - 1] + TransitionBufferPolicy.bufferMinutes(entries[k - 1].task, entries[k].task)
            }
            es[k] = maxOf(window.startMin, depMin, prevConstraint)
            if (es[k] + durs[k] > maxEndLimits[k]) return null
        }

        // Pass 2: backward latest start
        ls[m - 1] = maxEndLimits[m - 1] - durs[m - 1]
        if (ls[m - 1] < es[m - 1]) return null
        for (k in m - 2 downTo 0) {
            val nextLimit = ls[k + 1] -
                TransitionBufferPolicy.bufferMinutes(entries[k].task, entries[k + 1].task) -
                durs[k]
            val ownLimit = maxEndLimits[k] - durs[k]
            ls[k] = minOf(ownLimit, nextLimit)
            if (ls[k] < es[k]) return null
        }

        // Pass 3: anchor previously confirmed single-block tasks as close as possible to previousStartMin
        val starts = IntArray(m)
        val ends = IntArray(m)
        for (k in 0 until m) {
            val low = if (k == 0) {
                es[0]
            } else {
                maxOf(es[k], ends[k - 1] + TransitionBufferPolicy.bufferMinutes(entries[k - 1].task, entries[k].task))
            }
            val high = ls[k]
            if (low > high) return null

            val task = entries[k].task
            val chosenStart = if (task.wasInPreviousPlan && task.previousStartMin != null && entries[k].totalChunks == 1) {
                task.previousStartMin.coerceIn(low, high)
            } else {
                low
            }
            starts[k] = chosenStart
            ends[k] = chosenStart + durs[k]
        }

        // Compute slivers (< 25 min unused gaps inside this occupied window)
        var slivers = 0
        val headGap = starts[0] - window.startMin
        if (headGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++
        for (k in 0 until m - 1) {
            val buf = TransitionBufferPolicy.bufferMinutes(entries[k].task, entries[k + 1].task)
            val unusedMidGap = (starts[k + 1] - ends[k]) - buf
            if (unusedMidGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++
        }
        val tailGap = window.endMin - ends[m - 1]
        if (tailGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++

        val blocks = ArrayList<ScheduledBlock>(m)
        var totalDur = 0
        for (k in 0 until m) {
            val e = entries[k]
            totalDur += durs[k]
            blocks += ScheduledBlock(
                taskId = e.task.id,
                commitmentId = e.task.commitmentId,
                title = e.task.title,
                domain = e.task.domain,
                windowId = window.windowId,
                logicalDate = window.logicalDate,
                startMin = starts[k],
                endMin = ends[k],
                chunkIndex = e.chunkIndex,
                totalChunks = e.totalChunks,
            )
        }

        return WindowLayoutResult(
            entries = entries,
            blocks = blocks,
            totalTaskMinutes = totalDur,
            sliverCount = slivers,
        )
    }

    internal fun evaluateSchedule(
        allTasks: List<PlannerTask>,
        windowLayouts: Array<WindowLayoutResult?>,
        windows: List<TimeWindow>,
        scarcityBoostByTaskId: Map<String, Double>,
        energyProfile: EnergyProfile,
        stabilityFirst: Boolean = false,
    ): LexicographicScore {
        val windowById = windows.associateBy { it.windowId }
        val blocksByTaskId = HashMap<String, MutableList<ScheduledBlock>>()
        var totalSlivers = 0

        for (layout in windowLayouts) {
            if (layout == null) continue
            totalSlivers += layout.sliverCount
            for (block in layout.blocks) {
                blocksByTaskId.getOrPut(block.taskId) { mutableListOf() }.add(block)
            }
        }

        var j1 = 0.0
        var j2 = 0.0
        var j3 = -SLIVER_PENALTY * totalSlivers

        for (task in allTasks) {
            val taskBlocks = blocksByTaskId[task.id]?.sortedBy { it.startMin }
            if (taskBlocks.isNullOrEmpty()) {
                if (task.wasInPreviousPlan) {
                    j2 -= 3.0
                }
            } else {
                j1 += computeTaskJ1(task, scarcityBoostByTaskId[task.id] ?: 1.0)
                if (task.wasInPreviousPlan) {
                    val first = taskBlocks.first()
                    val firstWindow = windowById[first.windowId]
                    val sameWindow = taskBlocks.size == 1 && firstWindow != null && isSameWindow(task, firstWindow)
                    val windowChangePenalty = if (sameWindow) 0.0 else 1.0
                    val deltaMin = if (task.previousStartMin != null) abs(first.startMin - task.previousStartMin) else 0
                    j2 -= (windowChangePenalty + 0.25 * (deltaMin / 60.0))
                }
                for (block in taskBlocks) {
                    j3 += blockPositiveJ3(task, block, energyProfile)
                }
                if (taskBlocks.size > 1) {
                    j3 -= SPLIT_PENALTY * (taskBlocks.size - 1)
                }
            }
        }

        return if (!stabilityFirst) {
            LexicographicScore(j1, j2, j3)
        } else {
            // Re-order priority to (J2, J1, J3) when explicitly solving a stability-first trade-off
            LexicographicScore(j2, j1, j3)
        }
    }

    internal fun generateSplitCandidates(
        task: PlannerTask,
        minChunk: Int,
        requiredStartMin: Int,
        windows: List<TimeWindow>,
        windowUsedTaskMinutes: IntArray,
        rejectedWinForTask: BooleanArray,
        maxWindowJ3ForTask: DoubleArray,
    ): List<List<Pair<Int, Int>>> {
        val dur = task.estimatedMinutes
        val usableWindows = (0 until windows.size).filter { wIdx ->
            !rejectedWinForTask[wIdx] &&
                windows[wIdx].endMin - maxOf(windows[wIdx].startMin, requiredStartMin) >= minChunk &&
                windows[wIdx].durationMinutes - windowUsedTaskMinutes[wIdx] >= minChunk
        }
        if (usableWindows.size < 2) return emptyList()

        val candidates = mutableListOf<Pair<Double, List<Pair<Int, Int>>>>()

        // 2-chunk splits across chronological window pairs (w1 < w2)
        for (i in 0 until usableWindows.size) {
            val w1 = usableWindows[i]
            val rem1 = minOf(
                windows[w1].durationMinutes - windowUsedTaskMinutes[w1],
                windows[w1].endMin - maxOf(windows[w1].startMin, requiredStartMin),
            )
            if (rem1 < minChunk) continue
            for (j in i + 1 until usableWindows.size) {
                val w2 = usableWindows[j]
                val rem2 = windows[w2].durationMinutes - windowUsedTaskMinutes[w2]
                if (rem2 < minChunk) continue

                val lo1 = maxOf(minChunk, dur - rem2)
                val hi1 = minOf(rem1, dur - minChunk)
                if (lo1 > hi1) continue

                val balanced = ((dur / 2) / 5 * 5).coerceIn(lo1, hi1)
                val splitFirstSizes = linkedSetOf(balanced, hi1, lo1)
                for (d1 in splitFirstSizes) {
                    val d2 = dur - d1
                    if (d1 >= minChunk && d2 >= minChunk && d1 <= rem1 && d2 <= rem2) {
                        val estJ3 = maxWindowJ3ForTask[w1] * (d1.toDouble() / dur) +
                            maxWindowJ3ForTask[w2] * (d2.toDouble() / dur)
                        candidates += estJ3 to listOf(w1 to d1, w2 to d2)
                    }
                }
            }
        }

        // 3-chunk splits if maxChunks >= 3 and dur >= 3 * minChunk
        if (task.maxChunks >= 3 && dur >= 3 * minChunk && usableWindows.size >= 3) {
            var tripleAdded = 0
            outer@ for (i in 0 until usableWindows.size) {
                val w1 = usableWindows[i]
                val rem1 = minOf(
                    windows[w1].durationMinutes - windowUsedTaskMinutes[w1],
                    windows[w1].endMin - maxOf(windows[w1].startMin, requiredStartMin),
                )
                if (rem1 < minChunk) continue
                for (j in i + 1 until usableWindows.size) {
                    val w2 = usableWindows[j]
                    val rem2 = windows[w2].durationMinutes - windowUsedTaskMinutes[w2]
                    if (rem2 < minChunk) continue
                    for (k in j + 1 until usableWindows.size) {
                        val w3 = usableWindows[k]
                        val rem3 = windows[w3].durationMinutes - windowUsedTaskMinutes[w3]
                        if (rem3 < minChunk) continue
                        if (rem1 + rem2 + rem3 < dur) continue

                        val d1 = minOf(rem1, maxOf(minChunk, dur - rem2 - rem3))
                        val remainingAfter1 = dur - d1
                        val d2 = minOf(rem2, maxOf(minChunk, remainingAfter1 - rem3))
                        val d3 = dur - d1 - d2
                        if (d1 >= minChunk && d2 >= minChunk && d3 >= minChunk &&
                            d1 <= rem1 && d2 <= rem2 && d3 <= rem3
                        ) {
                            val estJ3 = (
                                maxWindowJ3ForTask[w1] * d1 +
                                    maxWindowJ3ForTask[w2] * d2 +
                                    maxWindowJ3ForTask[w3] * d3
                                ) / dur.toDouble() - SPLIT_PENALTY
                            candidates += estJ3 to listOf(w1 to d1, w2 to d2, w3 to d3)
                            tripleAdded++
                            if (tripleAdded >= 8) break@outer
                        }
                    }
                }
            }
        }

        return candidates
            .sortedByDescending { it.first }
            .map { it.second }
    }

    private fun topologicalFilterAndOrder(
        tasks: List<PlannerTask>,
        taskById: Map<String, PlannerTask>,
        completedDependencyEndMin: Map<String, Int>,
        windows: List<TimeWindow>,
        rejectedPairs: Set<RejectedAssignment>,
        scarcityBoostByTaskId: Map<String, Double>,
    ): Pair<List<PlannerTask>, Map<String, String>> {
        val blocked = LinkedHashMap<String, String>()
        val validIds = LinkedHashSet<String>(tasks.map { it.id })

        // Iteratively remove tasks whose dependency is missing or already blocked
        var changed = true
        while (changed) {
            changed = false
            val iter = validIds.iterator()
            while (iter.hasNext()) {
                val id = iter.next()
                val task = taskById.getValue(id)
                val missingDep = task.dependsOn.firstOrNull { depId ->
                    depId !in validIds && depId !in completedDependencyEndMin
                }
                if (missingDep != null) {
                    iter.remove()
                    blocked[id] = "前置依赖「$missingDep」不可用或已被阻断"
                    changed = true
                }
            }
        }

        // Kahn's topological sort with MRV + non-splittable + value tie-breaking
        val inDegree = HashMap<String, Int>(validIds.size * 2)
        val dependents = HashMap<String, MutableList<String>>(validIds.size * 2)
        for (id in validIds) {
            inDegree[id] = 0
            dependents[id] = mutableListOf()
        }
        for (id in validIds) {
            val task = taskById.getValue(id)
            for (depId in task.dependsOn.distinct()) {
                if (depId in validIds) {
                    inDegree[id] = (inDegree[id] ?: 0) + 1
                    dependents.getValue(depId).add(id)
                }
            }
        }

        // Compute MRV metric (number of feasible single windows) & J1 value
        val mrvScore = HashMap<String, Int>(validIds.size * 2)
        val j1Score = HashMap<String, Double>(validIds.size * 2)
        for (id in validIds) {
            val task = taskById.getValue(id)
            val fitWindows = windows.count { w ->
                w.durationMinutes >= task.estimatedMinutes &&
                    RejectedAssignment(task.id, w.windowId) !in rejectedPairs
            }
            mrvScore[id] = fitWindows
            j1Score[id] = computeTaskJ1(task, scarcityBoostByTaskId[id] ?: 1.0)
        }

        val ready = validIds.filter { (inDegree[it] ?: 0) == 0 }.toMutableList()
        val ordered = ArrayList<PlannerTask>(validIds.size)

        while (ready.isNotEmpty()) {
            ready.sortWith(
                compareBy<String> { taskById.getValue(it).splittable }
                    .thenBy { mrvScore[it] ?: Int.MAX_VALUE }
                    .thenByDescending { j1Score[it] ?: 0.0 }
                    .thenByDescending { taskById.getValue(it).estimatedMinutes }
                    .thenBy { it },
            )
            val nextId = ready.removeAt(0)
            ordered += taskById.getValue(nextId)
            for (childId in dependents.getValue(nextId)) {
                val deg = (inDegree[childId] ?: 1) - 1
                inDegree[childId] = deg
                if (deg == 0) ready += childId
            }
        }

        // Any remaining validId was part of (or downstream of) a dependency cycle
        if (ordered.size < validIds.size) {
            val orderedSet = ordered.map { it.id }.toSet()
            for (id in validIds) {
                if (id !in orderedSet) {
                    blocked[id] = "存在循环依赖，无法满足前置顺序约束"
                }
            }
        }

        return ordered to blocked
    }

    private fun saveWindowEndMins(
        entries: List<ChunkEntry>,
        taskIndexById: Map<String, Int>,
        taskEndMin: IntArray,
    ): List<Pair<Int, Int>> = entries.mapNotNull { entry ->
        val tIdx = taskIndexById[entry.task.id] ?: return@mapNotNull null
        tIdx to taskEndMin[tIdx]
    }

    private fun updateWindowEndMins(
        layout: WindowLayoutResult,
        taskIndexById: Map<String, Int>,
        taskEndMin: IntArray,
    ) {
        for (block in layout.blocks) {
            val tIdx = taskIndexById[block.taskId] ?: continue
            if (block.chunkIndex == block.totalChunks) {
                taskEndMin[tIdx] = block.endMin
            }
        }
    }

    private fun restoreWindowEndMins(
        saved: List<Pair<Int, Int>>,
        taskEndMin: IntArray,
    ) {
        for ((tIdx, oldEnd) in saved) {
            taskEndMin[tIdx] = oldEnd
        }
    }

    private fun elapsedMillis(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
}
