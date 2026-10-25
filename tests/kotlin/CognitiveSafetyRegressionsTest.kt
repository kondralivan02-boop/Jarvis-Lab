package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.FakeWorldReasoningCycle as Cycle

private fun f(key: String, value: String) = Core.Fact(key, value)

fun main() {
    // CG-01: an operation's unmodelled declared mutation must invalidate old facts.
    val home = f("ui.screen", "home")
    val details = f("ui.screen", "details")
    val authorized = f("ui.session", "authorized")
    val done = f("task.completed", "true")
    val world = Core.World(7, listOf(home, authorized).map { Core.Observation(it, 1_000, Core.Source.DEVICE_ADAPTER) })
    val capabilities = listOf(
        Core.Capability("open_details", setOf(home), setOf(details), setOf("ui.screen", "ui.session")),
        Core.Capability("finish", setOf(details, authorized), setOf(done), setOf("task.completed"))
    )
    val unsafe = Core.propose(Core.Goal(setOf(done)), world, capabilities, nowMs = 1_000)
    check(unsafe == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN)) {
        "BUG: unmodelled side effect preserved a potentially invalid session fact: $unsafe"
    }
    println("PASS: CG-01 invalidates facts on side effects")
    // Declaring the post-state explicitly must still permit composition.
    val fullyModeled = listOf(
        Core.Capability("open_details", setOf(home), setOf(details, authorized), setOf("ui.screen", "ui.session")),
        capabilities[1]
    )
    val legitimate = Core.propose(Core.Goal(setOf(done)), world, fullyModeled, nowMs = 1_000)
    check(legitimate is Core.Proposal.Plan && legitimate.steps.size == 2) {
        "BUG: explicit post-state should restore provable preconditions: $legitimate"
    }
    println("PASS: CG-01 accepts explicitly modeled effects")

    // CG-02: slow preflight must not authorize a dispatch from now-expired evidence.
    var time = 1_000L
    var epoch = 11L
    var stepFact = home
    var dispatches = 0
    val port = object : Cycle.FakePort {
        override fun observe() = Core.World(epoch, listOf(Core.Observation(stepFact, 1_000, Core.Source.DEVICE_ADAPTER)))
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            time = 9_000 // state remained byte-identical, but evidence aged past 5s
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch {
            dispatches++
            stepFact = details
            epoch++
            return Cycle.Dispatch.ACCEPTED_UNVERIFIED
        }
    }
    val goal = Core.Goal(setOf(details))
    val open = listOf(Core.Capability("open_details", setOf(home), setOf(details), setOf("ui.screen")))
    val result = Cycle.run(Cycle.Identity(15, 5), goal, open, port, { time }, { true })
    check(result.reason == Cycle.StopReason.STALE_SNAPSHOT && dispatches == 0) {
        "BUG: preflight expired evidence without changing snapshot: $result (dispatches=$dispatches)"
    }
    println("PASS: CG-02 stops when preflight evidence ages out")

    // CG-02: an old snapshot epoch cannot prove an effect even if caller spoofs new values.
    var reads = 0
    var attempts = 0
    val reused = object : Cycle.FakePort {
        override fun observe(): Core.World {
            reads++
            val value = if (reads >= 3) details else home
            return Core.World(20, listOf(Core.Observation(value, 1_000, Core.Source.DEVICE_ADAPTER)))
        }
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal) = Cycle.Preflight.ALLOW
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { attempts++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val reusedResult = Cycle.run(Cycle.Identity(16, 6), goal, open, reused, { 1_000L }, { true })
    check(reusedResult.reason == Cycle.StopReason.UNVERIFIED_EFFECT && attempts == 1) {
        "BUG: a reused epoch was accepted as fresh independent evidence: $reusedResult"
    }
    println("PASS: CG-02 rejects effect readback with reused snapshot epoch")

    // CG-02: never replan on a world generation that moved backwards.
    var generation = 40L
    var rollbackOnce = true
    var actionCalls = 0
    var state = home
    val rolledBack = object : Cycle.FakePort {
        override fun observe() = Core.World(generation,
            listOf(Core.Observation(state, 1_000, Core.Source.DEVICE_ADAPTER)))
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            if (rollbackOnce) { generation = 39; rollbackOnce = false }
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch {
            actionCalls++
            state = details
            generation++
            return Cycle.Dispatch.ACCEPTED_UNVERIFIED
        }
    }
    val rollResult = Cycle.run(Cycle.Identity(17, 6), goal, open, rolledBack, { 1_000L }, { true })
    check(rollResult.reason == Cycle.StopReason.STALE_SNAPSHOT && actionCalls == 0) {
        "BUG: old world generation was reused as a new plan base: $rollResult"
    }
    println("PASS: CG-02 rejects rolled-back world generation")
    println("COGNITIVE SAFETY REGRESSIONS JVM: PASS; checks=5")
}
