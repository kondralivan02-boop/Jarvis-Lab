package io.jarvis.mobile.agent.runtime.cognitive

/** Host-only: caller-controlled key sets must remain bounded, including after construction. */
fun main() {
    val core = GoalReasoningCore
    val target = GoalReasoningCore.Fact("device.ready", "yes")
    val world = GoalReasoningCore.World(41, emptyList())
    val guards = (0 until 64).map { "guard.key$it" }.toMutableSet()
    val mutations = (0 until 63).map { "device.other$it" }.toMutableSet().apply { add(target.key) }
    var checks = 0
    fun checkCase(condition: Boolean, label: String) { check(condition) { label }; checks++ }
    fun rejects(label: String, block: () -> Unit) {
        checkCase(runCatching(block).exceptionOrNull() is IllegalArgumentException, label)
    }
    val goal = GoalReasoningCore.Goal(setOf(target), guards)
    val capability = GoalReasoningCore.Capability("device.set_ready", emptySet(), setOf(target), mutations)
    fun propose(g: GoalReasoningCore.Goal = goal, c: GoalReasoningCore.Capability = capability) =
        core.propose(g, world, listOf(c), nowMs = 1_000)

    checkCase(propose() is GoalReasoningCore.Proposal.Plan, "64-key boundaries remain usable")
    rejects("65 forbidden keys rejected at construction") {
        GoalReasoningCore.Goal(setOf(target), guards + "guard.overflow")
    }
    rejects("65 mutation keys rejected at construction") {
        GoalReasoningCore.Capability("device.overflow", emptySet(), setOf(target), mutations + "device.overflow")
    }
    guards.add("guard.overflow")
    rejects("post-construction forbidden expansion rejected") { propose() }
    guards.remove("guard.overflow")
    mutations.add("device.overflow")
    rejects("post-construction mutation expansion rejected") { propose() }
    mutations.remove("device.overflow")
    val plan = propose() as GoalReasoningCore.Proposal.Plan
    checkCase(plan.worldEpoch == 41L && plan.requiresIndependentVerification,
        "restored valid declarations preserve epoch and verification")
    checkCase(plan.steps.single().expectedEffects == setOf(target), "no extra predicted effects")
    println("COGNITIVE CORE KEY SET BOUNDS CONTRACT: PASS; checks=$checks; android=NOT_RUN; dispatches=0")
}
