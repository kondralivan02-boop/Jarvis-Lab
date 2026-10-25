package io.jarvis.mobile.agent.runtime

/** Process-local, non-sensitive state. Persistent task state is not yet implemented. */
data class AgentState(
    val sequence: Long = 0L,
    val lastEvent: AgentEvent? = null
)
