package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Stage C Lab-only gate: Continuity + structured meaning Candidate → owned
 * symbolic proposal. The only public way to read a plan is [revealIfOwned],
 * which re-checks the live owner. No Android execution path is opened.
 *
 * LIVE_INTEGRATION_ENABLED stays false.
 *
 * [LiveState] levels (E1):
 * 1. Synthetic test state (caller-supplied sampler in JVM tests)
 * 2. Verified task currency (this LiveState matched against the live Binding)
 * 3. Android action authority — OwnerGate / AndroidOperationAuthority (NOT here)
 *
 * LiveState is never proof of Android authorization.
 */
object TaskOwnedReasoningGate {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false
    private const val MAX_STEPS = 4
    private const val VOLUME_CAPABILITY = "audio.media.set_volume"
    private const val VOLUME_INDEX = "audio.media.volume.index"

    /**
     * Task-currency sampler only (levels 1–2). Not Android authorization.
     */
    data class LiveState(
        val active: Boolean,
        val sessionGeneration: Long,
        val requestGeneration: Long,
        val cancellationEpoch: Long,
        val meaningRevision: Long,
        val worldEpoch: Long
    )

    enum class Rejection {
        NON_USER_MEANING,
        ID_MISMATCH,
        WORLD_EPOCH_MISMATCH,
        STALE_OWNER,
        STALE_BIND,
        FORGED_CANDIDATE,
        CANCELLED_DURING_REASONING,
        NO_OWNER,
        TAMPERED_PROPOSAL
    }

    class OwnedBinding private constructor(
        val binding: TaskOwnershipContract.Binding,
        internal val goal: GoalReasoningCore.Goal,
        internal val capability: GoalReasoningCore.Capability
    ) {
        val shadowTaskId: Long get() = binding.identity.shadowTaskId
        val cognitiveTaskId: Long get() = binding.identity.cognitiveTaskId
        val meaningRevision: Long get() = binding.identity.meaningRevision
        val authorityGranted: Boolean get() = false
        val deviceEffectVerified: Boolean get() = false
        val androidDispatched: Boolean get() = false
        val taskCompleted: Boolean get() = false

        companion object {
            internal fun create(
                binding: TaskOwnershipContract.Binding,
                goal: GoalReasoningCore.Goal,
                capability: GoalReasoningCore.Capability
            ): OwnedBinding = OwnedBinding(binding, goal, capability)
        }
    }

    sealed interface BindVerdict {
        data object Disabled : BindVerdict
        data class Rejected(val reason: Rejection) : BindVerdict
        class Bound internal constructor(val owned: OwnedBinding) : BindVerdict
    }

    sealed interface Verdict {
        data object Disabled : Verdict
        data class Rejected(val reason: Rejection) : Verdict
        /** Opaque token. Plan bytes are only readable via [revealIfOwned]. */
        class OwnedProposal private constructor(
            internal val binding: TaskOwnershipContract.Binding,
            private val sealedPlan: GoalReasoningCore.Proposal,
            internal val expectedCapabilityId: String,
            internal val expectedWorldEpoch: Long
        ) : Verdict {
            val authorityGranted: Boolean get() = false
            val deviceEffectVerified: Boolean get() = false
            val androidDispatched: Boolean get() = false
            val taskCompleted: Boolean get() = false

            /** Only [revealIfOwned] unwraps the sealed plan after a live check. */
            internal fun unwrapPlan(): GoalReasoningCore.Proposal = sealedPlan

            companion object {
                internal fun create(
                    binding: TaskOwnershipContract.Binding,
                    proposal: GoalReasoningCore.Proposal,
                    expectedCapabilityId: String,
                    expectedWorldEpoch: Long
                ): OwnedProposal = OwnedProposal(
                    binding, proposal, expectedCapabilityId, expectedWorldEpoch
                )
            }
        }
    }

