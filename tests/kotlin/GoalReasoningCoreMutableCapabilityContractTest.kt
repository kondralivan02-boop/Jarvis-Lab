package io.jarvis.mobile.agent.runtime.cognitive

/** Host-only: caller-owned mutable capability sets must not bypass constructor checks. */
fun main() {
    val core = GoalReasoningCore
    fun fact(key: String, value: String) = GoalReasoningCore.Fact(key, value)
    fun propose(capability: GoalReasoningCore.Capability, goal: GoalReasoningCore.Fact) =
        core.propose(
            GoalReasoningCore.Goal(setOf(goal)), GoalReasoningCore.World(1, emptyList()),
            listOf(capability), nowMs = 1_000
        )
    var checks = 0
    fun rejects(label: String, block: () -> Unit) {
        check(runCatching(block).exceptionOrNull() is IllegalArgumentException) { label }
        checks++
    }
    val predicted = mutableSetOf(fact("device.a", "on"))
    val effects = mutableSetOf("device.a")
    val capability = GoalReasoningCore.Capability("contract.set", emptySet(), predicted, effects)
    predicted.add(fact("device.b", "on")) // No declaration of device.b in mutatesKeys.
    rejects("post-construction undeclared effect must fail closed") {
        propose(capability, fact("device.b", "on"))
    }
    predicted.remove(fact("device.b", "on"))
    effects.clear() // No declaration even for the original predicted key.
    rejects("post-construction removed mutation declaration must fail closed") {
        propose(capability, fact("device.a", "on"))
    }
    effects.add("device.a")
    val duplicate = mutableSetOf(fact("device.a", "on"))
    val second = GoalReasoningCore.Capability("contract.duplicate", emptySet(), duplicate,
        mutableSetOf("device.a"))
    duplicate.add(fact("device.a", "off"))
    rejects("post-construction contradictory predicted values must fail closed") {
        propose(second, fact("device.a", "off"))
    }
    val requires = mutableSetOf(fact("device.a", "on"))
    val third = GoalReasoningCore.Capability("contract.requires", requires,
        setOf(fact("device.b", "on")), setOf("device.b"))
    requires.add(fact("device.a", "off"))
    rejects("post-construction conflicting preconditions must fail closed") {
        propose(third, fact("device.b", "on"))
    }
    val expanded = mutableSetOf(fact("device.a", "on"))
    val fourth = GoalReasoningCore.Capability("contract.bounded", emptySet(), expanded,
        (0..8).map { "device.$it" }.toSet() + "device.a")
    repeat(8) { expanded.add(fact("device.$it", "on")) }
    rejects("post-construction effect count beyond the limit must fail closed") {
        propose(fourth, fact("device.a", "on"))
    }
    val stablePredicted = mutableSetOf(fact("device.a", "on"))
    val stableEffects = mutableSetOf("device.a")
    val stable = GoalReasoningCore.Capability("contract.stable", emptySet(), stablePredicted, stableEffects)
    val proposal = propose(stable, fact("device.a", "on")) as GoalReasoningCore.Proposal.Plan
    stablePredicted.clear()
    stableEffects.clear()
    check(proposal.steps.single().expectedEffects == setOf(fact("device.a", "on"))) {
        "returned plan must not alias mutable caller-owned effect set"
    }
    checks++
    println("COGNITIVE CORE MUTABLE CAPABILITY CONTRACT: PASS; checks=$checks; android=NOT_RUN; dispatches=0")
}
