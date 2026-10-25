package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action

/**
 * CG-03/1: Lab-only, read-only bridge contract for a future native AgentRuntime
 * integration. No ActionEngine/AgentOrchestrator call exists in this file.
 *
 * This module cannot attest observation provenance, check OwnerGate, consume an
 * operation-bound confirmation, or verify Android effects. It NEVER grants a
 * dispatch capability. Source.DEVICE_ADAPTER remains a caller-supplied label.
 */
object CognitiveStepHandoff {
    /** Intentionally OFF. There is no settings, model or memory override. */
    const val LIVE_INTEGRATION_ENABLED: Boolean = false
    private const val MAX_BINDINGS = 32
    private const val MAX_AGE_MS = 5_000L

    /** Merely links a caller-declared symbolic capability ID to an existing typed Action. */
    data class Binding(val capability: GoalReasoningCore.Capability, val action: Action)

    /** Inputs are caller-supplied. They are not authenticated by this class. */
    data class Inspection(
        val taskId: Long,
        val expectedCancellationEpoch: Long,
        val observedCancellationEpoch: Long,
        val goal: GoalReasoningCore.Goal,
        val planningWorld: GoalReasoningCore.World,
        val handoffWorld: GoalReasoningCore.World,
        val bindings: List<Binding>,
        val nowMs: Long
    )

    enum class Rejection {
        INVALID_CONTEXT, CANCELLED_OR_REPLACED, MISSING_BINDINGS,
        STALE_OR_UNTRUSTED_OBSERVATION, REWRITTEN_EPOCH, WORLD_CHANGED,
        NO_SAFE_PLAN, CONTRADICTORY_WORLD, MISSING_ACTION_BINDING
    }

    sealed interface Verdict {
        data object Disabled : Verdict
        data class Rejected(val reason: Rejection) : Verdict
        /** Observed in untrusted input only. Not proof of a real device state. */
        data class UnverifiedAlreadyObserved(val epoch: Long) : Verdict

        /**
         * Candidate ONLY. This has no executable lease, ticket or security
         * authority; a future native executor must recheck everything itself.
         */
        data class RequiresNativeGate(
            val taskId: Long,
            val cancellationEpoch: Long,
            val snapshotEpoch: Long,
            val capabilityId: String,
            val action: Action,
            val plannerRequestsOwnerConfirmation: Boolean,
            val predictedEffects: Set<GoalReasoningCore.Fact>
        ) : Verdict {
            val nativeConfirmationSatisfied: Boolean = false
            val authorityGranted: Boolean = false
            val deviceEffectVerified: Boolean = false
        }
    }

    /** Production-facing entry is always disabled; no path to dispatch. */
    fun runtimeEntry(): Verdict = Verdict.Disabled

