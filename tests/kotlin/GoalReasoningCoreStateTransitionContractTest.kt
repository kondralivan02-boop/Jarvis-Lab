package io.jarvis.mobile.agent.runtime.cognitive

import kotlin.random.Random

/** Host-only, deterministic model-based check. No Android runtime or action execution. */
fun main() {
    val core = GoalReasoningCore
    val random = Random(20261024)
    val keys = listOf("device.a", "device.b", "device.c")
    fun fact(key: String, value: Int) = GoalReasoningCore.Fact(key, value.toString())
    fun satisfied(state: Map<String, String>, goal: GoalReasoningCore.Goal) =
        goal.desired.all { state[it.key] == it.value }

    // Independent bounded enumeration: unlike production BFS, does not deduplicate states.
    fun exhaustiveLength(
        initial: Map<String, String>, goal: GoalReasoningCore.Goal,
        capabilities: List<GoalReasoningCore.Capability>, limit: Int
    ): Int? {
        if (satisfied(initial, goal)) return 0
        var frontier = listOf(initial)
        repeat(limit) { depth ->
            val nextFrontier = ArrayList<Map<String, String>>()
            for (state in frontier) for (cap in capabilities) {
                if (cap.mutatesKeys.any { it in goal.forbiddenMutationKeys }) continue
                if (!cap.requires.all { state[it.key] == it.value }) continue
                val next = state.toMutableMap()
                for (key in cap.mutatesKeys) next.remove(key)
                for (effect in cap.predicts) next[effect.key] = effect.value
                if (next == state) continue
                if (satisfied(next, goal)) return depth + 1
                nextFrontier.add(next.toMap())
            }
            frontier = nextFrontier
        }
        return null
    }

    var assertions = 0
    // If a capability changes a key without predicting its new value, a later
    // capability must not rely on that key's previously observed value.
    val initial = GoalReasoningCore.World(1, listOf(
        GoalReasoningCore.Observation(fact("device.a", 1), 1_000, GoalReasoningCore.Source.DEVICE_ADAPTER),
        GoalReasoningCore.Observation(fact("device.b", 1), 1_000, GoalReasoningCore.Source.DEVICE_ADAPTER)
    ))
    val clearsUnpredicted = GoalReasoningCore.Capability("contract.clear", setOf(fact("device.a", 1)),
        setOf(fact("device.a", 0)), setOf("device.a", "device.b"))
    val reliesOnStale = GoalReasoningCore.Capability("contract.stale", setOf(fact("device.a", 0), fact("device.b", 1)),
        setOf(fact("device.c", 1)), setOf("device.c"))
    check(core.propose(GoalReasoningCore.Goal(setOf(fact("device.c", 1))), initial,
        listOf(clearsUnpredicted, reliesOnStale), 1_500) ==
        GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN)) {
        "an unpredicted mutation must invalidate the stale precondition"
    }
    assertions++
    repeat(240) { scenario ->
        val trusted = keys.filter { random.nextBoolean() }.associateWith { random.nextInt(2).toString() }
        val observations = trusted.map { (key, value) ->
            GoalReasoningCore.Observation(GoalReasoningCore.Fact(key, value), 1_000,
                GoalReasoningCore.Source.DEVICE_ADAPTER)
        } + keys.map { key ->
            // Memory is intentionally contradictory and must not enter trusted state.
            GoalReasoningCore.Observation(fact(key, 1 - (trusted[key]?.toInt() ?: 0)), 1_000,
                GoalReasoningCore.Source.MEMORY_OR_MODEL)
        }
        val world = GoalReasoningCore.World(100L + scenario, observations)
        val desired = keys.shuffled(random).take(random.nextInt(1, 3))
            .map { fact(it, random.nextInt(2)) }.toSet()
        val forbidden = keys.filter { random.nextInt(4) == 0 }.toSet()
        val goal = GoalReasoningCore.Goal(desired, forbidden)
        val caps = (0 until random.nextInt(1, 9)).map { index ->
            val effectKey = keys.random(random)
            val required = keys.filter { random.nextInt(3) == 0 }
                .map { fact(it, random.nextInt(2)) }.toSet()
            val changed = setOf(effectKey) + keys.filter { random.nextInt(5) == 0 }
            GoalReasoningCore.Capability(
                id = "contract.step$index", requires = required,
                predicts = setOf(fact(effectKey, random.nextInt(2))),
                mutatesKeys = changed,
                requiresOwnerConfirmation = random.nextBoolean()
            )
        }
        val expected = exhaustiveLength(trusted, goal, caps, 4)
        val result = core.propose(goal, world, caps, nowMs = 1_500)
        val reversed = core.propose(goal, world, caps.reversed(), nowMs = 1_500)
        check(result == reversed) { "scenario $scenario: input ordering changed the result" }
        assertions++
        when (result) {
            is GoalReasoningCore.Proposal.AlreadyObserved -> {
                check(expected == 0 && result.worldEpoch == world.epoch) {
                    "scenario $scenario: untrusted/incorrect already-observed result"
                }
            }
            is GoalReasoningCore.Proposal.CannotPlan -> {
                check(expected == null && result.reason == GoalReasoningCore.Reason.NO_SAFE_PLAN) {
                    "scenario $scenario: missed a safe bounded plan ($expected): $result"
                }
            }
            is GoalReasoningCore.Proposal.Plan -> {
                check(expected == result.steps.size && result.steps.size in 1..4 &&
                    result.worldEpoch == world.epoch && result.requiresIndependentVerification) {
                    "scenario $scenario: nonminimal or incorrectly attributed plan"
                }
                val state = trusted.toMutableMap()
                for (step in result.steps) {
                    val cap = caps.single { it.id == step.capabilityId }
                    check(cap.mutatesKeys.none { it in forbidden } &&
                        cap.requires.all { state[it.key] == it.value } &&
                        step.expectedEffects == cap.predicts &&
                        step.requiresOwnerConfirmation == cap.requiresOwnerConfirmation) {
                        "scenario $scenario: step bypassed constraint or used invalid precondition"
                    }
                    cap.mutatesKeys.forEach(state::remove)
                    cap.predicts.forEach { state[it.key] = it.value }
                }
                check(satisfied(state, goal)) { "scenario $scenario: plan does not reach goal" }
            }
        }
        assertions++
    }
    println("COGNITIVE CORE STATE TRANSITION CONTRACT: PASS; scenarios=240+1; assertions=$assertions; android=NOT_RUN; dispatches=0")
}
