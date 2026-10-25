package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Model-independent, read-only integration surface between the cognitive core
 * and a future AgentRuntime consumer (E1 readiness — not production wiring).
 *
 * Principles: Memory ≠ Permission; Context ≠ Command; History ≠ Current State;
 * Intelligence ≠ Authority. Emits a typed proposal, never an executable Android
 * command. ActionEngine remains the sole Android executor (not called here).
 * CELL / LocalBrain / cloud models grant no Android authority.
 *
 * Demo domain: Stage C volume meaning already supported by
 * [CognitiveVolumeMeaningPort] + [TaskOwnedReasoningGate].
 */
object CognitiveCoreRuntimeContract {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false

    data class TypedProposal(
        val capabilityId: String,
        val shadowTaskId: Long,
        val cognitiveTaskId: Long,
        val meaningRevision: Long,
        val worldEpoch: Long
    ) {
        val authorityGranted: Boolean get() = false
        val androidDispatched: Boolean get() = false
        val executableCommand: Nothing? get() = null
    }

    sealed interface Outcome {
        data object Disabled : Outcome
        data class Rejected(val reason: String) : Outcome
        data class ProposalReady(val proposal: TypedProposal) : Outcome {
            val androidDispatchCount: Long get() = 0L
        }
    }

    /**
     * Full owned volume demo cycle: Continuity → Meaning → Bind → Propose → Reveal.
     * Always [androidDispatchCount]=0. Does not touch ActionEngine / OwnerGate.
     */
    fun runOwnedVolumeDemo(
        continuity: TaskContinuityBridge.Verdict.Continuity,
        meaning: CognitiveVolumeMeaningPort.MeaningFields,
        world: GoalReasoningCore.World,
        nowMs: Long,
        meaningLive: CognitiveVolumeMeaningPort.LiveState,
        ownerLive: () -> TaskOwnedReasoningGate.LiveState,
        ownership: TaskOwnershipContract.Store
    ): Outcome {
        if (LIVE_INTEGRATION_ENABLED) return Outcome.Disabled
        val cand = CognitiveVolumeMeaningPort.inspect(
            CognitiveVolumeMeaningPort.Input(continuity, meaning, world, nowMs, meaningLive)
        )
        if (cand !is CognitiveVolumeMeaningPort.Verdict.Candidate) {
            return Outcome.Rejected("meaning:$cand")
        }
        val bound = TaskOwnedReasoningGate.bindOwnership(continuity, cand, ownership)
        if (bound !is TaskOwnedReasoningGate.BindVerdict.Bound) {
            return Outcome.Rejected("bind:$bound")
        }
        val proposed = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, ownerLive, world, nowMs
        )
        if (proposed !is TaskOwnedReasoningGate.Verdict.OwnedProposal) {
            return Outcome.Rejected("propose:$proposed")
        }
        val revealed = TaskOwnedReasoningGate.revealIfOwned(proposed, ownerLive)
        if (revealed !is TaskOwnedReasoningGate.RevealVerdict.Revealed) {
            return Outcome.Rejected("reveal:$revealed")
        }
        if (revealed.androidDispatched || revealed.authorityGranted) {
            return Outcome.Rejected("AUTHORITY_LEAK")
        }
        val plan = revealed.proposal as? GoalReasoningCore.Proposal.Plan
            ?: return Outcome.Rejected("not_plan:${revealed.proposal}")
        val capId = plan.steps.firstOrNull()?.capabilityId
            ?: return Outcome.Rejected("empty_plan")
        return Outcome.ProposalReady(
            TypedProposal(
                capabilityId = capId,
                shadowTaskId = revealed.shadowTaskId,
                cognitiveTaskId = revealed.cognitiveTaskId,
                meaningRevision = revealed.meaningRevision,
                worldEpoch = plan.worldEpoch
            )
        )
    }
}
