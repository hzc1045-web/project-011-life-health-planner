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
        val durArr = IntArray(n) { eligible[it].estimatedMinutes }
        val costArr = DoubleArray(n) { eligible[it].estimatedCost }
        val wasPrevArr = BooleanArray(n) { eligible[it].wasInPreviousPlan }
        val prevStartArr = IntArray(n) { eligible[it].previousStartMin ?: -1 }
        val splittableArr = BooleanArray(n) { eligible[it].splittable }
        val minChunkArr = IntArray(n) { effectiveMinChunk(eligible[it]) }
        val maxChunksArr = IntArray(n) { eligible[it].maxChunks }
        val energyDemandVal = DoubleArray(n) { eligible[it].energyDemand.numericLevel() }
        val prefSlotArr = Array(n) { eligible[it].preferredSlot }

        val winStartArr = IntArray(wCount) { windows[it].startMin }
        val winEndArr = IntArray(wCount) { windows[it].endMin }
        val winDurArr = IntArray(wCount) { windows[it].durationMinutes }

        // Precompute exact pairwise transition buffers once (zero string/enum calls inside DFS)
        val bufferMatrix = IntArray(n * n)
        for (a in 0 until n) {
            val ta = eligible[a]
            val rowOff = a * n
            for (b in 0 until n) {
                bufferMatrix[rowOff + b] = TransitionBufferPolicy.bufferMinutes(ta, eligible[b])
            }
        }

        // Pre-sort task indices by fractional knapsack density (j1 / duration) descending
        val densityOrder = (0 until n).sortedWith(
            compareByDescending<Int> { j1Values[it] / durArr[it].toDouble() }
                .thenByDescending { j1Values[it] }
                .thenBy { it },
        ).toIntArray()

        // Precompute rejected window table and same-window flags per (task, window)
        val rejectedWin = Array(n) { tIdx ->
            val taskId = eligible[tIdx].id
            BooleanArray(wCount) { wIdx ->
                RejectedAssignment(taskId, windows[wIdx].windowId) in context.rejectedPairs
            }
        }
        val sameWindowMat = Array(n) { tIdx ->
            val task = eligible[tIdx]
            BooleanArray(wCount) { wIdx -> isSameWindow(task, windows[wIdx]) }
        }

        // Precompute max possible positive J3 per (task, window)
        val maxWindowJ3 = Array(n) { tIdx ->
            val task = eligible[tIdx]
            DoubleArray(wCount) { wIdx ->
                maxPositiveJ3InWindow(task, windows[wIdx], context.energyProfile)
            }
        }

        // Precompute predecessor & successor indices within eligible list
        val predIndices = Array(n) { tIdx ->
            eligible[tIdx].dependsOn.mapNotNull { depId -> taskIndexById[depId] }.toIntArray()
        }
        val succBuilders = Array(n) { mutableListOf<Int>() }
        for (tIdx in 0 until n) {
            for (p in predIndices[tIdx]) {
                succBuilders[p].add(tIdx)
            }
        }
        val succIndices = Array(n) { succBuilders[it].toIntArray() }
        val fixedDepMinStart = IntArray(n) { tIdx ->
            var maxEnd = 0
            for (depId in eligible[tIdx].dependsOn) {
                val fixedEnd = context.completedDependencyEndMin[depId]
                if (fixedEnd != null && fixedEnd > maxEnd) maxEnd = fixedEnd
            }
            maxEnd
        }
        val hasAnyDeps = predIndices.any { it.isNotEmpty() } || fixedDepMinStart.any { it > 0 }
        val hasAnyPrevTasks = wasPrevArr.any { it }

        // Precompute base penalty for already-blocked previous-plan tasks
        val blockedPrevPenalty = replannableAll
            .filter { it.id in context.blockedReasons && it.wasInPreviousPlan }
            .size * 3.0

        val budgetLimit = context.budgetRemaining
        val energyProfile = context.energyProfile

        // Primitive zero-allocation search state per window
        val maxWinSlots = n + 2
        val winCount = IntArray(wCount)
        val winTaskIdx = Array(wCount) { IntArray(maxWinSlots) }
        val winDur = Array(wCount) { IntArray(maxWinSlots) }
        val winChunkIdx = Array(wCount) { IntArray(maxWinSlots) }
        val winTotalChunks = Array(wCount) { IntArray(maxWinSlots) }
        val winStarts = Array(wCount) { IntArray(maxWinSlots) }
        val winEnds = Array(wCount) { IntArray(maxWinSlots) }
        val winSlivers = IntArray(wCount)
        val winPosJ3 = DoubleArray(wCount)
        val windowUsedTaskMinutes = IntArray(wCount)

        val scheduledFlag = BooleanArray(n)
        val taskEndMin = IntArray(n) { -1 }
        val taskFirstStart = IntArray(n) { -1 }
        val taskMaxJ3Assigned = DoubleArray(n)

        // Reusable scratch buffers (zero heap allocations inside hot loops)
        val canFit = BooleanArray(n)
        val taskBestRemJ3 = DoubleArray(n)
        val fitDensityIdx = IntArray(n)
        val fitJ3Idx = IntArray(n)
        val depMinStartBuf = IntArray(n)
        val depMaxEndBuf = IntArray(n)

        val candT = IntArray(maxWinSlots)
        val candD = IntArray(maxWinSlots)
        val candCI = IntArray(maxWinSlots)
        val candTC = IntArray(maxWinSlots)
        val esBuf = IntArray(maxWinSlots)
        val lsBuf = IntArray(maxWinSlots)
        val stBuf = IntArray(maxWinSlots)
        val enBuf = IntArray(maxWinSlots)
        val maxEndBuf = IntArray(maxWinSlots)

        val bestCandT = IntArray(maxWinSlots)
        val bestCandD = IntArray(maxWinSlots)
        val bestCandCI = IntArray(maxWinSlots)
        val bestCandTC = IntArray(maxWinSlots)
        val bestCandSt = IntArray(maxWinSlots)
        val bestCandEn = IntArray(maxWinSlots)

        // Per-depth save buffers for single-window undo and split undo (max depth <= n)
        val singleWinOrderByDepth = Array(n) { IntArray(wCount) }
        val singleWinScoreByDepth = Array(n) { DoubleArray(wCount) }
        val singleSaveT = Array(n) { IntArray(maxWinSlots) }
        val singleSaveD = Array(n) { IntArray(maxWinSlots) }
        val singleSaveCI = Array(n) { IntArray(maxWinSlots) }
        val singleSaveTC = Array(n) { IntArray(maxWinSlots) }
        val singleSaveSt = Array(n) { IntArray(maxWinSlots) }
        val singleSaveEn = Array(n) { IntArray(maxWinSlots) }
        val singleSaveTaskEnd = Array(n) { IntArray(maxWinSlots) }
        val singleSaveTaskFirstStart = Array(n) { IntArray(maxWinSlots) }

        val leafFirstStart = IntArray(n)
        val leafFirstWin = IntArray(n)
        val leafChunkCount = IntArray(n)

        // Best incumbent initialized to NEG_INFINITY until first leaf
        var bestScore = LexicographicScore.NEG_INFINITY
        var bestBlocks: List<ScheduledBlock> = emptyList()
        var bestScheduledIds: Set<String> = emptySet()

        var exploredNodes = 0
        var budgetExceeded = false
        var totalRemainingWinMin = 0
        for (w in 0 until wCount) totalRemainingWinMin += winDurArr[w]

        fun blockPosJ3Fast(tIdx: Int, startMin: Int, chunkDur: Int): Double {
            val weight = chunkDur.toDouble() / durArr[tIdx].toDouble()
            val energyFit = (1.0 - abs(energyDemandVal[tIdx] - energyProfile.levelAt(startMin)))
                .coerceIn(0.0, 1.0)
            val pref = prefSlotArr[tIdx]
            val prefMatch = when (pref) {
                SlotPreference.ANY -> 0.5
                else -> if (SlotPreference.fromMinuteOfDay(startMin) == pref) 1.0 else 0.0
            }
            return (0.6 * energyFit + 0.5 * prefMatch) * weight
        }

        fun evaluateCurrentFast(): LexicographicScore {
            var totalSlivers = 0
            var totalPosJ3 = 0.0
            for (i in 0 until n) {
                leafFirstStart[i] = Int.MAX_VALUE
                leafFirstWin[i] = -1
                leafChunkCount[i] = 0
            }
            for (w in 0 until wCount) {
                val cnt = winCount[w]
                if (cnt == 0) continue
                totalSlivers += winSlivers[w]
                totalPosJ3 += winPosJ3[w]
                val wT = winTaskIdx[w]
                val wSt = winStarts[w]
                for (k in 0 until cnt) {
                    val t = wT[k]
                    leafChunkCount[t]++
                    val s = wSt[k]
                    if (s < leafFirstStart[t]) {
                        leafFirstStart[t] = s
                        leafFirstWin[t] = w
                    }
                }
            }

            var j1 = 0.0
            var j2 = -blockedPrevPenalty
            var j3 = totalPosJ3 - SLIVER_PENALTY * totalSlivers

            for (i in 0 until n) {
                val chunks = leafChunkCount[i]
                if (chunks == 0) {
                    if (wasPrevArr[i]) j2 -= 3.0
                } else {
                    j1 += j1Values[i]
                    if (wasPrevArr[i]) {
                        val fw = leafFirstWin[i]
                        val sameWin = chunks == 1 && fw >= 0 && sameWindowMat[i][fw]
                        val windowPenalty = if (sameWin) 0.0 else 1.0
                        val ps = prevStartArr[i]
                        val deltaMin = if (ps >= 0) abs(leafFirstStart[i] - ps) else 0
                        j2 -= (windowPenalty + 0.25 * (deltaMin / 60.0))
                    }
                    if (chunks > 1) {
                        j3 -= SPLIT_PENALTY * (chunks - 1)
                    }
                }
            }

            return if (!context.stabilityFirst) {
                LexicographicScore(j1, j2, j3)
            } else {
                LexicographicScore(j2, j1, j3)
            }
        }

        fun recordLeaf() {
            val score = evaluateCurrentFast()
            if (score > bestScore) {
                bestScore = score
                val blocks = ArrayList<ScheduledBlock>(n + 2)
                val schedIds = LinkedHashSet<String>(n * 2)
                for (w in 0 until wCount) {
                    val cnt = winCount[w]
                    if (cnt == 0) continue
                    val window = windows[w]
                    val wT = winTaskIdx[w]
                    val wSt = winStarts[w]
                    val wEn = winEnds[w]
                    val wCI = winChunkIdx[w]
                    val wTC = winTotalChunks[w]
                    for (k in 0 until cnt) {
                        val t = eligible[wT[k]]
                        schedIds += t.id
                        blocks += ScheduledBlock(
                            taskId = t.id,
                            commitmentId = t.commitmentId,
                            title = t.title,
                            domain = t.domain,
                            windowId = window.windowId,
                            logicalDate = window.logicalDate,
                            startMin = wSt[k],
                            endMin = wEn[k],
                            chunkIndex = wCI[k],
                            totalChunks = wTC[k],
                        )
                    }
                }
                blocks.sortWith(compareBy<ScheduledBlock> { it.startMin }.thenBy { it.endMin }.thenBy { it.taskId })
                bestBlocks = blocks
                bestScheduledIds = schedIds
            }
        }

        fun checkBudget(): Boolean {
            if (budgetExceeded) return true
            if (exploredNodes >= nodeBudget || ((exploredNodes and 63) == 0 && System.nanoTime() >= deadlineNs)) {
                budgetExceeded = true
                recordLeaf()
                return true
            }
            return false
        }

        // Exact 0/1 discrete knapsack over fitDensityIdx[0 until fitCount] for tight admissible J1 bound
        fun exactKnapsackJ1(
            fitCount: Int,
            cap: Int,
            remBudget: Double,
        ): Double {
            if (fitCount == 0 || cap <= 0) return 0.0
            var bestVal = 0.0
            fun ksDfs(pos: Int, accVal: Double, remCap: Int, remBud: Double) {
                if (accVal > bestVal) bestVal = accVal
                if (pos == fitCount || remCap <= 0) return
                // Fractional upper bound from pos onward
                var fracUb = accVal
                var c = remCap
                for (p in pos until fitCount) {
                    val t = fitDensityIdx[p]
                    val d = durArr[t]
                    if (budgetLimit != null && costArr[t] > remBud + 1e-9) continue
                    if (d <= c) {
                        fracUb += j1Values[t]
                        c -= d
                        if (c == 0) break
                    } else {
                        fracUb += j1Values[t] * (c.toDouble() / d.toDouble())
                        break
                    }
                }
                if (fracUb <= bestVal + LexicographicScore.EPSILON) return

                val t = fitDensityIdx[pos]
                val d = durArr[t]
                val cost = costArr[t]
                if (d <= remCap && (budgetLimit == null || cost <= remBud + 1e-9)) {
                    ksDfs(pos + 1, accVal + j1Values[t], remCap - d, remBud - cost)
                }
                ksDfs(pos + 1, accVal, remCap, remBud)
            }
            ksDfs(0, 0.0, cap, remBudget)
            return bestVal
        }

        // Fractional knapsack upper bound for remaining positive J3 respecting capLeft
        fun computeUpperBoundJ3(
            fromIdx: Int,
            fitCount: Int,
            capLeft: Int,
            currentSplits: Int,
        ): Double {
            var ubJ3 = -SPLIT_PENALTY * currentSplits
            for (i in 0 until fromIdx) {
                if (scheduledFlag[i]) ubJ3 += taskMaxJ3Assigned[i]
            }
            if (fitCount == 0 || capLeft <= 0) return ubJ3
            var j3Count = 0
            for (p in 0 until fitCount) {
                val t = fitDensityIdx[p]
                if (taskBestRemJ3[t] > 0.0) {
                    fitJ3Idx[j3Count++] = t
                }
            }
            if (j3Count == 0) return ubJ3
            // Insertion sort tiny array by positive J3 / dur descending
            for (i in 1 until j3Count) {
                val key = fitJ3Idx[i]
                val keyDens = taskBestRemJ3[key] / durArr[key].toDouble()
                var j = i - 1
                while (j >= 0 && (taskBestRemJ3[fitJ3Idx[j]] / durArr[fitJ3Idx[j]].toDouble()) < keyDens) {
                    fitJ3Idx[j + 1] = fitJ3Idx[j]
                    j--
                }
                fitJ3Idx[j + 1] = key
            }
            var rem = capLeft
            for (i in 0 until j3Count) {
                val t = fitJ3Idx[i]
                val d = durArr[t]
                if (d <= rem) {
                    ubJ3 += taskBestRemJ3[t]
                    rem -= d
                    if (rem == 0) break
                } else {
                    ubJ3 += taskBestRemJ3[t] * (rem.toDouble() / d.toDouble())
                    break
                }
            }
            return ubJ3
        }

        fun shouldPruneNode(
            fromIdx: Int,
            currentJ1: Double,
            currentJ2: Double,
            currentMinutes: Int,
            currentCost: Double,
            currentSplits: Int,
            extraSplits: Int = 0,
            extraJ2Penalty: Double = 0.0,
        ): Boolean {
            if (bestScore.j1 <= Double.NEGATIVE_INFINITY) return false
            val remLoad = context.loadCap - currentMinutes
            val capLeft = minOf(remLoad, totalRemainingWinMin)
            val remBudget = if (budgetLimit != null) budgetLimit - currentCost else Double.POSITIVE_INFINITY

            var fitCount = 0
            var sumFitDur = 0
            var sumFitCost = 0.0
            var sumFitJ1 = 0.0
            var guaranteedRemJ2Penalty = 0.0

            if (capLeft > 0) {
                for (k in fromIdx until n) {
                    canFit[k] = false
                    val dur = durArr[k]
                    if (dur > capLeft) {
                        if (wasPrevArr[k]) guaranteedRemJ2Penalty += 3.0
                        continue
                    }
                    if (budgetLimit != null && costArr[k] > remBudget + 1e-9) {
                        if (wasPrevArr[k]) guaranteedRemJ2Penalty += 3.0
                        continue
                    }
                    if (hasAnyDeps) {
                        var depOk = true
                        for (p in predIndices[k]) {
                            if (p < fromIdx && !scheduledFlag[p]) {
                                depOk = false
                                break
                            }
                        }
                        if (!depOk) {
                            if (wasPrevArr[k]) guaranteedRemJ2Penalty += 3.0
                            continue
                        }
                    }

                    var maxSingleRem = 0
                    var sumSplitRem = 0
                    var bestPosJ3 = Double.NEGATIVE_INFINITY
                    var sameWinCanFit = false
                    val isSplit = splittableArr[k]
                    val minChunk = minChunkArr[k]
                    val rej = rejectedWin[k]
                    val mJ3 = maxWindowJ3[k]
                    val sameW = sameWindowMat[k]
                    val isPrev = wasPrevArr[k]

                    for (w in 0 until wCount) {
                        if (rej[w]) continue
                        val rem = winDurArr[w] - windowUsedTaskMinutes[w]
                        if (rem > maxSingleRem) maxSingleRem = rem
                        if (rem >= dur) {
                            if (isPrev && sameW[w]) sameWinCanFit = true
                            if (mJ3[w] > bestPosJ3) bestPosJ3 = mJ3[w]
                        } else if (isSplit && rem >= minChunk) {
                            if (mJ3[w] > bestPosJ3) bestPosJ3 = mJ3[w]
                        }
                        if (isSplit && rem >= minChunk) {
                            sumSplitRem += rem
                        }
                    }
                    val fitsSingle = maxSingleRem >= dur
                    val fitsSplit = isSplit && maxChunksArr[k] >= 2 &&
                        dur >= 2 * minChunk && sumSplitRem >= dur
                    if (fitsSingle || fitsSplit) {
                        canFit[k] = true
                        sumFitDur += dur
                        sumFitCost += costArr[k]
                        sumFitJ1 += j1Values[k]
                        val splitDeduct = if (!fitsSingle) SPLIT_PENALTY else 0.0
                        taskBestRemJ3[k] = (if (bestPosJ3.isFinite()) bestPosJ3 else 1.1) - splitDeduct
                        if (isPrev && !sameWinCanFit) {
                            guaranteedRemJ2Penalty += 1.0
                        }
                    } else if (isPrev) {
                        guaranteedRemJ2Penalty += 3.0
                    }
                }
                for (k in densityOrder) {
                    if (k >= fromIdx && canFit[k]) {
                        fitDensityIdx[fitCount++] = k
                    }
                }
            } else if (hasAnyPrevTasks) {
                for (k in fromIdx until n) {
                    if (wasPrevArr[k]) guaranteedRemJ2Penalty += 3.0
                }
            }

            val ubJ1 = when {
                fitCount == 0 -> 0.0
                sumFitDur <= capLeft && (budgetLimit == null || sumFitCost <= remBudget + 1e-9) -> sumFitJ1
                fitCount <= 12 -> exactKnapsackJ1(fitCount, capLeft, remBudget)
                else -> {
                    var frac = 0.0
                    var c = capLeft
                    for (p in 0 until fitCount) {
                        val k = fitDensityIdx[p]
                        val d = durArr[k]
                        if (d <= c) {
                            frac += j1Values[k]
                            c -= d
                            if (c == 0) break
                        } else {
                            frac += j1Values[k] * (c.toDouble() / d.toDouble())
                            break
                        }
                    }
                    frac
                }
            }

            val maxPossibleJ1 = currentJ1 + ubJ1
            val ubJ2 = currentJ2 - guaranteedRemJ2Penalty - extraJ2Penalty

            if (!context.stabilityFirst) {
                if (maxPossibleJ1 < bestScore.j1 - LexicographicScore.EPSILON) return true
                if (abs(maxPossibleJ1 - bestScore.j1) <= LexicographicScore.EPSILON) {
                    if (ubJ2 < bestScore.j2 - LexicographicScore.EPSILON) return true
                    if (abs(ubJ2 - bestScore.j2) <= LexicographicScore.EPSILON) {
                        val ubJ3 = computeUpperBoundJ3(fromIdx, fitCount, capLeft, currentSplits + extraSplits)
                        if (ubJ3 < bestScore.j3 - LexicographicScore.EPSILON) return true
                    }
                }
            } else {
                if (ubJ2 < bestScore.j1 - LexicographicScore.EPSILON) return true
                if (abs(ubJ2 - bestScore.j1) <= LexicographicScore.EPSILON &&
                    maxPossibleJ1 < bestScore.j2 - LexicographicScore.EPSILON
                ) {
                    return true
                }
            }
            return false
        }

        fun refreshDepBoundsForWindow(wIdx: Int, extraTaskIdx: Int, extraMinStart: Int) {
            if (!hasAnyDeps) return
            val wT = winTaskIdx[wIdx]
            val cnt = winCount[wIdx]
            // Populate depMinStartBuf & depMaxEndBuf only for tasks present in window wIdx plus extraTaskIdx
            fun computeBoundsFor(t: Int) {
                var minS = fixedDepMinStart[t]
                for (p in predIndices[t]) {
                    if (scheduledFlag[p] && taskEndMin[p] > minS) {
                        minS = taskEndMin[p]
                    }
                }
                depMinStartBuf[t] = minS
                var maxE = MINUTES_PER_DAY
                for (c in succIndices[t]) {
                    if (scheduledFlag[c] && taskFirstStart[c] >= 0 && taskFirstStart[c] < maxE) {
                        maxE = taskFirstStart[c]
                    }
                }
                depMaxEndBuf[t] = maxE
            }
            for (k in 0 until cnt) computeBoundsFor(wT[k])
            computeBoundsFor(extraTaskIdx)
            if (extraMinStart > depMinStartBuf[extraTaskIdx]) {
                depMinStartBuf[extraTaskIdx] = extraMinStart
            }
        }

        var lastInsertSlivers = 0
        var lastInsertPosJ3 = 0.0
        var lastInsertPlacedStart = 0
        var lastInsertPlacedEnd = 0

        /**
         * Zero-allocation window insertion test: evaluates every insertion position and stores
         * the winning layout in `bestCand*` scratch arrays + `lastInsert*` scalars.
         * Returns `true` if a feasible layout exists.
         */
        fun tryInsertIntoWindowFast(
            wIdx: Int,
            tIdx: Int,
            dur: Int,
            chunkIndex: Int,
            totalChunks: Int,
            extraMinStart: Int,
        ): Boolean {
            val wStart = winStartArr[wIdx]
            val wEnd = winEndArr[wIdx]
            val oldLen = winCount[wIdx]
            if (windowUsedTaskMinutes[wIdx] + dur > winDurArr[wIdx]) return false

            if (hasAnyDeps) {
                refreshDepBoundsForWindow(wIdx, tIdx, extraMinStart)
            }

            // Ultra-fast empty-window path (single chunk, no loops)
            if (oldLen == 0) {
                val depMin = if (hasAnyDeps) depMinStartBuf[tIdx] else extraMinStart
                val low = maxOf(wStart, depMin)
                val maxEnd = if (hasAnyDeps) minOf(wEnd, depMaxEndBuf[tIdx]) else wEnd
                val high = maxEnd - dur
                if (low > high) return false

                val ps = prevStartArr[tIdx]
                val chosenStart = if (wasPrevArr[tIdx] && ps >= 0 && totalChunks == 1) {
                    ps.coerceIn(low, high)
                } else {
                    low
                }
                val chosenEnd = chosenStart + dur
                var slivers = 0
                val headGap = chosenStart - wStart
                if (headGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++
                val tailGap = wEnd - chosenEnd
                if (tailGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++

                bestCandT[0] = tIdx
                bestCandD[0] = dur
                bestCandCI[0] = chunkIndex
                bestCandTC[0] = totalChunks
                bestCandSt[0] = chosenStart
                bestCandEn[0] = chosenEnd
                lastInsertSlivers = slivers
                lastInsertPosJ3 = blockPosJ3Fast(tIdx, chosenStart, dur)
                lastInsertPlacedStart = chosenStart
                lastInsertPlacedEnd = chosenEnd
                return true
            }

            val m = oldLen + 1
            val wT = winTaskIdx[wIdx]
            val wD = winDur[wIdx]
            val wCI = winChunkIdx[wIdx]
            val wTC = winTotalChunks[wIdx]

            var found = false
            var bestLocalJ2 = Double.NEGATIVE_INFINITY
            var bestLocalJ3 = Double.NEGATIVE_INFINITY

            for (pos in oldLen downTo 0) {
                var dst = 0
                for (i in 0 until pos) {
                    candT[dst] = wT[i]
                    candD[dst] = wD[i]
                    candCI[dst] = wCI[i]
                    candTC[dst] = wTC[i]
                    dst++
                }
                candT[dst] = tIdx
                candD[dst] = dur
                candCI[dst] = chunkIndex
                candTC[dst] = totalChunks
                dst++
                for (i in pos until oldLen) {
                    candT[dst] = wT[i]
                    candD[dst] = wD[i]
                    candCI[dst] = wCI[i]
                    candTC[dst] = wTC[i]
                    dst++
                }

                // Pass 1: forward earliest start
                var feasible = true
                for (k in 0 until m) {
                    val ct = candT[k]
                    val limit = if (hasAnyDeps) minOf(wEnd, depMaxEndBuf[ct]) else wEnd
                    maxEndBuf[k] = limit
                    val depMin = when {
                        hasAnyDeps -> depMinStartBuf[ct]
                        k == pos -> extraMinStart
                        else -> wStart
                    }
                    val prevC = if (k == 0) {
                        wStart
                    } else {
                        esBuf[k - 1] + candD[k - 1] + bufferMatrix[candT[k - 1] * n + ct]
                    }
                    val earliest = maxOf(wStart, depMin, prevC)
                    if (earliest + candD[k] > limit) {
                        feasible = false
                        break
                    }
                    esBuf[k] = earliest
                }
                if (!feasible) continue

                // Pass 2: backward latest start
                lsBuf[m - 1] = maxEndBuf[m - 1] - candD[m - 1]
                if (lsBuf[m - 1] < esBuf[m - 1]) continue
                for (k in m - 2 downTo 0) {
                    val nextLimit = lsBuf[k + 1] - bufferMatrix[candT[k] * n + candT[k + 1]] - candD[k]
                    val ownLimit = maxEndBuf[k] - candD[k]
                    val latest = minOf(ownLimit, nextLimit)
                    if (latest < esBuf[k]) {
                        feasible = false
                        break
                    }
                    lsBuf[k] = latest
                }
                if (!feasible) continue

                // Pass 3: anchor previously confirmed single-block tasks
                for (k in 0 until m) {
                    val low = if (k == 0) {
                        esBuf[0]
                    } else {
                        maxOf(esBuf[k], enBuf[k - 1] + bufferMatrix[candT[k - 1] * n + candT[k]])
                    }
                    val high = lsBuf[k]
                    if (low > high) {
                        feasible = false
                        break
                    }
                    val ct = candT[k]
                    val ps = prevStartArr[ct]
                    val chosen = if (wasPrevArr[ct] && ps >= 0 && candTC[k] == 1) {
                        ps.coerceIn(low, high)
                    } else {
                        low
                    }
                    stBuf[k] = chosen
                    enBuf[k] = chosen + candD[k]
                }
                if (!feasible) continue

                // Slivers + local score
                var slivers = 0
                val headGap = stBuf[0] - wStart
                if (headGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++
                for (k in 0 until m - 1) {
                    val buf = bufferMatrix[candT[k] * n + candT[k + 1]]
                    val midGap = (stBuf[k + 1] - enBuf[k]) - buf
                    if (midGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++
                }
                val tailGap = wEnd - enBuf[m - 1]
                if (tailGap in 1 until SLIVER_THRESHOLD_MINUTES) slivers++

                var localJ2 = 0.0
                var localPosJ3 = 0.0
                for (k in 0 until m) {
                    val ct = candT[k]
                    val ps = prevStartArr[ct]
                    if (wasPrevArr[ct] && ps >= 0 && candTC[k] == 1) {
                        localJ2 -= 0.25 * (abs(stBuf[k] - ps) / 60.0)
                    }
                    localPosJ3 += blockPosJ3Fast(ct, stBuf[k], candD[k])
                }
                val localJ3 = localPosJ3 - SLIVER_PENALTY * slivers

                if (!found ||
                    localJ2 > bestLocalJ2 + LexicographicScore.EPSILON ||
                    (abs(localJ2 - bestLocalJ2) <= LexicographicScore.EPSILON && localJ3 > bestLocalJ3 + LexicographicScore.EPSILON)
                ) {
                    found = true
                    bestLocalJ2 = localJ2
                    bestLocalJ3 = localJ3
                    lastInsertSlivers = slivers
                    lastInsertPosJ3 = localPosJ3
                    lastInsertPlacedStart = stBuf[pos]
                    lastInsertPlacedEnd = enBuf[pos]
                    for (k in 0 until m) {
                        bestCandT[k] = candT[k]
                        bestCandD[k] = candD[k]
                        bestCandCI[k] = candCI[k]
                        bestCandTC[k] = candTC[k]
                        bestCandSt[k] = stBuf[k]
                        bestCandEn[k] = enBuf[k]
                    }
                }
            }
            return found
        }

        fun applyBestCandToWindow(wIdx: Int, newLen: Int, addedDur: Int) {
            val wT = winTaskIdx[wIdx]
            val wD = winDur[wIdx]
            val wCI = winChunkIdx[wIdx]
            val wTC = winTotalChunks[wIdx]
            val wSt = winStarts[wIdx]
            val wEn = winEnds[wIdx]
            for (k in 0 until newLen) {
                val t = bestCandT[k]
                wT[k] = t
                wD[k] = bestCandD[k]
                wCI[k] = bestCandCI[k]
                wTC[k] = bestCandTC[k]
                wSt[k] = bestCandSt[k]
                wEn[k] = bestCandEn[k]
                if (bestCandCI[k] == bestCandTC[k]) {
                    taskEndMin[t] = bestCandEn[k]
                }
                if (bestCandCI[k] == 1) {
                    taskFirstStart[t] = bestCandSt[k]
                }
            }
            winCount[wIdx] = newLen
            winSlivers[wIdx] = lastInsertSlivers
            winPosJ3[wIdx] = lastInsertPosJ3
            windowUsedTaskMinutes[wIdx] += addedDur
            totalRemainingWinMin -= addedDur
        }

        fun computeJ2PenaltyFast(tIdx: Int, wIdx: Int, startMin: Int, isSplit: Boolean): Double {
            if (!wasPrevArr[tIdx]) return 0.0
            val samePlace = !isSplit && sameWindowMat[tIdx][wIdx]
            val windowPenalty = if (samePlace) 0.0 else 1.0
            val ps = prevStartArr[tIdx]
            val deltaMin = if (ps >= 0) abs(startMin - ps) else 0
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

            if (shouldPruneNode(idx, currentJ1, currentJ2, currentMinutes, currentCost, currentSplits)) {
                return
            }

            val dur = durArr[idx]
            val cost = costArr[idx]

            // Check H5 dependencies: all predecessors must be scheduled
            var depsSatisfied = true
            var requiredStartMin = fixedDepMinStart[idx]
            if (hasAnyDeps) {
                for (p in predIndices[idx]) {
                    if (!scheduledFlag[p]) {
                        depsSatisfied = false
                        break
                    }
                    if (taskEndMin[p] > requiredStartMin) {
                        requiredStartMin = taskEndMin[p]
                    }
                }
            }

            val canAffordLoad = currentMinutes + dur <= context.loadCap
            val canAffordBudget = budgetLimit == null || currentCost + cost <= budgetLimit + 1e-9

            if (depsSatisfied && canAffordLoad && canAffordBudget) {
                // 1. Single-window placements (zero-allocation in-place insertion sort)
                val orderArr = singleWinOrderByDepth[idx]
                val scoreArr = singleWinScoreByDepth[idx]
                var candWinCount = 0
                val rej = rejectedWin[idx]
                val sameW = sameWindowMat[idx]
                val mJ3 = maxWindowJ3[idx]
                val isPrev = wasPrevArr[idx]
                for (wIdx in 0 until wCount) {
                    if (rej[wIdx]) continue
                    val rem = winDurArr[wIdx] - windowUsedTaskMinutes[wIdx]
                    if (rem < dur || winEndArr[wIdx] < requiredStartMin + dur) continue
                    val prevBonus = if (isPrev && sameW[wIdx]) 100.0 else 0.0
                    val tightness = (rem - dur) * 1e-5
                    val keyScore = prevBonus + mJ3[wIdx] - tightness
                    var pos = candWinCount
                    while (pos > 0 && scoreArr[pos - 1] < keyScore) {
                        orderArr[pos] = orderArr[pos - 1]
                        scoreArr[pos] = scoreArr[pos - 1]
                        pos--
                    }
                    orderArr[pos] = wIdx
                    scoreArr[pos] = keyScore
                    candWinCount++
                }

                val saveT = singleSaveT[idx]
                val saveD = singleSaveD[idx]
                val saveCI = singleSaveCI[idx]
                val saveTC = singleSaveTC[idx]
                val saveSt = singleSaveSt[idx]
                val saveEn = singleSaveEn[idx]
                val saveTEnd = singleSaveTaskEnd[idx]
                val saveTFirst = singleSaveTaskFirstStart[idx]

                var placedSingleMaxJ3 = Double.NEGATIVE_INFINITY

                for (c in 0 until candWinCount) {
                    if (budgetExceeded) return
                    val wIdx = orderArr[c]
                    if (!tryInsertIntoWindowFast(wIdx, idx, dur, 1, 1, requiredStartMin)) continue

                    val placedStart = lastInsertPlacedStart
                    val placedEnd = lastInsertPlacedEnd
                    if (mJ3[wIdx] > placedSingleMaxJ3) placedSingleMaxJ3 = mJ3[wIdx]

                    // Save old window state into depth-indexed primitive arrays
                    val oldLen = winCount[wIdx]
                    val oldSlivers = winSlivers[wIdx]
                    val oldPosJ3 = winPosJ3[wIdx]
                    val wT = winTaskIdx[wIdx]
                    val wD = winDur[wIdx]
                    val wCI = winChunkIdx[wIdx]
                    val wTC = winTotalChunks[wIdx]
                    val wSt = winStarts[wIdx]
                    val wEn = winEnds[wIdx]
                    for (k in 0 until oldLen) {
                        val ot = wT[k]
                        saveT[k] = ot
                        saveD[k] = wD[k]
                        saveCI[k] = wCI[k]
                        saveTC[k] = wTC[k]
                        saveSt[k] = wSt[k]
                        saveEn[k] = wEn[k]
                        saveTEnd[k] = taskEndMin[ot]
                        saveTFirst[k] = taskFirstStart[ot]
                    }

                    // Apply
                    applyBestCandToWindow(wIdx, oldLen + 1, dur)
                    scheduledFlag[idx] = true
                    taskEndMin[idx] = placedEnd
                    taskFirstStart[idx] = placedStart
                    taskMaxJ3Assigned[idx] = mJ3[wIdx]

                    val j2Step = -computeJ2PenaltyFast(idx, wIdx, placedStart, isSplit = false)
                    dfs(
                        idx = idx + 1,
                        currentJ1 = currentJ1 + j1Values[idx],
                        currentJ2 = currentJ2 + j2Step,
                        currentMinutes = currentMinutes + dur,
                        currentCost = currentCost + cost,
                        currentSplits = currentSplits,
                    )

                    // Undo
                    scheduledFlag[idx] = false
                    taskEndMin[idx] = -1
                    taskFirstStart[idx] = -1
                    taskMaxJ3Assigned[idx] = 0.0
                    for (k in 0 until oldLen) {
                        val ot = saveT[k]
                        wT[k] = ot
                        wD[k] = saveD[k]
                        wCI[k] = saveCI[k]
                        wTC[k] = saveTC[k]
                        wSt[k] = saveSt[k]
                        wEn[k] = saveEn[k]
                        taskEndMin[ot] = saveTEnd[k]
                        taskFirstStart[ot] = saveTFirst[k]
                    }
                    winCount[wIdx] = oldLen
                    winSlivers[wIdx] = oldSlivers
                    winPosJ3[wIdx] = oldPosJ3
                    windowUsedTaskMinutes[wIdx] -= dur
                    totalRemainingWinMin += dur
                }

                // 2. Multi-window split placements (H6: only if splittable & feasible chunks >= minChunkMinutes)
                val minChunk = minChunkArr[idx]
                if (!budgetExceeded &&
                    splittableArr[idx] &&
                    maxChunksArr[idx] >= 2 &&
                    dur >= 2 * minChunk
                ) {
                    // Skip splitting when adding a split is already provably pruned or strictly dominated at leaf
                    val extraSplitsForBound = if (placedSingleMaxJ3.isFinite()) 1 else 0
                    val leafSingleDominates = idx == n - 1 && !hasAnyPrevTasks && placedSingleMaxJ3.isFinite() && run {
                        var maxAvailJ3 = Double.NEGATIVE_INFINITY
                        for (w in 0 until wCount) {
                            if (!rej[w] && winDurArr[w] - windowUsedTaskMinutes[w] >= minChunk && mJ3[w] > maxAvailJ3) {
                                maxAvailJ3 = mJ3[w]
                            }
                        }
                        maxAvailJ3 - SPLIT_PENALTY + 2.0 * SLIVER_PENALTY <= placedSingleMaxJ3 - LexicographicScore.EPSILON
                    }
                    if (!leafSingleDominates &&
                        !shouldPruneNode(
                            fromIdx = idx,
                            currentJ1 = currentJ1,
                            currentJ2 = currentJ2,
                            currentMinutes = currentMinutes,
                            currentCost = currentCost,
                            currentSplits = currentSplits,
                            extraSplits = extraSplitsForBound,
                            extraJ2Penalty = 0.0,
                        )
                    ) {
                        val splitPlans = generateSplitCandidates(
                            task = eligible[idx],
                            minChunk = minChunk,
                            requiredStartMin = requiredStartMin,
                            windows = windows,
                            windowUsedTaskMinutes = windowUsedTaskMinutes,
                            rejectedWinForTask = rej,
                            maxWindowJ3ForTask = mJ3,
                        )
                        for (splitPlan in splitPlans) {
                            if (budgetExceeded) return
                            val kChunks = splitPlan.size
                            val savedWins = IntArray(kChunks)
                            val savedLens = IntArray(kChunks)
                            val savedSlivs = IntArray(kChunks)
                            val savedPosJ3s = DoubleArray(kChunks)
                            val savedDursAdded = IntArray(kChunks)
                            val savedWinT = Array(kChunks) { IntArray(0) }
                            val savedWinD = Array(kChunks) { IntArray(0) }
                            val savedWinCI = Array(kChunks) { IntArray(0) }
                            val savedWinTC = Array(kChunks) { IntArray(0) }
                            val savedWinSt = Array(kChunks) { IntArray(0) }
                            val savedWinEn = Array(kChunks) { IntArray(0) }
                            val savedWinTEnd = Array(kChunks) { IntArray(0) }
                            val savedWinTFirst = Array(kChunks) { IntArray(0) }

                            var appliedChunks = 0
                            var allFit = true
                            var maxChunkEnd = -1
                            var firstChunkStart = -1
                            var weightedMaxJ3 = 0.0
                            var prevChunkEnd = requiredStartMin

                            for (cIdx in 0 until kChunks) {
                                val (wIdx, chunkDur) = splitPlan[cIdx]
                                if (!tryInsertIntoWindowFast(wIdx, idx, chunkDur, cIdx + 1, kChunks, prevChunkEnd)) {
                                    allFit = false
                                    break
                                }
                                val oldLen = winCount[wIdx]
                                savedWins[cIdx] = wIdx
                                savedLens[cIdx] = oldLen
                                savedSlivs[cIdx] = winSlivers[wIdx]
                                savedPosJ3s[cIdx] = winPosJ3[wIdx]
                                savedDursAdded[cIdx] = chunkDur
                                if (oldLen > 0) {
                                    val wT = winTaskIdx[wIdx]
                                    savedWinT[cIdx] = wT.copyOf(oldLen)
                                    savedWinD[cIdx] = winDur[wIdx].copyOf(oldLen)
                                    savedWinCI[cIdx] = winChunkIdx[wIdx].copyOf(oldLen)
                                    savedWinTC[cIdx] = winTotalChunks[wIdx].copyOf(oldLen)
                                    savedWinSt[cIdx] = winStarts[wIdx].copyOf(oldLen)
                                    savedWinEn[cIdx] = winEnds[wIdx].copyOf(oldLen)
                                    savedWinTEnd[cIdx] = IntArray(oldLen) { taskEndMin[wT[it]] }
                                    savedWinTFirst[cIdx] = IntArray(oldLen) { taskFirstStart[wT[it]] }
                                }
                                applyBestCandToWindow(wIdx, oldLen + 1, chunkDur)
                                appliedChunks++

                                if (cIdx == 0) firstChunkStart = lastInsertPlacedStart
                                prevChunkEnd = lastInsertPlacedEnd
                                if (lastInsertPlacedEnd > maxChunkEnd) maxChunkEnd = lastInsertPlacedEnd
                                weightedMaxJ3 += mJ3[wIdx] * (chunkDur.toDouble() / dur.toDouble())
                            }

                            if (allFit && firstChunkStart >= 0) {
                                scheduledFlag[idx] = true
                                taskEndMin[idx] = maxChunkEnd
                                taskFirstStart[idx] = firstChunkStart
                                taskMaxJ3Assigned[idx] = weightedMaxJ3

                                val j2Step = -computeJ2PenaltyFast(idx, splitPlan[0].first, firstChunkStart, isSplit = true)
                                dfs(
                                    idx = idx + 1,
                                    currentJ1 = currentJ1 + j1Values[idx],
                                    currentJ2 = currentJ2 + j2Step,
                                    currentMinutes = currentMinutes + dur,
                                    currentCost = currentCost + cost,
                                    currentSplits = currentSplits + (kChunks - 1),
                                )
                            }

                            // Undo all applied chunks in reverse order
                            scheduledFlag[idx] = false
                            taskEndMin[idx] = -1
                            taskFirstStart[idx] = -1
                            taskMaxJ3Assigned[idx] = 0.0
                            for (cIdx in appliedChunks - 1 downTo 0) {
                                val wIdx = savedWins[cIdx]
                                val oldLen = savedLens[cIdx]
                                val wT = winTaskIdx[wIdx]
                                val wD = winDur[wIdx]
                                val wCI = winChunkIdx[wIdx]
                                val wTC = winTotalChunks[wIdx]
                                val wSt = winStarts[wIdx]
                                val wEn = winEnds[wIdx]
                                for (k in 0 until oldLen) {
                                    val ot = savedWinT[cIdx][k]
                                    wT[k] = ot
                                    wD[k] = savedWinD[cIdx][k]
                                    wCI[k] = savedWinCI[cIdx][k]
                                    wTC[k] = savedWinTC[cIdx][k]
                                    wSt[k] = savedWinSt[cIdx][k]
                                    wEn[k] = savedWinEn[cIdx][k]
                                    taskEndMin[ot] = savedWinTEnd[cIdx][k]
                                    taskFirstStart[ot] = savedWinTFirst[cIdx][k]
                                }
                                winCount[wIdx] = oldLen
                                winSlivers[wIdx] = savedSlivs[cIdx]
                                winPosJ3[wIdx] = savedPosJ3s[cIdx]
                                windowUsedTaskMinutes[wIdx] -= savedDursAdded[cIdx]
                                totalRemainingWinMin += savedDursAdded[cIdx]
                            }
                        }
                    }
                }
            }

            // 3. Skip branch (do not schedule task today)
            if (!budgetExceeded) {
                val skipJ2Penalty = if (wasPrevArr[idx]) -3.0 else 0.0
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
                    .thenBy { if ((mrvScore[it] ?: Int.MAX_VALUE) <= 1) 0 else 1 }
                    .thenByDescending { j1Score[it] ?: 0.0 }
                    .thenBy { mrvScore[it] ?: Int.MAX_VALUE }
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

    private fun elapsedMillis(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
}