    sealed interface RevealVerdict {
        data object Disabled : RevealVerdict
        data class Rejected(val reason: Rejection) : RevealVerdict
        class Revealed internal constructor(
            val proposal: GoalReasoningCore.Proposal,
            val shadowTaskId: Long,
            val cognitiveTaskId: Long,
            val meaningRevision: Long
        ) : RevealVerdict {
            val authorityGranted: Boolean get() = false
            val deviceEffectVerified: Boolean get() = false
            val androidDispatched: Boolean get() = false
            val taskCompleted: Boolean get() = false
        }
    }

    fun runtimeEntry(): Verdict = Verdict.Disabled

    /**
     * Issues the single live owner for this continuity + candidate pair.
     * Refuses to replace a fresher live owner for the same shadow task.
     * Does not propose and does not dispatch.
     */
    /**
     * Issues the live owner on the **explicit** [ownership] store.
     * Missing/ambiguous realm is not allowed — callers must pass the Store
     * (production or a private diagnostic store). No ThreadLocal fallback.
     */
    fun bindOwnership(
        continuity: TaskContinuityBridge.Verdict.Continuity,
        candidate: CognitiveVolumeMeaningPort.Verdict.Candidate,
        ownership: TaskOwnershipContract.Store,
        live: (() -> LiveState)? = null
    ): BindVerdict {
        if (LIVE_INTEGRATION_ENABLED) return BindVerdict.Disabled
        // Provenance is on the shadow token. A Continuity.copy cannot launder MODEL.
        if (continuity.shadow.meaningOrigin != TaskContinuityBridge.MeaningOrigin.USER_TURN ||
            continuity.meaningOrigin != TaskContinuityBridge.MeaningOrigin.USER_TURN) {
            return BindVerdict.Rejected(Rejection.NON_USER_MEANING)
        }
        if (continuity.shadow.taskId == continuity.cognitive.cognitiveTaskId ||
            continuity.shadow.taskId == continuity.cognitive.ledgerTaskId ||
            continuity.cognitive.cognitiveTaskId == continuity.cognitive.ledgerTaskId) {
            return BindVerdict.Rejected(Rejection.ID_MISMATCH)
        }
        if (candidate.shadowTaskId != continuity.shadow.taskId ||
            candidate.meaningRevision != continuity.shadow.meaningRevision) {
            return BindVerdict.Rejected(Rejection.ID_MISMATCH)
        }
        if (candidate.worldEpoch != continuity.cognitive.worldEpoch) {
            return BindVerdict.Rejected(Rejection.WORLD_EPOCH_MISMATCH)
        }
        if (!isVolumeCandidate(candidate)) {
            return BindVerdict.Rejected(Rejection.FORGED_CANDIDATE)
        }
        live?.invoke()?.let { state ->
            if (!state.active ||
                state.sessionGeneration != continuity.cognitive.sessionGeneration ||
                state.requestGeneration != continuity.shadow.requestGeneration ||
                state.cancellationEpoch != continuity.cognitive.cancellationEpoch ||
                state.meaningRevision != continuity.shadow.meaningRevision ||
                state.worldEpoch != continuity.cognitive.worldEpoch) {
                return BindVerdict.Rejected(Rejection.STALE_OWNER)
            }
        }
        val existing = ownership.liveOwner()
        if (existing != null &&
            existing.identity.shadowTaskId == continuity.shadow.taskId &&
            continuity.shadow.requestGeneration < existing.identity.requestGeneration) {
            return BindVerdict.Rejected(Rejection.STALE_BIND)
        }
        return try {
            val binding = ownership.issue(
                shadowTaskId = continuity.shadow.taskId,
                cognitiveTaskId = continuity.cognitive.cognitiveTaskId,
                ledgerTaskId = continuity.cognitive.ledgerTaskId,
                sessionGeneration = continuity.cognitive.sessionGeneration,
                requestGeneration = continuity.shadow.requestGeneration,
                cancellationEpoch = continuity.cognitive.cancellationEpoch,
                meaningRevision = candidate.meaningRevision,
                worldEpoch = candidate.worldEpoch
            )
            BindVerdict.Bound(OwnedBinding.create(binding, candidate.goal, candidate.capability))
        } catch (_: IllegalArgumentException) {
            BindVerdict.Rejected(Rejection.ID_MISMATCH)
        }
    }

