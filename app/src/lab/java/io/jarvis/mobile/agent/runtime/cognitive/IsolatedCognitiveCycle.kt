package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.CompletionVerifier
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import java.util.ArrayDeque
import java.util.LinkedHashMap

/**
 * CG-06 isolated Lab cycle (E1 hardened):
 * attention → (meaning) → ownership check → reasoning → recheck → feedback.
 *
 * Reasoning goes through [TaskOwnedReasoningGate.proposeIfBoundOwner] /
 * [TaskOwnedReasoningGate.revealIfOwned]. Direct [GoalReasoningCore.propose]
 * is not called from this coordinator. A live [TaskOwnershipContract] owner
 * matching [Identity] is required before reasoning. Cancel / rebind / STOP
 * mid-path yields no usable sealed proposal.
 *
 * LRU ([MAX_SEEN_SCOPES]) is bounded history, not a security boundary.
 * Cancelled or superseded owners reject events independently of LRU.
 *
 * Nothing here reaches ActionEngine. LiveState is task currency only —
 * not Android authorization. [CognitiveStepHandoff.LIVE_INTEGRATION_ENABLED]
 * is only read and stays false.
 *
 * Time base: the caller passes one [Input.nowMs]. World stamps and the ledger
 * snapshot must already use that same base. See the CG-06 handoff for D1/O1/O2.
 */
object IsolatedCognitiveCycle {
    const val MAX_STEPS = 4
    const val MAX_PROCESSING_MS = 5_000L
    const val MAX_STORED_RESULTS = 8
    const val MAX_SEEN_EVENTS = 32
    /** Cap on live event-scope maps so distinct taskIds cannot grow without bound. */
    const val MAX_SEEN_SCOPES = 64
    const val MAX_RETRIES = 0
    const val MAX_CAPABILITIES = 32

    data class Identity(
        val cognitiveTaskId: Long,
        val ledgerTaskId: Long,
        val sessionGeneration: Long,
        val cancellationEpoch: Long,
        val worldEpoch: Long
    ) {
        init {
            require(cognitiveTaskId > 0L && ledgerTaskId > 0L && cognitiveTaskId != ledgerTaskId) {
                "DISTINCT_TASK_IDS"
            }
            require(sessionGeneration >= 0L && cancellationEpoch >= 0L && worldEpoch > 0L) {
                "INVALID_IDENTITY"
            }
        }
    }

    data class Input(
        val event: CognitiveAttentionGate.Event,
        val attention: CognitiveAttentionGate.State,
        val identity: Identity,
        val nowMs: Long,
        val startedAtMs: Long,
        val goal: GoalReasoningCore.Goal? = null,
        val world: GoalReasoningCore.World? = null,
        val capabilities: List<GoalReasoningCore.Capability> = emptyList(),
        val bindings: List<CognitiveStepHandoff.Binding> = emptyList(),
        val ledger: TaskEvidenceLedger.Snapshot? = null,
        val typedAction: Action? = null,
        val typedResult: Result<String>? = null,
        val active: () -> Boolean = { true },
        val currentCancellationEpoch: () -> Long = { identity.cancellationEpoch },
        val currentSessionGeneration: () -> Long = { identity.sessionGeneration },
        val currentWorldEpoch: () -> Long = { identity.worldEpoch },
        /**
         * Task-currency sampler for ownership rechecks (LiveState levels 1–2).
         * Not Android authorization. When null, currency is derived from the
         * live [TaskOwnershipContract.Binding] identity fields.
         */
        val ownerLive: (() -> TaskOwnedReasoningGate.LiveState)? = null
    )

    enum class Stage {
        INACTIVE, IGNORED, OBSERVED, CLARIFICATION, STOP_ADVISORY,
        CANCELLED_DURING_REASONING, CANCELLED_BEFORE_FEEDBACK,
        DUPLICATE, BUDGET, REJECTED, FEEDBACK
    }

    data class Feedback(
        val stage: Stage,
        val reason: String,
        val cognitiveTaskId: Long,
        val ledgerTaskId: Long,
        val sessionGeneration: Long,
        val cancellationEpoch: Long,
        val worldEpoch: Long,
        val attention: CognitiveAttentionGate.Attention? = null,
        val behavior: CognitiveAttentionGate.Behavior? = null,
        val reasoning: GoalReasoningCore.Proposal? = null,
        val handoff: CognitiveStepHandoff.Verdict? = null,
        val review: CognitiveEvidenceReview.Advisory? = null,
        /** Classification of one supplied action result. Not task completion. */
        val singleActionEvidence: VoiceTaskTrace.Evidence? = null,
        /** Goal facts were already in the caller-supplied world. Not a device receipt. */
        val goalSeenInCallerWorld: Boolean = false,
        /** Suggested capability id. This cycle never executes it. */
        val suggestedCapabilityId: String? = null,
        val reasoningInvoked: Boolean = false
    ) {
        val authorityGranted: Boolean get() = false
        val deviceEffectVerified: Boolean get() = false
        val androidDispatched: Boolean get() = false
        val taskCompleted: Boolean get() = false
        val claimedAndroidCancellation: Boolean get() = false
        val retries: Int get() = MAX_RETRIES
    }

