package io.jarvis.mobile.agent.runtime
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

data class AgentEvent(val kind: Kind, val requests: Int) {
    enum class Kind { CONFIRM_ATTEMPTED, LOCAL_RETURNED, PLANNER_RETURNED }
}
data class AgentState(val sequence: Long = 0L, val lastEvent: AgentEvent? = null)