    /**
     * Explicit inspection-only method for CG-03 host tests and future review.
     * Its output must NEVER be interpreted as authorization to call ActionEngine.
     */
    fun inspectReadOnly(input: Inspection): Verdict {
        if (input.taskId <= 0 || input.expectedCancellationEpoch < 0 ||
            input.observedCancellationEpoch < 0 || input.nowMs < 0) {
            return Verdict.Rejected(Rejection.INVALID_CONTEXT)
        }
        if (input.expectedCancellationEpoch != input.observedCancellationEpoch) {
            return Verdict.Rejected(Rejection.CANCELLED_OR_REPLACED)
        }
        val goal = try {
            input.goal.copy(desired = input.goal.desired.toSet(),
                forbiddenMutationKeys = input.goal.forbiddenMutationKeys.toSet())
        } catch (_: ConcurrentModificationException) {
            return Verdict.Rejected(Rejection.INVALID_CONTEXT)
        } catch (_: IndexOutOfBoundsException) {
            return Verdict.Rejected(Rejection.INVALID_CONTEXT)
        } catch (_: IllegalArgumentException) {
            return Verdict.Rejected(Rejection.INVALID_CONTEXT)
        }
        // Freeze the caller-owned registry before validation and planning. A mutable
        // list or nested set must not change the binding/footprint after capture.
        val bindings = try {
            input.bindings.toList().map { binding ->
                binding.copy(capability = binding.capability.copy(
                    requires = binding.capability.requires.toSet(),
                    predicts = binding.capability.predicts.toSet(),
                    mutatesKeys = binding.capability.mutatesKeys.toSet()))
            }
        } catch (_: ConcurrentModificationException) {
            return Verdict.Rejected(Rejection.MISSING_BINDINGS)
        } catch (_: IndexOutOfBoundsException) {
            return Verdict.Rejected(Rejection.MISSING_BINDINGS)
        } catch (_: IllegalArgumentException) {
            return Verdict.Rejected(Rejection.MISSING_BINDINGS)
        }
        if (bindings.isEmpty() || bindings.size > MAX_BINDINGS ||
            bindings.map { it.capability.id }.toSet().size != bindings.size) {
            return Verdict.Rejected(Rejection.MISSING_BINDINGS)
        }
        // A generation cannot be rewritten, even if an adapter simply changes
        // the observation timestamp or reuses a mutable list reference.
        val planning: GoalReasoningCore.World
        val handoff: GoalReasoningCore.World
        try {
            planning = input.planningWorld.copy(observations = input.planningWorld.observations.toList())
            handoff = input.handoffWorld.copy(observations = input.handoffWorld.observations.toList())
        } catch (_: ConcurrentModificationException) {
            return Verdict.Rejected(Rejection.WORLD_CHANGED)
        } catch (_: IndexOutOfBoundsException) {
            return Verdict.Rejected(Rejection.WORLD_CHANGED)
        } catch (_: IllegalArgumentException) {
            return Verdict.Rejected(Rejection.WORLD_CHANGED)
        }
        if (handoff.epoch < planning.epoch ||
            (handoff.epoch == planning.epoch && handoff.observations != planning.observations)) {
            return Verdict.Rejected(Rejection.REWRITTEN_EPOCH)
        }
        // This boundary does not replan across changed generations: the caller
        // must initiate a new, independently observed task snapshot.
        if (handoff.epoch > planning.epoch) return Verdict.Rejected(Rejection.WORLD_CHANGED)

        val fresh = handoff.observations.filter {
            it.source == GoalReasoningCore.Source.DEVICE_ADAPTER &&
                it.timestampMs in 0..input.nowMs && input.nowMs - it.timestampMs <= MAX_AGE_MS
        }
        if (fresh.isEmpty()) return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_OBSERVATION)
        if (fresh.groupBy { it.fact.key }.any { (_, v) -> v.map { it.fact.value }.distinct().size != 1 }) {
            return Verdict.Rejected(Rejection.CONTRADICTORY_WORLD)
        }
        val registry = bindings.map { it.capability }
        return when (val proposal = GoalReasoningCore.propose(
            goal, handoff, registry, input.nowMs, maxAgeMs = MAX_AGE_MS
        )) {
            is GoalReasoningCore.Proposal.AlreadyObserved ->
                Verdict.UnverifiedAlreadyObserved(handoff.epoch)
            is GoalReasoningCore.Proposal.CannotPlan -> Verdict.Rejected(
                if (proposal.reason == GoalReasoningCore.Reason.CONTRADICTORY_OBSERVATIONS)
                    Rejection.CONTRADICTORY_WORLD else Rejection.NO_SAFE_PLAN
            )
            is GoalReasoningCore.Proposal.Plan -> {
                // Only the FIRST proposed step is handed off. No speculative
                // plan is a chain of approved native Android operations.
                val step = proposal.steps.firstOrNull()
                    ?: return Verdict.Rejected(Rejection.NO_SAFE_PLAN)
                val bound = bindings.singleOrNull { it.capability.id == step.capabilityId }
                    ?: return Verdict.Rejected(Rejection.MISSING_ACTION_BINDING)
                if (step.expectedEffects != bound.capability.predicts ||
                    step.requiresOwnerConfirmation != bound.capability.requiresOwnerConfirmation ||
                    bound.capability.mutatesKeys.any { it in goal.forbiddenMutationKeys }) {
                    return Verdict.Rejected(Rejection.MISSING_ACTION_BINDING)
                }
                Verdict.RequiresNativeGate(
                    taskId = input.taskId,
                    cancellationEpoch = input.expectedCancellationEpoch,
                    snapshotEpoch = handoff.epoch,
                    capabilityId = bound.capability.id,
                    action = bound.action,
                    plannerRequestsOwnerConfirmation = bound.capability.requiresOwnerConfirmation,
                    predictedEffects = step.expectedEffects.toSet()
                )
            }
        }
    }
}