    // A new task, session generation, or cancellation epoch may reuse an
    // event ID. Replay protection is per EventScope and only while that
    // scope remains in the LRU (MAX_SEEN_SCOPES). After eviction, the same
    // eventId in that scope may be accepted again — do not claim
    // process-lifetime rejection for every historical scope. Within the
    // retained window, returning to a scope still rejects its seen IDs
    // and still counts toward the 32-event budget.
    private data class EventScope(
        val cognitiveTaskId: Long,
        val sessionGeneration: Long,
        val cancellationEpoch: Long
    )

    private var alive = true
    private var reasoningCount = 0
    // accessOrder=true so eldest scopes can be evicted under MAX_SEEN_SCOPES.
    private val seenByScope = LinkedHashMap<EventScope, ArrayDeque<Long>>(16, 0.75f, true)
    private val stored = ArrayDeque<Feedback>()

    @Synchronized
    fun reasoningInvocations(): Int = reasoningCount

    @Synchronized
    fun stored(): List<Feedback> = stored.toList()

    @Synchronized
    fun seenScopeCount(): Int = seenByScope.size

    /** Process death. In-memory proposals and event ids are discarded. */
    @Synchronized
    fun endProcess() {
        alive = false
        reasoningCount = 0
        seenByScope.clear()
        stored.clear()
    }

    /** Fresh process. No previous permit, receipt, or event is restored. */
    @Synchronized
    fun restart() {
        alive = true
        reasoningCount = 0
        seenByScope.clear()
        stored.clear()
    }

