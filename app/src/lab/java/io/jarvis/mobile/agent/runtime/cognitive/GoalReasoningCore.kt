package io.jarvis.mobile.agent.runtime.cognitive

import java.util.ArrayDeque
import java.util.Collections

/**
 * Lab-only, pure Kotlin symbolic goal reasoner. It proposes a sequence of
 * existing capability IDs. It never executes actions, grants permissions,
 * interprets user speech, accesses CELL, or reports successful device effects.
 *
 * Capability and observation provenance cannot be authenticated by this
 * function. A future trusted runtime adapter must validate them and re-check
 * OwnerGate, confirmations, permissions, and current Android state per step.
 */
object GoalReasoningCore {
    private const val MAX_CAPABILITIES = 32
    private const val MAX_STEPS = 4
    private const val MAX_VISITED_STATES = 512
    private const val MAX_KEYS_PER_SET = 64
    private val identifier = Regex("[a-z][a-z0-9_.-]{0,63}")

    data class Fact(val key: String, val value: String) {
        init {
            require(identifier.matches(key)) { "INVALID_FACT_KEY" }
            require(value.isNotBlank() && value.length <= 128) { "INVALID_FACT_VALUE" }
        }
    }

    /**
     * Caller-supplied source labels are NOT proof of actual Android state.
     * [SYNTHETIC_DIAGNOSTIC] is Lab/diagnostic-only and must never be treated
     * as a trusted device observation outside an explicit diagnostic path.
     */
    enum class Source { DEVICE_ADAPTER, MEMORY_OR_MODEL, SYNTHETIC_DIAGNOSTIC }
    data class Observation(val fact: Fact, val timestampMs: Long, val source: Source)
    data class World(val epoch: Long, val observations: List<Observation>) {
        init {
            require(epoch > 0 && observations.size <= 64) { "INVALID_WORLD" }
        }
    }

    data class Goal(
        val desired: Set<Fact>,
        val forbiddenMutationKeys: Set<String> = emptySet()
    ) {
        init {
            require(desired.isNotEmpty() && desired.size <= 8) { "INVALID_GOAL" }
            require(forbiddenMutationKeys.size <= MAX_KEYS_PER_SET &&
                forbiddenMutationKeys.all(identifier::matches)) { "INVALID_FORBIDDEN_KEY" }
        }
    }

    /** Declares a pre-reviewed Android capability. This is NOT an executable action. */
    data class Capability(
        val id: String,
        val requires: Set<Fact>,
        val predicts: Set<Fact>,
        val mutatesKeys: Set<String>,
        val requiresOwnerConfirmation: Boolean = false
    ) {
        init {
            require(identifier.matches(id)) { "INVALID_CAPABILITY_ID" }
            require(requires.size <= 8 && predicts.isNotEmpty() && predicts.size <= 8) { "INVALID_CAPABILITY_FACTS" }
            require(mutatesKeys.size <= MAX_KEYS_PER_SET &&
                mutatesKeys.all(identifier::matches)) { "INVALID_MUTATION_KEY" }
            require(predicts.map { it.key }.toSet().size == predicts.size) { "CONFLICTING_EFFECTS" }
            require(requires.map { it.key }.toSet().size == requires.size) { "INVALID_PRECONDITIONS" }
            require(mutatesKeys.containsAll(predicts.map { it.key })) { "UNDECLARED_EFFECT" }
        }
    }

    data class StepProposal(
        val capabilityId: String,
        val requiresOwnerConfirmation: Boolean,
        val expectedEffects: Set<Fact>
    )

    sealed interface Proposal {
        data class Plan(
            val worldEpoch: Long,
            val steps: List<StepProposal>,
            val requiresIndependentVerification: Boolean = true
        ) : Proposal
        data class AlreadyObserved(val worldEpoch: Long) : Proposal
        data class CannotPlan(val reason: Reason) : Proposal
    }

    enum class Reason { CONTRADICTORY_GOAL, CONTRADICTORY_OBSERVATIONS, NO_SAFE_PLAN, SEARCH_BUDGET_EXCEEDED }

