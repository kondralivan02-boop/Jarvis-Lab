package io.jarvis.mobile.agent.runtime.cognitive

/**
 * CG-02: in-memory fake-world coordination only, deliberately separate from
 * Android's AgentOrchestrator, ActionEngine, OwnerGate and CELL.
 *
 * Neither the environment nor its policy labels are authenticated. A passed
 * fake test NEVER confers permission to execute an Android action. The real
 * integration must use the existing authority/confirmation/evidence services.
 */
object FakeWorldReasoningCycle {
    private const val MAX_ACTIONS = 4
    private const val MAX_REPLANS = 2
    private const val MAX_SNAPSHOTS = 24

    data class Identity(val taskId: Long, val sessionEpoch: Long) {
        init { require(taskId > 0 && sessionEpoch > 0) { "INVALID_TASK_IDENTITY" } }
    }
    data class Attempt(
        val task: Identity,
        val sequence: Int,
        val snapshotEpoch: Long,
        val capabilityId: String
    )

    enum class Preflight { ALLOW, CONFIRMED_FOR_THIS_STEP, BLOCK, AWAIT_CONFIRMATION }
    enum class Dispatch { ACCEPTED_UNVERIFIED, BLOCKED, FAILED, STALE_SNAPSHOT }
    enum class StopReason {
        SIMULATED_GOAL_OBSERVED, SIMULATED_ALREADY_OBSERVED,
        CANCELLED, BLOCKED, WAITING_CONFIRMATION, DISPATCH_FAILED,
        UNVERIFIED_EFFECT, NO_SAFE_PLAN, CONTRADICTORY_WORLD,
        STALE_SNAPSHOT, ACTION_BUDGET, SNAPSHOT_BUDGET
    }

    interface FakePort {
        /** Must return a new synthetic snapshot; this is NOT an Android observation. */
        fun observe(): GoalReasoningCore.World
        /** Future production code must not substitute this for OwnerGate. */
        fun preflight(attempt: Attempt, step: GoalReasoningCore.StepProposal): Preflight
        /** ACCEPTED_UNVERIFIED never constitutes proof of a state transition. */
        fun dispatch(attempt: Attempt): Dispatch
    }

    data class Result(
        val reason: StopReason,
        val task: Identity,
        val attempts: Int,
        val confirmedByFakeObservations: Int,
        val replansOnDrift: Int,
        val snapshots: Int
    ) {
        /** No result from fake-world testing is a real device success receipt. */
        val realDeviceVerified: Boolean = false
    }

