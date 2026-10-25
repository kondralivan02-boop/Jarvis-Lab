package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.AgentCommandCancellation

/** Lab-only preview. Caller volume is synthetic and never trusted as Android device evidence. */
object MeaningGoalConnector {
    data class Preview(val token: TaskContext.MeaningToken, val target: Int,
        val proposal: GoalReasoningCore.Proposal) {
        val authorityGranted: Boolean get() = false
        val deviceEffectVerified: Boolean get() = false
    }

    fun preview(token: TaskContext.MeaningToken, current: Int, maximum: Int,
        currentEpoch: Long, nowMs: Long): Preview? {
        if (!AgentCommandCancellation.isActive(currentEpoch)) return null
        val meaning = TaskContext.meaning(token, currentEpoch)?.meaning ?: return null
        val steps = meaning.downSteps ?: return null
        // Constraints we cannot yet interpret must survive, and block this narrow adapter.
        if (meaning.conditions.isNotEmpty() || meaning.negations.isNotEmpty() ||
            meaning.order.isNotEmpty() || meaning.unsupported.isNotEmpty() ||
            maximum !in 1..100 || current !in 0..maximum || current < steps || nowMs < 0) return null
        val target = current - steps
        val key = "audio.media.volume.index"
        val fact = GoalReasoningCore.Fact(key, current.toString())
        val goal = GoalReasoningCore.Fact(key, target.toString())
        val proposal = GoalReasoningCore.propose(
            GoalReasoningCore.Goal(setOf(goal)),
            GoalReasoningCore.World(token.revision, listOf(GoalReasoningCore.Observation(
                // Synthetic caller volume is not DEVICE_ADAPTER evidence (Stage C).
                fact, nowMs, GoalReasoningCore.Source.MEMORY_OR_MODEL))),
            listOf(GoalReasoningCore.Capability("audio.media.set_volume", setOf(fact), setOf(goal), setOf(key))), nowMs)
        if (!AgentCommandCancellation.isActive(currentEpoch) || !TaskContext.isMeaningFresh(token, currentEpoch)) return null
        return Preview(token, target, proposal)
    }
}
