package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.CognitiveClosedLoop as Loop
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core

/** Integration of the real CG planner with a purely synthetic Port. No Android authority. */
fun main() {
    var checks = 0
    fun checkCase(value: Boolean, message: String) { check(value) { message }; checks++ }
    val goal = Loop.Goal("audio.volume", "4")
    class PlanningPort : Loop.Port {
        var epoch = 0L
        var clock = 1000L
        var active = true
        var allowed = true
        var dispatched = 0
        var mutate = true
        var throwAt: String? = null
        var state = mutableMapOf("audio.volume" to "8", "audio.mode" to "locked")
        val tickets = mutableListOf<Loop.Ticket>()
        val selected = mutableListOf<String>()
        val capabilities = listOf(
            Core.Capability("audio.unlock", setOf(Core.Fact("audio.mode", "locked")),
                setOf(Core.Fact("audio.mode", "unlocked")), setOf("audio.mode")),
            Core.Capability("audio.set", setOf(Core.Fact("audio.mode", "unlocked")),
                setOf(Core.Fact("audio.volume", "4")), setOf("audio.volume"))
        )
        override fun active(taskId: Long, cancellationEpoch: Long) = active
        override fun observe(): Loop.Snapshot {
            if (throwAt == "observe") error("FAKE_OBSERVE_FAILURE")
            epoch++; clock += 10
            return Loop.Snapshot(epoch, clock, state)
        }
        override fun propose(goal: Loop.Goal, snapshot: Loop.Snapshot): Loop.Step? {
            if (throwAt == "plan") error("FAKE_PLANNER_FAILURE")
            // This explicit test fake deliberately supplies the spoofable label.
            // It is not a trusted Android observation and must never be promoted.
            val world = Core.World(snapshot.epoch, snapshot.facts.map { (key, value) ->
                Core.Observation(Core.Fact(key, value), snapshot.capturedAtMs, Core.Source.DEVICE_ADAPTER)
            })
            val p = Core.propose(Core.Goal(setOf(Core.Fact(goal.key, goal.value))),
                world, capabilities, snapshot.capturedAtMs)
            val first = (p as? Core.Proposal.Plan)?.steps?.firstOrNull() ?: return null
            val fact = first.expectedEffects.single()
            selected.add(first.capabilityId)
            return Loop.Step(first.capabilityId, fact.key, fact.value)
        }
        override fun authorize(ticket: Loop.Ticket, step: Loop.Step): Boolean {
            if (throwAt == "gate") error("FAKE_GATE_FAILURE")
            tickets.add(ticket)
            return allowed
        }
        override fun execute(ticket: Loop.Ticket, step: Loop.Step): Boolean {
            if (throwAt == "execute") error("FAKE_EXECUTION_FAILURE")
            dispatched++
            if (mutate) state[step.key] = step.predictedValue
            return true
        }
    }
    run {
        val f = PlanningPort()
        checkCase(Loop.simulate(7, 3, goal, f) == Loop.Outcome.ObservedUnattributed(2, 3), "two-step goal observed")
        checkCase(f.selected == listOf("audio.unlock", "audio.set"), "actual GoalReasoningCore chooses two distinct steps")
        checkCase(f.tickets.map { it.snapshotEpoch } == listOf(1L, 2L), "new ticket and snapshot for each step")
        checkCase(f.tickets.all { it.taskId == 7L && it.cancellationEpoch == 3L }, "ticket bound to task and stop epoch")
        checkCase(f.dispatched == 2, "only planned steps executed")
    }
    run {
        val f = PlanningPort(); f.mutate = false
        checkCase(Loop.simulate(7, 3, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.BUDGET_EXHAUSTED, 3), "no success without observed effect")
        checkCase(f.dispatched == 3, "hard retry cap")
        checkCase(f.selected.all { it == "audio.unlock" }, "planner replans from actual unchanged state")
    }
    run {
        val f = PlanningPort(); f.allowed = false
        checkCase(Loop.simulate(7, 3, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.DENIED, 0), "native gate remains required even for spoofed label")
        checkCase(f.dispatched == 0, "denied cannot dispatch")
    }
    for (fault in listOf("observe", "plan", "gate", "execute")) {
        val f = PlanningPort(); f.throwAt = fault
        val count = if (fault == "execute") 1 else 0
        checkCase(Loop.simulate(7, 3, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.PORT_FAILURE, count),
            "fail closed on $fault exception")
    }
    run {
        val f = PlanningPort()
        val stopAfterFirst = object : Loop.Port by f {
            override fun execute(ticket: Loop.Ticket, step: Loop.Step): Boolean {
                val ok = f.execute(ticket, step)
                f.active = false
                return ok
            }
        }
        checkCase(Loop.simulate(7, 3, goal, stopAfterFirst) == Loop.Outcome.Stopped(Loop.StopReason.CANCELLED, 1),
            "STOP after first action forbids followup")
        checkCase(f.dispatched == 1, "no stale second action")
    }
    run {
        val f = PlanningPort()
        val decreasingTime = object : Loop.Port by f {
            override fun observe(): Loop.Snapshot {
                val s = f.observe()
                return if (s.epoch == 2L) s.copy(capturedAtMs = 1) else s
            }
        }
        checkCase(Loop.simulate(7, 3, goal, decreasingTime) ==
            Loop.Outcome.Stopped(Loop.StopReason.INVALID_SNAPSHOT, 1), "clock regression rejected")
    }
    run {
        val f = PlanningPort()
        val badTime = object : Loop.Port by f {
            override fun observe(): Loop.Snapshot = f.observe().copy(capturedAtMs = -1)
        }
        checkCase(Loop.simulate(7, 3, goal, badTime) ==
            Loop.Outcome.Stopped(Loop.StopReason.INVALID_SNAPSHOT, 0), "negative sample time rejected")
    }
    run {
        val f = PlanningPort()
        val changing = object : Loop.Port by f {
            override fun propose(goal: Loop.Goal, snapshot: Loop.Snapshot): Loop.Step? {
                f.state["audio.mode"] = "unlocked"
                checkCase(snapshot.facts["audio.mode"] == "locked", "planner sees frozen snapshot")
                return f.propose(goal, snapshot)
            }
        }
        Loop.simulate(7, 3, goal, changing)
    }
    println("CG-05 + REAL GOAL CORE: PASS; checks=$checks; device=NOT_RUN")
}
