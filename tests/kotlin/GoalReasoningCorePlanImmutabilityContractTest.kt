package io.jarvis.mobile.agent.runtime.cognitive

/** Host-only: proposals must not expose writable nested collections to downstream observers. */
fun main() {
    val core = GoalReasoningCore
    val first = GoalReasoningCore.Fact("device.first", "on")
    val second = GoalReasoningCore.Fact("device.second", "on")
    val extra = GoalReasoningCore.Fact("device.extra", "on")
    val stepOne = GoalReasoningCore.Capability("contract.first", emptySet(), setOf(first), setOf(first.key))
    val stepTwo = GoalReasoningCore.Capability(
        "contract.second", setOf(first), setOf(second, extra), setOf(second.key, extra.key),
        requiresOwnerConfirmation = true
    )
    val plan = core.propose(
        GoalReasoningCore.Goal(setOf(second)), GoalReasoningCore.World(27, emptyList()), listOf(stepOne, stepTwo),
        nowMs = 1_000
    ) as GoalReasoningCore.Proposal.Plan
    var checks = 0
    fun checkCase(condition: Boolean, label: String) { check(condition) { label }; checks++ }
    checkCase(plan.worldEpoch == 27L, "world epoch retained")
    checkCase(plan.requiresIndependentVerification, "verification flag retained")
    checkCase(plan.steps.map { it.capabilityId } == listOf("contract.first", "contract.second"), "step order retained")
    checkCase(plan.steps.last().requiresOwnerConfirmation, "confirmation retained")
    checkCase(plan.steps.last().expectedEffects == setOf(second, extra), "predicted effects retained")
    checkCase(runCatching { (plan.steps as MutableList).clear() }.exceptionOrNull() is UnsupportedOperationException,
        "returned plan steps must be read-only")
    checkCase(runCatching { (plan.steps.last().expectedEffects as MutableSet).clear() }.exceptionOrNull() is UnsupportedOperationException,
        "returned expected effects must be read-only")
    checkCase(plan.steps.size == 2 && plan.steps.last().expectedEffects == setOf(second, extra),
        "rejected mutations must leave proposal intact")
    println("COGNITIVE CORE PLAN IMMUTABILITY CONTRACT: PASS; checks=$checks; android=NOT_RUN; dispatches=0")
}
