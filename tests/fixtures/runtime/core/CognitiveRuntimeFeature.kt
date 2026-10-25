package io.jarvis.mobile.agent.runtime
import io.jarvis.mobile.agent.*
/** Existing runtime suites explicitly keep the new experiment OFF. */
object CognitiveRuntimeFeature {
    fun stamp() = 0L
    fun current(stamp: Long) = false
    fun policy() = AgentExecutionPolicy.stable()
    fun finish(source: CognitivePlanSource, outcome: AgentOrchestrator.Outcome) = Unit
    fun match(command: String): LocalCommandRouter.Match? = null
    fun create(action: Action, taskId: Long, epoch: Long): CognitivePlanSource? = null
}