    /**
     * Purely fake-world sequential loop. Stops instead of retrying a dispatched
     * but unverified operation (which might have already caused side effects).
     * Replans only after observation drift BEFORE dispatch, never by replaying
     * an old predicted step or accepting a model's self-reported success.
     */
    fun run(
        task: Identity,
        goal: GoalReasoningCore.Goal,
        capabilities: List<GoalReasoningCore.Capability>,
        port: FakePort,
        nowMs: () -> Long,
        isActive: () -> Boolean,
        maxActions: Int = MAX_ACTIONS,
        maxReplans: Int = MAX_REPLANS
    ): Result {
        require(maxActions in 1..MAX_ACTIONS && maxReplans in 0..MAX_REPLANS) { "INVALID_CYCLE_BUDGET" }
        var attempts = 0
        var observedEffects = 0
        var replans = 0
        var snapshots = 0
        fun result(reason: StopReason) = Result(reason, task, attempts, observedEffects, replans, snapshots)
        fun observe(): GoalReasoningCore.World? {
            if (snapshots >= MAX_SNAPSHOTS) return null
            val snapshot = port.observe()
            snapshots++
            // Fake adapters may reuse mutable lists. Snapshot the contents so
            // later in-place changes cannot rewrite the earlier observation.
            return snapshot.copy(observations = snapshot.observations.toList())
        }
        fun matches(world: GoalReasoningCore.World, expected: Set<GoalReasoningCore.Fact>): Boolean {
            val current = world.observations.filter {
                it.source == GoalReasoningCore.Source.DEVICE_ADAPTER &&
                    it.timestampMs in 0..nowMs() && nowMs() - it.timestampMs <= 5_000
            }
            return expected.all { effect -> current.any { it.fact == effect } } &&
                current.groupBy { it.fact.key }.all { (_, entries) -> entries.map { it.fact.value }.distinct().size == 1 }
        }
        if (!isActive()) return result(StopReason.CANCELLED)
        var world = observe() ?: return result(StopReason.SNAPSHOT_BUDGET)
        val registry = capabilities.associateBy { it.id }
        while (true) {
            if (!isActive()) return result(StopReason.CANCELLED)
            if (matches(world, goal.desired)) {
                return result(if (attempts == 0) StopReason.SIMULATED_ALREADY_OBSERVED else StopReason.SIMULATED_GOAL_OBSERVED)
            }
            if (attempts >= maxActions) return result(StopReason.ACTION_BUDGET)
            val proposed = GoalReasoningCore.propose(
                goal = goal, world = world, capabilities = capabilities,
                nowMs = nowMs(), maxSteps = maxActions - attempts
            )
            val step = when (proposed) {
                is GoalReasoningCore.Proposal.AlreadyObserved ->
                    return result(if (attempts == 0) StopReason.SIMULATED_ALREADY_OBSERVED else StopReason.SIMULATED_GOAL_OBSERVED)
                is GoalReasoningCore.Proposal.CannotPlan -> return result(
                    if (proposed.reason == GoalReasoningCore.Reason.CONTRADICTORY_OBSERVATIONS)
                        StopReason.CONTRADICTORY_WORLD else StopReason.NO_SAFE_PLAN
                )
                is GoalReasoningCore.Proposal.Plan -> proposed.steps.first()
            }
            val capability = registry[step.capabilityId] ?: return result(StopReason.NO_SAFE_PLAN)
            if (capability.mutatesKeys.any { it in goal.forbiddenMutationKeys }) return result(StopReason.BLOCKED)
            if (!matches(world, capability.requires)) return result(StopReason.STALE_SNAPSHOT)
            val attempt = Attempt(task, attempts + 1, world.epoch, step.capabilityId)
            val preflight = port.preflight(attempt, step)
            if (!isActive()) return result(StopReason.CANCELLED)
            if (preflight == Preflight.BLOCK) return result(StopReason.BLOCKED)
            if (preflight == Preflight.AWAIT_CONFIRMATION ||
                (step.requiresOwnerConfirmation && preflight != Preflight.CONFIRMED_FOR_THIS_STEP)) {
                return result(StopReason.WAITING_CONFIRMATION)
            }
            // Detect updates between planning and dispatch, even if the preflight
            // callback changed the synthetic world. Never dispatch stale steps.
            val immediatelyBefore = observe() ?: return result(StopReason.SNAPSHOT_BUDGET)
            if (!isActive()) return result(StopReason.CANCELLED)
            // A lower world generation indicates rollback/replay, not an
            // ordinary UI change that may be safely replanned.
            if (immediatelyBefore.epoch < world.epoch) return result(StopReason.STALE_SNAPSHOT)
            if (immediatelyBefore.epoch == world.epoch &&
                immediatelyBefore.observations != world.observations) {
                // One generation cannot describe two different worlds. In
                // particular, never promote a same-epoch forged prerequisite.
                return result(StopReason.STALE_SNAPSHOT)
            }
            if (immediatelyBefore.epoch > world.epoch) {
                // A new version with expired/non-device-only evidence is not
                // a valid replacement snapshot for replanning.
                val readAt = nowMs()
                val freshDeviceEvidence = immediatelyBefore.observations.any {
                    it.source == GoalReasoningCore.Source.DEVICE_ADAPTER &&
                        it.timestampMs in 0..readAt && readAt - it.timestampMs <= 5_000
                }
                if (!freshDeviceEvidence) return result(StopReason.STALE_SNAPSHOT)
                if (replans >= maxReplans) return result(StopReason.STALE_SNAPSHOT)
                replans++
                world = immediatelyBefore
                continue
            }
            // A time-consuming confirmation/preflight may make an otherwise
            // unchanged snapshot too old to authorize even a fake dispatch.
            if (!matches(immediatelyBefore, capability.requires)) {
                return result(StopReason.STALE_SNAPSHOT)
            }
            attempts++
            when (port.dispatch(attempt)) {
                Dispatch.STALE_SNAPSHOT -> return result(StopReason.STALE_SNAPSHOT)
                Dispatch.BLOCKED -> return result(StopReason.BLOCKED)
                Dispatch.FAILED -> return result(StopReason.DISPATCH_FAILED)
                Dispatch.ACCEPTED_UNVERIFIED -> Unit
            }
            if (!isActive()) return result(StopReason.CANCELLED)
            val after = observe() ?: return result(StopReason.SNAPSHOT_BUDGET)
            if (!isActive()) return result(StopReason.CANCELLED)
            // A reused or rolled-back snapshot epoch is not new evidence, even
            // when someone supplies the expected values under an old version.
            if (after.epoch <= immediatelyBefore.epoch) return result(StopReason.UNVERIFIED_EFFECT)
            // Model output / dispatch return / predicted effect ≠ independent
            // evidence. Only a fresh fake-world readback may progress the plan.
            if (!matches(after, step.expectedEffects)) return result(StopReason.UNVERIFIED_EFFECT)
            observedEffects++
            world = after
        }
    }
}