    @Synchronized
    fun run(input: Input): Feedback {
        if (!alive || CognitiveStepHandoff.LIVE_INTEGRATION_ENABLED) {
            return unpublished(input, Stage.INACTIVE, "PROCESS_INACTIVE")
        }
        if (input.nowMs < 0L || input.startedAtMs < 0L || input.attention.nowMs != input.nowMs) {
            return publish(input, Stage.REJECTED, "CLOCK_SPLIT")
        }
        if (input.nowMs < input.startedAtMs || input.nowMs - input.startedAtMs > MAX_PROCESSING_MS) {
            return publish(input, Stage.BUDGET, "PROCESSING_TIME")
        }
        // Check liveness before touching replay history: a stale callback
        // must never consume another task's event budget or poison its IDs.
        if (input.currentSessionGeneration() != input.identity.sessionGeneration ||
            input.event.generation != input.identity.sessionGeneration ||
            input.attention.generation != input.identity.sessionGeneration) {
            return publish(input, Stage.REJECTED, "STALE_GENERATION")
        }
        if (input.currentCancellationEpoch() != input.identity.cancellationEpoch) {
            return publish(input, Stage.REJECTED, "STALE_EPOCH")
        }

        val scope = EventScope(
            input.identity.cognitiveTaskId,
            input.identity.sessionGeneration,
            input.identity.cancellationEpoch
        )
        val seen = seenByScope.getOrPut(scope) { ArrayDeque() }
        // Touch for LRU; then evict eldest scopes beyond the hard cap.
        while (seenByScope.size > MAX_SEEN_SCOPES) {
            val eldest = seenByScope.entries.iterator()
            if (!eldest.hasNext()) break
            eldest.next()
            eldest.remove()
        }
        if (seen.contains(input.event.eventId)) {
            return unpublished(input, Stage.DUPLICATE, "DUPLICATE_EVENT")
        }
        if (seen.size >= MAX_SEEN_EVENTS) return unpublished(input, Stage.BUDGET, "EVENT_MEMORY")
        seen.addLast(input.event.eventId)

        val decision = CognitiveAttentionGate.inspect(input.event, input.attention)
        if (decision.attention == CognitiveAttentionGate.Attention.IGNORE) {
            return publish(input, Stage.IGNORED, decision.reason.name, decision = decision)
        }
        if (decision.attention == CognitiveAttentionGate.Attention.OBSERVE) {
            return publish(input, Stage.OBSERVED, decision.reason.name, decision = decision)
        }
        if (decision.proposedBehavior == CognitiveAttentionGate.Behavior.CANCEL) {
            return publish(input, Stage.STOP_ADVISORY, "STOP_DOES_NOT_CANCEL_ANDROID", decision = decision)
        }
        if (decision.proposedBehavior != CognitiveAttentionGate.Behavior.WAIT ||
            decision.reason != CognitiveAttentionGate.Reason.NEEDS_REASONING) {
            return publish(input, Stage.CLARIFICATION, decision.reason.name, decision = decision)
        }
        if (!stillCurrent(input)) {
            return publish(input, Stage.CANCELLED_DURING_REASONING, "CANCELLED_BEFORE_PLAN", decision = decision)
        }
        val world = input.world
        val goal = input.goal
        if (world == null || goal == null ||
            input.capabilities.size > MAX_CAPABILITIES || input.bindings.size > MAX_CAPABILITIES ||
            world.epoch != input.identity.worldEpoch) {
            return publish(input, Stage.REJECTED, "NO_VALID_PLAN", decision = decision)
        }

        // Ownership is required before any reasoning. Cancelled / replaced owners
        // reject independently of LRU replay history.
        val owner = TaskOwnershipContract.liveOwner()
            ?: return publish(input, Stage.REJECTED, "OWNERSHIP_REQUIRED", decision = decision)
        if (!ownerMatchesIdentity(owner, input.identity)) {
            return publish(input, Stage.REJECTED, "OWNERSHIP_MISMATCH", decision = decision)
        }
        val liveSampler = input.ownerLive ?: { liveStateFromBinding(owner) }

        reasoningCount++
        val ownedVerdict = TaskOwnedReasoningGate.proposeIfBoundOwner(
            binding = owner,
            goal = goal,
            capabilities = input.capabilities,
            live = liveSampler,
            world = world,
            nowMs = input.nowMs
        )
        if (ownedVerdict is TaskOwnedReasoningGate.Verdict.Rejected) {
            val stage = when (ownedVerdict.reason) {
                TaskOwnedReasoningGate.Rejection.CANCELLED_DURING_REASONING,
                TaskOwnedReasoningGate.Rejection.STALE_OWNER,
                TaskOwnedReasoningGate.Rejection.NO_OWNER -> Stage.CANCELLED_DURING_REASONING
                else -> Stage.REJECTED
            }
            // Stale / cancelled proposals are not published (no sealed plan leak).
            return publish(
                input, stage, ownedVerdict.reason.name,
                decision = decision, reasoningInvoked = true
            )
        }
        val token = ownedVerdict as? TaskOwnedReasoningGate.Verdict.OwnedProposal
            ?: return publish(input, Stage.REJECTED, "OWNED_PROPOSE_DISABLED", decision = decision)

        if (!stillCurrent(input) || TaskOwnershipContract.liveOwner() !== owner) {
            return publish(
                input, Stage.CANCELLED_DURING_REASONING, "CANCELLED_DURING_REASONING",
                decision = decision, reasoningInvoked = true
            )
        }

        val revealed = TaskOwnedReasoningGate.revealIfOwned(token, liveSampler)
        if (revealed is TaskOwnedReasoningGate.RevealVerdict.Rejected) {
            return publish(
                input, Stage.CANCELLED_DURING_REASONING, revealed.reason.name,
                decision = decision, reasoningInvoked = true
            )
        }
        val revealedOk = revealed as? TaskOwnedReasoningGate.RevealVerdict.Revealed
            ?: return publish(input, Stage.REJECTED, "REVEAL_DISABLED", decision = decision)
        if (revealedOk.androidDispatched || revealedOk.authorityGranted) {
            return publish(input, Stage.REJECTED, "AUTHORITY_LEAK", decision = decision)
        }
        val proposal = revealedOk.proposal

        val liveWorldEpoch = input.currentWorldEpoch()
        val handoffWorld = if (liveWorldEpoch == world.epoch) world else world.copy(epoch = liveWorldEpoch)
        val verdict = CognitiveStepHandoff.inspectReadOnly(
            CognitiveStepHandoff.Inspection(
                taskId = input.identity.cognitiveTaskId,
                expectedCancellationEpoch = input.identity.cancellationEpoch,
                observedCancellationEpoch = input.currentCancellationEpoch(),
                goal = goal,
                planningWorld = world,
                handoffWorld = handoffWorld,
                bindings = input.bindings,
                nowMs = input.nowMs
            )
        )
        if (!input.active() || TaskOwnershipContract.liveOwner() !== owner) {
            return publish(
                input, Stage.CANCELLED_BEFORE_FEEDBACK, "CANCELLED_BEFORE_FEEDBACK",
                decision = decision, reasoningInvoked = true
            )
        }

        val review = CognitiveEvidenceReview.inspect(
            CognitiveEvidenceReview.Input(
                task = CognitiveEvidenceReview.TaskRef(
                    input.identity.cognitiveTaskId,
                    input.identity.ledgerTaskId,
                    input.identity.cancellationEpoch
                ),
                currentCancellationEpoch = input.currentCancellationEpoch(),
                nowMs = input.nowMs,
                ledger = input.ledger,
                world = world,
                expectedWorldEpoch = input.identity.worldEpoch,
                goal = goal,
                capabilities = input.capabilities
            ),
            active = input.active
        )
        val actionEvidence = if (input.typedAction != null && input.typedResult != null) {
            CompletionVerifier.local(input.typedAction, input.typedResult, "not-a-device-receipt").evidence
        } else {
            null
        }
        val nativeCandidate = verdict as? CognitiveStepHandoff.Verdict.RequiresNativeGate
        val suggestion = if (nativeCandidate != null &&
            review.kind == CognitiveEvidenceReview.Kind.NEXT_PLAN_CANDIDATE
        ) nativeCandidate.capabilityId else null
        return publish(
            input, Stage.FEEDBACK, review.reason.name,
            decision = decision,
            reasoning = proposal,
            handoff = verdict,
            review = review,
            singleActionEvidence = actionEvidence,
            goalSeenInCallerWorld = proposal is GoalReasoningCore.Proposal.AlreadyObserved,
            suggestedCapabilityId = suggestion,
            reasoningInvoked = true
        )
    }

