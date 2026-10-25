package io.jarvis.mobile.agent.runtime

/** This records a returned stage, not verified completion of an Android task. */
data class AgentEvent(val kind: Kind, val requestCount: Int) {
    enum class Kind { LOCAL_RETURNED, PLANNER_RETURNED, CONFIRM_ATTEMPTED }
}