    fun proposeIfOwned(
        owned: OwnedBinding,
        live: () -> LiveState,
        world: GoalReasoningCore.World,
        nowMs: Long
    ): Verdict {
        if (LIVE_INTEGRATION_ENABLED) return Verdict.Disabled
        val binding = owned.binding
        if (!isVolumeCapability(owned.capability) ||
            owned.goal.desired.any { it.key != VOLUME_INDEX }) {
            return Verdict.Rejected(Rejection.FORGED_CANDIDATE)
        }
        if (owned.shadowTaskId != binding.identity.shadowTaskId ||
            owned.cognitiveTaskId != binding.identity.cognitiveTaskId ||
            owned.meaningRevision != binding.identity.meaningRevision) {
            return Verdict.Rejected(Rejection.TAMPERED_PROPOSAL)
        }
        return proposeUnderBinding(
            binding = binding,
            goal = owned.goal,
            capabilities = listOf(owned.capability),
            expectedCapabilityId = owned.capability.id,
            live = live,
            world = world,
            nowMs = nowMs
        )
    }

    /**
     * Isolated-cycle path: reason only while [binding] is the live owner.
     * Accepts the Stage C demo capability set already bound for the task
     * (not limited to volume). Still grants no Android authority.
     */
    fun proposeIfBoundOwner(
        binding: TaskOwnershipContract.Binding,
        goal: GoalReasoningCore.Goal,
        capabilities: List<GoalReasoningCore.Capability>,
        live: () -> LiveState,
        world: GoalReasoningCore.World,
        nowMs: Long
    ): Verdict {
        if (LIVE_INTEGRATION_ENABLED) return Verdict.Disabled
        if (capabilities.isEmpty() || capabilities.size > MAX_STEPS * 8) {
            return Verdict.Rejected(Rejection.FORGED_CANDIDATE)
        }
        val expectedId = capabilities.first().id
        return proposeUnderBinding(
            binding = binding,
            goal = goal,
            capabilities = capabilities,
            expectedCapabilityId = expectedId,
            live = live,
            world = world,
            nowMs = nowMs
        )
    }

    private fun proposeUnderBinding(
        binding: TaskOwnershipContract.Binding,
        goal: GoalReasoningCore.Goal,
        capabilities: List<GoalReasoningCore.Capability>,
        expectedCapabilityId: String,
        live: () -> LiveState,
        world: GoalReasoningCore.World,
        nowMs: Long
    ): Verdict {
        val before = live()
        val early = ownershipRejection(binding, before) ?: worldRejection(binding, before, world)
        if (early != null) return early
        val proposal = GoalReasoningCore.propose(
            goal, world, capabilities, nowMs, maxSteps = MAX_STEPS
        )
        val after = live()
        ownershipRejection(binding, after)?.let { rejected ->
            return if (rejected.reason == Rejection.STALE_OWNER ||
                rejected.reason == Rejection.NO_OWNER
            ) Verdict.Rejected(Rejection.CANCELLED_DURING_REASONING) else rejected
        }
        worldRejection(binding, after, world)?.let { return it }
        if (!proposalMatchesCapability(proposal, expectedCapabilityId, binding.identity.worldEpoch)) {
            // Multi-capability cycle plans may step through the first capability id only.
            if (proposal is GoalReasoningCore.Proposal.Plan) {
                val ids = capabilities.map { it.id }.toSet()
                if (proposal.worldEpoch != binding.identity.worldEpoch ||
                    proposal.steps.isEmpty() ||
                    proposal.steps.any { it.capabilityId !in ids }
                ) {
                    return Verdict.Rejected(Rejection.FORGED_CANDIDATE)
                }
            } else if (proposal !is GoalReasoningCore.Proposal.AlreadyObserved &&
                proposal !is GoalReasoningCore.Proposal.CannotPlan
            ) {
                return Verdict.Rejected(Rejection.FORGED_CANDIDATE)
            }
        }
        return Verdict.OwnedProposal.create(
            binding = binding,
            proposal = proposal,
            expectedCapabilityId = expectedCapabilityId,
            expectedWorldEpoch = binding.identity.worldEpoch
        )
    }