    /**
     * Forward breadth-first search composes declared effects and preconditions.
     * Predicted effects are only hypotheses; no predicted value is ever turned
     * into a verified device observation here. The plan cannot be dispatched.
     */
    fun propose(
        goal: Goal,
        world: World,
        capabilities: List<Capability>,
        nowMs: Long,
        maxAgeMs: Long = 5_000,
        maxSteps: Int = MAX_STEPS
    ): Proposal {
        require(nowMs >= 0 && maxAgeMs in 0..60_000) { "INVALID_TIME_BOUND" }
        require(maxSteps in 1..MAX_STEPS) { "INVALID_PLAN_BUDGET" }
        require(capabilities.size <= MAX_CAPABILITIES) { "CAPABILITY_LIMIT_EXCEEDED" }
        // Goal and World can also retain caller-owned mutable collections. Freeze
        // and revalidate them before reasoning; an emptied goal must not become
        // vacuously AlreadyObserved, nor an oversized world bypass its limit.
        val stableGoal = goal.copy(
            desired = goal.desired.toSet(),
            forbiddenMutationKeys = goal.forbiddenMutationKeys.toSet()
        )
        val stableWorld = world.copy(observations = world.observations.toList())
        // Caller-owned mutable sets can change after Capability.init validation.
        // Snapshot and revalidate each declaration before composing proposals.
        val stableCapabilities = capabilities.map { capability ->
            capability.copy(
                requires = capability.requires.toSet(),
                predicts = capability.predicts.toSet(),
                mutatesKeys = capability.mutatesKeys.toSet()
            )
        }
        require(stableCapabilities.size <= MAX_CAPABILITIES) { "CAPABILITY_LIMIT_EXCEEDED" }
        require(stableCapabilities.map { it.id }.toSet().size == stableCapabilities.size) { "DUPLICATE_CAPABILITY" }

        val required = stableGoal.desired.groupBy { it.key }
        if (required.any { (_, values) -> values.map { it.value }.toSet().size > 1 }) {
            return Proposal.CannotPlan(Reason.CONTRADICTORY_GOAL)
        }
        // A goal that requires a mutation explicitly forbidden by the user is impossible
        // unless the required fact is already freshly observed.
        val current = linkedMapOf<String, String>()
        val fresh = stableWorld.observations.filter {
            it.source == Source.DEVICE_ADAPTER && it.timestampMs in 0..nowMs &&
                nowMs - it.timestampMs <= maxAgeMs
        }
        for (observation in fresh) {
            val key = observation.fact.key
            val old = current.put(key, observation.fact.value)
            if (old != null && old != observation.fact.value) {
                return Proposal.CannotPlan(Reason.CONTRADICTORY_OBSERVATIONS)
            }
        }
        fun satisfied(state: Map<String, String>) = stableGoal.desired.all { state[it.key] == it.value }
        if (satisfied(current)) return Proposal.AlreadyObserved(stableWorld.epoch)

        val safe = stableCapabilities.filter { candidate ->
            candidate.mutatesKeys.none { it in stableGoal.forbiddenMutationKeys }
        }.sortedBy { it.id }
        data class Node(val state: Map<String, String>, val path: List<Capability>)
        val queue = ArrayDeque<Node>()
        val visited = hashSetOf<Map<String, String>>()
        queue.addLast(Node(current.toMap(), emptyList()))
        visited.add(current.toMap())
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.path.size >= maxSteps) continue
            for (capability in safe) {
                if (!capability.requires.all { node.state[it.key] == it.value }) continue
                val next = node.state.toMutableMap()
                // Mutated keys without a modeled result become UNKNOWN. Carrying
                // their old values across a hypothetical action would allow a
                // later step to rely on preconditions that may no longer hold.
                capability.mutatesKeys.forEach(next::remove)
                capability.predicts.forEach { next[it.key] = it.value }
                if (next == node.state) continue
                val frozen = next.toMap()
                if (!visited.add(frozen)) continue
                val path = node.path + capability
                if (satisfied(frozen)) return Proposal.Plan(
                    worldEpoch = stableWorld.epoch,
                    // The proposal may be observed by other Lab areas; never expose
                    // writable collections that can silently rewrite its meaning.
                    steps = Collections.unmodifiableList(path.map {
                        StepProposal(it.id, it.requiresOwnerConfirmation,
                            Collections.unmodifiableSet(it.predicts.toSet()))
                    })
                )
                if (visited.size >= MAX_VISITED_STATES) {
                    return Proposal.CannotPlan(Reason.SEARCH_BUDGET_EXCEEDED)
                }
                queue.addLast(Node(frozen, path))
            }
        }
        return Proposal.CannotPlan(Reason.NO_SAFE_PLAN)
    }
}
