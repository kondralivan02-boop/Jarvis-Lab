package io.jarvis.mobile.agent

/** Suggestions only. No execute/authorize method or native ticket can be supplied. */
interface CognitivePlanSource {
    val taskId: Long
    sealed interface Decision {
        data class Step(val action: Action, val observationKey: String) : Decision
        data object GoalObserved : Decision
        data class Stop(val reason: String) : Decision
    }
    fun active(): Boolean
    fun next(): Decision
    /** Deny-only currency check. The native engine must independently authorize. */
    fun stillCurrent(action: Action): Boolean
}
