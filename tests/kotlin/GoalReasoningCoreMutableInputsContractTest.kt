package io.jarvis.mobile.agent.runtime.cognitive

/** Host-only: revalidate caller-owned goal/world collections before reasoning. */
fun main() {
    val core = GoalReasoningCore
    val target = GoalReasoningCore.Fact("device.a", "on")
    val capability = GoalReasoningCore.Capability("device.set_a", emptySet(), setOf(target), setOf(target.key))
    val trusted = GoalReasoningCore.Observation(target, 1_000, GoalReasoningCore.Source.DEVICE_ADAPTER)
    var checks = 0
    fun propose(goal: GoalReasoningCore.Goal, world: GoalReasoningCore.World =
        GoalReasoningCore.World(1, emptyList())) = core.propose(goal, world, listOf(capability), nowMs = 1_000)
    fun rejects(label: String, block: () -> Unit) {
        check(runCatching(block).exceptionOrNull() is IllegalArgumentException) { label }
        checks++
    }
    val cleared = mutableSetOf(target)
    val emptyAfterConstruction = GoalReasoningCore.Goal(cleared)
    cleared.clear()
    rejects("cleared desired facts must not become AlreadyObserved") {
        propose(emptyAfterConstruction)
    }

    val expanded = mutableSetOf(target)
    val tooManyAfterConstruction = GoalReasoningCore.Goal(expanded)
    repeat(8) { expanded.add(GoalReasoningCore.Fact("device.extra$it", "on")) }
    rejects("expanded goal must respect the original eight-fact bound") {
        propose(tooManyAfterConstruction)
    }

    val forbidden = mutableSetOf<String>()
    val invalidAfterConstruction = GoalReasoningCore.Goal(setOf(target), forbidden)
    forbidden.add("INVALID KEY")
    rejects("mutated forbidden keys must be revalidated") {
        propose(invalidAfterConstruction)
    }

    val observations = mutableListOf(trusted)
    val oversizedAfterConstruction = GoalReasoningCore.World(17, observations)
    repeat(64) { observations.add(trusted) }
    rejects("expanded world must respect the 64-observation bound") {
        propose(GoalReasoningCore.Goal(setOf(target)), oversizedAfterConstruction)
    }

    val validForbidden = mutableSetOf<String>()
    val stillValid = GoalReasoningCore.Goal(setOf(target), validForbidden)
    validForbidden.add(target.key)
    check(propose(stillValid) == GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN)) {
        "valid post-construction forbidden mutation must still inhibit a plan"
    }
    checks++

    val validObservations = mutableListOf(trusted)
    val validWorld = GoalReasoningCore.World(19, validObservations)
    check(propose(GoalReasoningCore.Goal(setOf(target)), validWorld) ==
        GoalReasoningCore.Proposal.AlreadyObserved(19)) { "valid fresh observation lost" }
    checks++
    validObservations.clear()
    check(propose(GoalReasoningCore.Goal(setOf(target)), validWorld) is GoalReasoningCore.Proposal.Plan) {
        "valid post-construction observation change must be evaluated at call time"
    }
    checks++
    println("COGNITIVE CORE MUTABLE INPUTS CONTRACT: PASS; checks=$checks; android=NOT_RUN; dispatches=0")
}