    /**
     * Sole public unwrap of an [Verdict.OwnedProposal]. Re-checks the live
     * owner and sealed content. Still grants no Android authority.
     */
    fun revealIfOwned(
        token: Verdict.OwnedProposal,
        live: () -> LiveState
    ): RevealVerdict {
        if (LIVE_INTEGRATION_ENABLED) return RevealVerdict.Disabled
        val state = live()
        ownershipRejection(token.binding, state)?.let {
            return RevealVerdict.Rejected(it.reason)
        }
        val proposal = token.unwrapPlan()
        if (!proposalMatchesCapability(
                proposal, token.expectedCapabilityId, token.expectedWorldEpoch
            )) {
            return RevealVerdict.Rejected(Rejection.TAMPERED_PROPOSAL)
        }
        val id = token.binding.identity
        return RevealVerdict.Revealed(
            proposal = proposal,
            shadowTaskId = id.shadowTaskId,
            cognitiveTaskId = id.cognitiveTaskId,
            meaningRevision = id.meaningRevision
        )
    }

    private fun isVolumeCandidate(candidate: CognitiveVolumeMeaningPort.Verdict.Candidate): Boolean =
        isVolumeCapability(candidate.capability) &&
            candidate.goal.desired.isNotEmpty() &&
            candidate.goal.desired.all { it.key == VOLUME_INDEX }

    private fun isVolumeCapability(capability: GoalReasoningCore.Capability): Boolean =
        capability.id == VOLUME_CAPABILITY &&
            capability.mutatesKeys == setOf(VOLUME_INDEX) &&
            capability.predicts.isNotEmpty() &&
            capability.predicts.all { it.key == VOLUME_INDEX }

    private fun proposalMatchesCapability(
        proposal: GoalReasoningCore.Proposal,
        capabilityId: String,
        worldEpoch: Long
    ): Boolean = when (proposal) {
        is GoalReasoningCore.Proposal.Plan ->
            proposal.worldEpoch == worldEpoch &&
                proposal.steps.isNotEmpty() &&
                proposal.steps.all { it.capabilityId == capabilityId }
        is GoalReasoningCore.Proposal.AlreadyObserved ->
            proposal.worldEpoch == worldEpoch
        is GoalReasoningCore.Proposal.CannotPlan -> true
    }

    private fun ownershipRejection(
        binding: TaskOwnershipContract.Binding,
        live: LiveState
    ): Verdict.Rejected? {
        // Compare against the binding's own store (A2.2) — not a foreign realm.
        if (binding.store.liveOwner() !== binding) {
            return Verdict.Rejected(Rejection.NO_OWNER)
        }
        if (!binding.current(
                live.active,
                live.sessionGeneration,
                live.requestGeneration,
                live.cancellationEpoch,
                live.meaningRevision,
                live.worldEpoch
            )) {
            return Verdict.Rejected(Rejection.STALE_OWNER)
        }
        return null
    }

    private fun worldRejection(
        binding: TaskOwnershipContract.Binding,
        live: LiveState,
        world: GoalReasoningCore.World
    ): Verdict.Rejected? {
        if (world.epoch != binding.identity.worldEpoch || world.epoch != live.worldEpoch) {
            return Verdict.Rejected(Rejection.WORLD_EPOCH_MISMATCH)
        }
        return null
    }
}
