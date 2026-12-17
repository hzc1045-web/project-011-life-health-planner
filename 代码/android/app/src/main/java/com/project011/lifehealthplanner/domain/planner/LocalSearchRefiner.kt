package com.project011.lifehealthplanner.domain.planner

object LocalSearchRefiner {
    const val DEFAULT_TIME_BUDGET_MS: Long = 20L

    private data class AssignmentState(
        val taskAssignments: LinkedHashMap<String, List<Pair<Int, Int>>>, // taskId -> [(windowIdx, dur)]
        val blocks: List<ScheduledBlock>,
        val score: LexicographicScore,
    )

    fun improve(
        initial: SolverResult,
        tasks: List<PlannerTask>,
        todayWindows: List<TimeWindow>,
        loadCap: Int,
        budgetRemaining: Double? = null,
        rejectedPairs: Set<RejectedAssignment> = emptySet(),
        safetyGate: PlannerSafetyGate = PlannerSafetyGate(),
        cautionMode: Boolean = safetyGate.level == PlannerRiskLevel.CAUTION,
        scarcityBoostByTaskId: Map<String, Double> = emptyMap(),
        energyProfile: EnergyProfile = EnergyProfile.DEFAULT,
        completedDependencyEndMin: Map<String, Int> = emptyMap(),
        stabilityFirst: Boolean = false,
        timeBudgetMs: Long = DEFAULT_TIME_BUDGET_MS,
    ): SolverResult {
        val context = BoundedBnBSolver.prepareContext(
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
        return improvePrepared(initial, context, timeBudgetMs)
    }

    internal fun improvePrepared(
        initial: SolverResult,
        context: SolverProblemContext,
        timeBudgetMs: Long = DEFAULT_TIME_BUDGET_MS,
    ): SolverResult {
        val startNs = System.nanoTime()
        val deadlineNs = startNs + timeBudgetMs.coerceAtLeast(1L) * 1_000_000L
        val windows = context.todayWindows
        val eligible = context.eligibleTasks
        if (windows.isEmpty() || eligible.isEmpty() || context.loadCap <= 0) {
            return initial
        }

        val windowIndexById = HashMap<String, Int>(windows.size * 2)
        windows.forEachIndexed { idx, w -> windowIndexById[w.windowId] = idx }
        val eligibleById = eligible.associateBy { it.id }

        // Extract initial assignment map from initial.blocks
        val initMap = LinkedHashMap<String, List<Pair<Int, Int>>>()
        initial.blocks
            .groupBy { it.taskId }
            .forEach { (taskId, taskBlocks) ->
                if (taskId in eligibleById) {
                    val pairs = taskBlocks
                        .sortedBy { it.chunkIndex }
                        .mapNotNull { blk ->
                            val wIdx = windowIndexById[blk.windowId] ?: return@mapNotNull null
                            wIdx to blk.durationMinutes
                        }
                    if (pairs.isNotEmpty()) {
                        initMap[taskId] = pairs
                    }
                }
            }

        var current = evaluateAssignments(initMap, context)
            ?: AssignmentState(LinkedHashMap(), initial.blocks, initial.objectiveScore)
        if (initial.objectiveScore > current.score) {
            current = AssignmentState(initMap, initial.blocks, initial.objectiveScore)
        }

        val eligibleByValueDesc = eligible.sortedWith(
            compareByDescending<PlannerTask> {
                BoundedBnBSolver.computeTaskJ1(it, context.scarcityBoostByTaskId[it.id] ?: 1.0)
            }.thenBy { it.id },
        )

        var improved = true
        while (improved && System.nanoTime() < deadlineNs) {
            improved = false

            // Operator 1: Direct insert of unscheduled tasks (single-window or 2-window split)
            for (task in eligibleByValueDesc) {
                if (System.nanoTime() >= deadlineNs) break
                if (task.id in current.taskAssignments) continue
                val bestInsertion = findBestPlacementForTask(task, current.taskAssignments, context, deadlineNs)
                if (bestInsertion != null && bestInsertion.score > current.score) {
                    current = bestInsertion
                    improved = true
                }
            }
            if (System.nanoTime() >= deadlineNs) break

            // Operator 2: 1-Move (relocate a scheduled task to another window or unsplit it)
            val scheduledIds = current.taskAssignments.keys.toList()
            for (taskId in scheduledIds) {
                if (System.nanoTime() >= deadlineNs) break
                val task = eligibleById[taskId] ?: continue
                val withoutTask = LinkedHashMap(current.taskAssignments)
                withoutTask.remove(taskId)
                val candidate = findBestPlacementForTask(task, withoutTask, context, deadlineNs)
                if (candidate != null && candidate.score > current.score) {
                    current = candidate
                    improved = true
                }
            }
            if (System.nanoTime() >= deadlineNs) break

            // Operator 3: 1-Swap-In (evict one lower-value task OR move it aside to insert an unscheduled task)
            val unscheduled = eligibleByValueDesc.filter { it.id !in current.taskAssignments }
            for (u in unscheduled) {
                if (System.nanoTime() >= deadlineNs) break
                val scheduledNow = current.taskAssignments.keys.toList()
                for (victimId in scheduledNow) {
                    if (System.nanoTime() >= deadlineNs) break
                    val victim = eligibleById[victimId] ?: continue

                    // 3a: Try replacing victim with u
                    val withoutVictim = LinkedHashMap(current.taskAssignments)
                    withoutVictim.remove(victimId)
                    val replaced = findBestPlacementForTask(u, withoutVictim, context, deadlineNs)
                    if (replaced != null && replaced.score > current.score) {
                        current = replaced
                        improved = true
                        break
                    }

                    // 3b: Try moving victim to another window and placing u in victim's old spot
                    if (replaced != null) {
                        val movedBoth = findBestPlacementForTask(victim, replaced.taskAssignments, context, deadlineNs)
                        if (movedBoth != null && movedBoth.score > current.score) {
                            current = movedBoth
                            improved = true
                            break
                        }
                    }
                }
            }
            if (System.nanoTime() >= deadlineNs) break

            // Operator 4: 2-Swap between pairs of single-window scheduled tasks in different windows
            val singleTasks = current.taskAssignments.entries
                .filter { it.value.size == 1 }
                .map { it.key to it.value[0].first }
            swapLoop@ for (i in 0 until singleTasks.size) {
                if (System.nanoTime() >= deadlineNs) break
                val (idA, winA) = singleTasks[i]
                val taskA = eligibleById[idA] ?: continue
                for (j in i + 1 until singleTasks.size) {
                    if (System.nanoTime() >= deadlineNs) break
                    val (idB, winB) = singleTasks[j]
                    if (winA == winB) continue
                    val taskB = eligibleById[idB] ?: continue

                    if (RejectedAssignment(idA, windows[winB].windowId) in context.rejectedPairs) continue
                    if (RejectedAssignment(idB, windows[winA].windowId) in context.rejectedPairs) continue

                    val swapped = LinkedHashMap(current.taskAssignments)
                    swapped[idA] = listOf(winB to taskA.estimatedMinutes)
                    swapped[idB] = listOf(winA to taskB.estimatedMinutes)
                    val eval = evaluateAssignments(swapped, context)
                    if (eval != null && eval.score > current.score) {
                        current = eval
                        improved = true
                        break@swapLoop
                    }
                }
            }
        }

        val addedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        val scheduledSet = current.blocks.map { it.taskId }.toSet()
        val unscheduledIds = context.allTasks
            .filter { it.id !in scheduledSet }
            .map { it.id }

        return initial.copy(
            // Keep honest status (never upgrade FEASIBLE_TIMEOUT to OPTIMAL_*)
            blocks = current.blocks,
            unscheduledTaskIds = unscheduledIds,
            objectiveScore = current.score,
            elapsedMs = initial.elapsedMs + addedMs,
        )
    }

    private fun findBestPlacementForTask(
        task: PlannerTask,
        baseAssignments: LinkedHashMap<String, List<Pair<Int, Int>>>,
        context: SolverProblemContext,
        deadlineNs: Long,
    ): AssignmentState? {
        val windows = context.todayWindows
        var best: AssignmentState? = null

        // Try all single windows
        for (wIdx in windows.indices) {
            if (System.nanoTime() >= deadlineNs) break
            if (RejectedAssignment(task.id, windows[wIdx].windowId) in context.rejectedPairs) continue
            if (windows[wIdx].durationMinutes < task.estimatedMinutes) continue

            val candidateMap = LinkedHashMap(baseAssignments)
            candidateMap[task.id] = listOf(wIdx to task.estimatedMinutes)
            val eval = evaluateAssignments(candidateMap, context)
            if (eval != null && (best == null || eval.score > best.score)) {
                best = eval
            }
        }

        // Try 2-window splits if splittable
        val minChunk = BoundedBnBSolver.effectiveMinChunk(task)
        if (task.splittable && task.maxChunks >= 2 && task.estimatedMinutes >= 2 * minChunk) {
            val usedByWindow = IntArray(windows.size)
            baseAssignments.values.forEach { chunks ->
                chunks.forEach { (wIdx, dur) -> usedByWindow[wIdx] += dur }
            }
            val rejectedForTask = BooleanArray(windows.size) { wIdx ->
                RejectedAssignment(task.id, windows[wIdx].windowId) in context.rejectedPairs
            }
            val maxJ3 = DoubleArray(windows.size) { wIdx ->
                BoundedBnBSolver.maxPositiveJ3InWindow(task, windows[wIdx], context.energyProfile)
            }
            val splitCandidates = BoundedBnBSolver.generateSplitCandidates(
                task = task,
                minChunk = minChunk,
                requiredStartMin = 0,
                windows = windows,
                windowUsedTaskMinutes = usedByWindow,
                rejectedWinForTask = rejectedForTask,
                maxWindowJ3ForTask = maxJ3,
            )
            for (splitPlan in splitCandidates) {
                if (System.nanoTime() >= deadlineNs) break
                val candidateMap = LinkedHashMap(baseAssignments)
                candidateMap[task.id] = splitPlan
                val eval = evaluateAssignments(candidateMap, context)
                if (eval != null && (best == null || eval.score > best.score)) {
                    best = eval
                }
            }
        }

        return best
    }

    private fun evaluateAssignments(
        assignments: LinkedHashMap<String, List<Pair<Int, Int>>>,
        context: SolverProblemContext,
    ): AssignmentState? {
        val windows = context.todayWindows
        val wCount = windows.size
        val eligible = context.eligibleTasks

        // Check H7 (budget), H8 (loadCap), H6 (chunk validity), H9 (rejected), and H5 (dep presence)
        var totalMinutes = 0
        var totalCost = 0.0
        for (task in eligible) {
            val chunks = assignments[task.id] ?: continue
            // H5: every dependency must either be completed/locked or also assigned
            for (depId in task.dependsOn) {
                if (depId !in assignments && depId !in context.completedDependencyEndMin) {
                    return null
                }
            }
            if (chunks.size > 1) {
                if (!task.splittable || chunks.size > task.maxChunks) return null
                val minChunk = BoundedBnBSolver.effectiveMinChunk(task)
                if (chunks.any { it.second < minChunk }) return null
                if (chunks.map { it.first }.distinct().size != chunks.size) return null
            }
            if (chunks.sumOf { it.second } != task.estimatedMinutes) return null
            for ((wIdx, _) in chunks) {
                if (wIdx !in 0 until wCount) return null
                if (RejectedAssignment(task.id, windows[wIdx].windowId) in context.rejectedPairs) {
                    return null
                }
            }
            totalMinutes += task.estimatedMinutes
            totalCost += task.estimatedCost
        }
        if (totalMinutes > context.loadCap) return null
        if (context.budgetRemaining != null && totalCost > context.budgetRemaining + 1e-9) return null

        // Layout windows sequentially in topological task order (verifies H2, H3, H5 timing)
        val windowEntries = Array(wCount) { mutableListOf<ChunkEntry>() }
        val windowLayouts = arrayOfNulls<WindowLayoutResult>(wCount)
        val taskEndMin = HashMap<String, Int>(assignments.size * 2)
        val taskStartMin = HashMap<String, Int>(assignments.size * 2)

        for (task in eligible) {
            val chunks = assignments[task.id] ?: continue
            var reqStart = 0
            for (depId in task.dependsOn) {
                val end = taskEndMin[depId] ?: context.completedDependencyEndMin[depId] ?: return null
                if (end > reqStart) reqStart = end
            }

            // Build current dependent max-end limits to avoid shifting any previously placed prerequisite
            val depMaxEnds = HashMap<String, Int>()
            for (placedTask in eligible) {
                val childStart = taskStartMin[placedTask.id] ?: continue
                for (depId in placedTask.dependsOn) {
                    val cur = depMaxEnds[depId]
                    if (cur == null || childStart < cur) depMaxEnds[depId] = childStart
                }
            }

            var prevChunkEnd = reqStart
            var firstStart = Int.MAX_VALUE
            var lastEnd = -1
            val sortedChunks = chunks.sortedBy { it.first }
            for (cIdx in sortedChunks.indices) {
                val (wIdx, dur) = sortedChunks[cIdx]
                val entry = ChunkEntry(
                    task = task,
                    durationMinutes = dur,
                    chunkIndex = cIdx + 1,
                    totalChunks = sortedChunks.size,
                )
                val depMins = HashMap<String, Int>()
                // Preserve dependency min-starts for all tasks already in this window plus current task
                for (existing in windowEntries[wIdx]) {
                    var eMin = 0
                    for (d in existing.task.dependsOn) {
                        val end = taskEndMin[d] ?: context.completedDependencyEndMin[d] ?: 0
                        if (end > eMin) eMin = end
                    }
                    if (eMin > 0) depMins[existing.task.id] = eMin
                }
                if (prevChunkEnd > 0) depMins[task.id] = prevChunkEnd

                val existing = windowEntries[wIdx]
                var bestLayout: WindowLayoutResult? = null
                for (pos in existing.size downTo 0) {
                    val list = ArrayList<ChunkEntry>(existing.size + 1)
                    for (k in 0 until pos) list += existing[k]
                    list += entry
                    for (k in pos until existing.size) list += existing[k]
                    val layout = BoundedBnBSolver.layoutWindow(windows[wIdx], list, depMins, depMaxEnds)
                    if (layout != null) {
                        bestLayout = layout
                        break
                    }
                }
                if (bestLayout == null) return null

                windowEntries[wIdx].clear()
                windowEntries[wIdx].addAll(bestLayout.entries)
                windowLayouts[wIdx] = bestLayout

                // Update recorded start/end for tasks in this window
                for (blk in bestLayout.blocks) {
                    if (blk.chunkIndex == 1) {
                        taskStartMin[blk.taskId] = blk.startMin
                    }
                    if (blk.chunkIndex == blk.totalChunks) {
                        taskEndMin[blk.taskId] = blk.endMin
                    }
                }
                val placed = bestLayout.blocks.first { it.taskId == task.id && it.chunkIndex == cIdx + 1 }
                if (placed.startMin < firstStart) firstStart = placed.startMin
                if (placed.endMin > lastEnd) lastEnd = placed.endMin
                prevChunkEnd = placed.endMin
            }
            taskStartMin[task.id] = firstStart
            taskEndMin[task.id] = lastEnd
        }

        // Final H5 verification pass across all blocks
        val finalBlocks = mutableListOf<ScheduledBlock>()
        for (layout in windowLayouts) {
            if (layout != null) finalBlocks += layout.blocks
        }
        val blockStartByTask = finalBlocks.groupBy { it.taskId }.mapValues { (_, list) -> list.minOf { it.startMin } }
        val blockEndByTask = finalBlocks.groupBy { it.taskId }.mapValues { (_, list) -> list.maxOf { it.endMin } }
        for (task in eligible) {
            val myStart = blockStartByTask[task.id] ?: continue
            for (depId in task.dependsOn) {
                val depEnd = blockEndByTask[depId] ?: context.completedDependencyEndMin[depId] ?: return null
                if (depEnd > myStart) return null
            }
        }

        finalBlocks.sortWith(compareBy<ScheduledBlock> { it.startMin }.thenBy { it.endMin }.thenBy { it.taskId })
        val score = BoundedBnBSolver.evaluateSchedule(
            allTasks = context.allTasks,
            windowLayouts = windowLayouts,
            windows = windows,
            scarcityBoostByTaskId = context.scarcityBoostByTaskId,
            energyProfile = context.energyProfile,
            stabilityFirst = context.stabilityFirst,
        )
        return AssignmentState(
            taskAssignments = LinkedHashMap(assignments),
            blocks = finalBlocks,
            score = score,
        )
    }
}