    private fun ownerMatchesIdentity(
        owner: TaskOwnershipContract.Binding,
        identity: Identity
    ): Boolean {
        val id = owner.identity
        return id.cognitiveTaskId == identity.cognitiveTaskId &&
            id.ledgerTaskId == identity.ledgerTaskId &&
            id.sessionGeneration == identity.sessionGeneration &&
            id.cancellationEpoch == identity.cancellationEpoch &&
            id.worldEpoch == identity.worldEpoch
    }

    private fun liveStateFromBinding(b: TaskOwnershipContract.Binding) =
        TaskOwnedReasoningGate.LiveState(
            active = true,
            sessionGeneration = b.identity.sessionGeneration,
            requestGeneration = b.identity.requestGeneration,
            cancellationEpoch = b.identity.cancellationEpoch,
            meaningRevision = b.identity.meaningRevision,
            worldEpoch = b.identity.worldEpoch
        )

    private fun stillCurrent(input: Input): Boolean =
        input.active() &&
            input.currentSessionGeneration() == input.identity.sessionGeneration &&
            input.currentCancellationEpoch() == input.identity.cancellationEpoch

    private fun publish(
        input: Input,
        stage: Stage,
        reason: String,
        decision: CognitiveAttentionGate.Decision? = null,
        reasoning: GoalReasoningCore.Proposal? = null,
        handoff: CognitiveStepHandoff.Verdict? = null,
        review: CognitiveEvidenceReview.Advisory? = null,
        singleActionEvidence: VoiceTaskTrace.Evidence? = null,
        goalSeenInCallerWorld: Boolean = false,
        suggestedCapabilityId: String? = null,
        reasoningInvoked: Boolean = false
    ): Feedback {
        val feedback = feedback(input, stage, reason, decision, reasoning, handoff, review,
            singleActionEvidence, goalSeenInCallerWorld, suggestedCapabilityId, reasoningInvoked)
        stored.addLast(feedback)
        while (stored.size > MAX_STORED_RESULTS) stored.removeFirst()
        return feedback
    }

    private fun unpublished(input: Input, stage: Stage, reason: String): Feedback =
        feedback(input, stage, reason)

    private fun feedback(
        input: Input,
        stage: Stage,
        reason: String,
        decision: CognitiveAttentionGate.Decision? = null,
        reasoning: GoalReasoningCore.Proposal? = null,
        handoff: CognitiveStepHandoff.Verdict? = null,
        review: CognitiveEvidenceReview.Advisory? = null,
        singleActionEvidence: VoiceTaskTrace.Evidence? = null,
        goalSeenInCallerWorld: Boolean = false,
        suggestedCapabilityId: String? = null,
        reasoningInvoked: Boolean = false
    ) = Feedback(
        stage = stage,
        reason = reason,
        cognitiveTaskId = input.identity.cognitiveTaskId,
        ledgerTaskId = input.identity.ledgerTaskId,
        sessionGeneration = input.identity.sessionGeneration,
        cancellationEpoch = input.identity.cancellationEpoch,
        worldEpoch = input.identity.worldEpoch,
        attention = decision?.attention,
        behavior = decision?.proposedBehavior,
        reasoning = reasoning,
        handoff = handoff,
        review = review,
        singleActionEvidence = singleActionEvidence,
        goalSeenInCallerWorld = goalSeenInCallerWorld,
        suggestedCapabilityId = suggestedCapabilityId,
        reasoningInvoked = reasoningInvoked
    )
}
