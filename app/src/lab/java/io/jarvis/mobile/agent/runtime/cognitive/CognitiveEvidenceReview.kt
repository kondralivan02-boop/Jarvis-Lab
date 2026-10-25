package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

/**
 * Stage C: read-only feedback synapse from the EXISTING task ledger to the
 * EXISTING symbolic goal reasoner. No executor, task owner, receipt store or
 * Android action is created here.
 *
 * Ledger statuses are diagnostic assertions, not unforgeable execution proof.
 * World.Source.DEVICE_ADAPTER is also a caller-supplied label, not attestation.
 * Even a GOAL_OBSERVED_CANDIDATE is NEVER a completion or authorization claim.
 * There is no production caller. This is an isolated Lab research contract.
 */
object CognitiveEvidenceReview {
    private const val MAX_AGE_MS = 5_000L
    private const val MAX_ACTION_RECEIPTS = 4

    enum class Kind {
        REJECTED, WAITING, AWAITING_CONFIRMATION, STOP_CANCELLED, STOP_BLOCKED,
        STOP_FAILED, NEEDS_OBSERVATION, GOAL_OBSERVED_CANDIDATE,
        NEXT_PLAN_CANDIDATE, NO_SAFE_PLAN
    }
    enum class Reason {
        STALE_TASK, STALE_EPOCH, MISSING_LEDGER, INVALID_LEDGER,
        EXPIRED_LEDGER, TASK_RUNNING, CONFIRMATION_PENDING, CANCELLED,
        BLOCKED, FAILED, UNVERIFIED_RETURN, PARTIAL_OR_UNVERIFIED_ACTIONS,
        MISSING_WORLD, EXPIRED_OR_UNTRUSTED_WORLD, CHANGED_WORLD,
        GOAL_IN_WORLD, NEXT_STEP_HYPOTHESIS, NO_REMAINING_PLAN, INVALID_REASONING_INPUT
    }
    data class TaskRef(
        val cognitiveTaskId: Long,
        /** VoiceTaskTrace/TaskEvidenceLedger id. Intentionally NOT cognitiveTaskId. */
        val ledgerTaskId: Long,
        val cancellationEpoch: Long
    ) {
        init { require(cognitiveTaskId > 0 && ledgerTaskId > 0 && cancellationEpoch >= 0) }
    }
    data class Input(
        val task: TaskRef,
        val currentCancellationEpoch: Long,
        val nowMs: Long,
        val ledger: TaskEvidenceLedger.Snapshot?,
        val world: GoalReasoningCore.World?,
        /** The world revision held by the requesting task, not the cancellation epoch. */
        val expectedWorldEpoch: Long,
        val goal: GoalReasoningCore.Goal,
        val capabilities: List<GoalReasoningCore.Capability>
    ) {
        init { require(currentCancellationEpoch >= 0 && nowMs >= 0 && expectedWorldEpoch > 0) }
    }
    data class Advisory(
        val task: TaskRef,
        val kind: Kind,
        val reason: Reason,
        val proposal: GoalReasoningCore.Proposal? = null
    ) {
        /** Deliberately no trusted native receipt, no completion bit, no permit. */
        val authorityGranted = false
        val deviceEffectVerified = false
        val taskCompleted = false
    }

