package com.project011.lifehealthplanner.domain.planner

object TransitionBufferPolicy {
    const val SWITCH_COST_MIN: Int = 5
    const val DEFAULT_VIGOROUS_RECOVERY_MIN: Int = 20

    fun effectiveRecovery(
        recoveryMinutes: Int,
        intensityLevel: TaskIntensity,
    ): Int = when {
        recoveryMinutes > 0 -> recoveryMinutes
        intensityLevel == TaskIntensity.VIGOROUS -> DEFAULT_VIGOROUS_RECOVERY_MIN
        else -> 0
    }

    fun effectiveRecovery(task: PlannerTask): Int =
        effectiveRecovery(task.recoveryMinutes, task.intensityLevel)

    /**
     * Dynamic transition buffer between adjacent tasks a -> b in the same window:
     * buffer(a, b) = max(effectiveRecovery(a), if (a.domain != b.domain) SWITCH_COST_MIN else 0) + b.setupCommuteMinutes
     */
    fun bufferMinutes(
        previous: PlannerTask,
        next: PlannerTask,
    ): Int = bufferMinutes(
        previousDomain = previous.domain,
        previousRecoveryMinutes = previous.recoveryMinutes,
        previousIntensity = previous.intensityLevel,
        nextDomain = next.domain,
        nextSetupCommuteMinutes = next.setupCommuteMinutes,
    )

    fun bufferMinutes(
        previousDomain: String,
        previousRecoveryMinutes: Int,
        previousIntensity: TaskIntensity,
        nextDomain: String,
        nextSetupCommuteMinutes: Int,
    ): Int {
        val recovery = effectiveRecovery(previousRecoveryMinutes, previousIntensity)
        val domainSwitch = if (!previousDomain.equals(nextDomain, ignoreCase = true)) {
            SWITCH_COST_MIN
        } else {
            0
        }
        return maxOf(recovery, domainSwitch) + nextSetupCommuteMinutes.coerceAtLeast(0)
    }
}