    /** This function cannot acquire authority. Real native runtime must attest observations. */
    fun inspect(input: Input, active: () -> Boolean): Advisory {
        fun out(kind: Kind, reason: Reason, proposal: GoalReasoningCore.Proposal? = null) =
            Advisory(input.task, kind, reason, proposal)
        fun reject(reason: Reason) = out(Kind.REJECTED, reason)

        if (!active()) return reject(Reason.STALE_TASK)
        if (input.task.cancellationEpoch != input.currentCancellationEpoch)
            return reject(Reason.STALE_EPOCH)
        val ledger = input.ledger ?: return reject(Reason.MISSING_LEDGER)
        if (ledger.id != input.task.ledgerTaskId || ledger.startedAtMs < 0 ||
            ledger.updatedAtMs < ledger.startedAtMs)
            return reject(Reason.INVALID_LEDGER)
        val receipts = ledger.actionReceipts
        val counts = listOf(receipts.stateConfirmed, receipts.returnedUnverified,
            receipts.blocked, receipts.failed, receipts.cancelled)
        if (receipts.total < 0 || receipts.total > MAX_ACTION_RECEIPTS ||
            counts.any { it < 0 || it > MAX_ACTION_RECEIPTS } ||
            counts.sumOf { it.toLong() } != receipts.total.toLong())
            return reject(Reason.INVALID_LEDGER)
        if (ledger.updatedAtMs > input.nowMs || input.nowMs - ledger.updatedAtMs > MAX_AGE_MS)
            return reject(Reason.EXPIRED_LEDGER)
        if (!active()) return reject(Reason.STALE_TASK)

        when (ledger.status) {
            TaskEvidenceLedger.Status.CANCELLED ->
                return out(Kind.STOP_CANCELLED, Reason.CANCELLED)
            TaskEvidenceLedger.Status.BLOCKED ->
                return out(Kind.STOP_BLOCKED, Reason.BLOCKED)
            TaskEvidenceLedger.Status.FAILED ->
                return out(Kind.STOP_FAILED, Reason.FAILED)
            TaskEvidenceLedger.Status.WAITING_CONFIRMATION ->
                return out(Kind.AWAITING_CONFIRMATION, Reason.CONFIRMATION_PENDING)
            TaskEvidenceLedger.Status.RUNNING ->
                return out(Kind.WAITING, Reason.TASK_RUNNING)
            TaskEvidenceLedger.Status.RETURNED_UNVERIFIED ->
                return out(Kind.NEEDS_OBSERVATION, Reason.UNVERIFIED_RETURN)
            // This review cannot authenticate a caller's already-observed goal.
            // Zero action receipts must never masquerade as executed actions.
            TaskEvidenceLedger.Status.GOAL_OBSERVED ->
                return out(Kind.NEEDS_OBSERVATION, Reason.UNVERIFIED_RETURN)
            TaskEvidenceLedger.Status.STATE_CONFIRMED -> Unit
        }
        // Only a coherent LOCAL typed action receipt may provide a candidate
        // for *re-observation*. A cloud model answer cannot close the task.
        if (ledger.route != TaskEvidenceLedger.Route.LOCAL ||
            ledger.evidence != VoiceTaskTrace.Evidence.STATE_CONFIRMED ||
            receipts.total == 0 || receipts.stateConfirmed != receipts.total ||
            ledger.durationMs == null || ledger.durationMs < 0)
            return out(Kind.NEEDS_OBSERVATION, Reason.PARTIAL_OR_UNVERIFIED_ACTIONS)
        val world = input.world ?: return out(Kind.NEEDS_OBSERVATION, Reason.MISSING_WORLD)
        if (world.epoch != input.expectedWorldEpoch)
            return out(Kind.NEEDS_OBSERVATION, Reason.CHANGED_WORLD)
        if (world.observations.isEmpty() || world.observations.any {
            it.source != GoalReasoningCore.Source.DEVICE_ADAPTER ||
                it.timestampMs < 0 || it.timestampMs > input.nowMs ||
                input.nowMs - it.timestampMs > MAX_AGE_MS
        }) return out(Kind.NEEDS_OBSERVATION, Reason.EXPIRED_OR_UNTRUSTED_WORLD)
        // A fresh observation can be a hypothesis, never a proof of the result
        // unless an independently trusted Android adapter verifies provenance.
        val proposal = try {
            GoalReasoningCore.propose(input.goal, world, input.capabilities,
                input.nowMs, maxAgeMs = MAX_AGE_MS, maxSteps = 4)
        } catch (_: IllegalArgumentException) {
            return reject(Reason.INVALID_REASONING_INPUT)
        }
        if (!active() || input.currentCancellationEpoch != input.task.cancellationEpoch)
            return reject(Reason.STALE_TASK)
        return when (proposal) {
            is GoalReasoningCore.Proposal.AlreadyObserved ->
                out(Kind.GOAL_OBSERVED_CANDIDATE, Reason.GOAL_IN_WORLD, proposal)
            is GoalReasoningCore.Proposal.Plan ->
                out(Kind.NEXT_PLAN_CANDIDATE, Reason.NEXT_STEP_HYPOTHESIS, proposal)
            is GoalReasoningCore.Proposal.CannotPlan ->
                out(Kind.NO_SAFE_PLAN, Reason.NO_REMAINING_PLAN, proposal)
        }
    }
}
