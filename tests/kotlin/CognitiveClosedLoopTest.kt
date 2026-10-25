package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.CognitiveClosedLoop as Loop

fun main() {
    var checks = 0
    fun checkCase(ok: Boolean, message: String) { check(ok) { message }; checks++ }
    val goal = Loop.Goal("audio.volume", "4")
    class Fake : Loop.Port {
        var epoch = 0L
        var value = "8"
        var authorized = true
        var dispatched = true
        var active = true
        var mutate = true
        var executes = 0
        var observations = 0
        override fun active(taskId: Long, cancellationEpoch: Long) = active
        override fun observe(): Loop.Snapshot {
            observations++
            return Loop.Snapshot(++epoch, 100L + epoch, mapOf("audio.volume" to value))
        }
        override fun propose(goal: Loop.Goal, snapshot: Loop.Snapshot) = Loop.Step("volume", goal.key, goal.value)
        override fun authorize(ticket: Loop.Ticket, step: Loop.Step) = authorized
        override fun execute(ticket: Loop.Ticket, step: Loop.Step): Boolean {
            executes++
            if (mutate) value = step.predictedValue
            return dispatched
        }
    }
    run { val f = Fake(); val o = Loop.simulate(1, 0, goal, f); checkCase(o == Loop.Outcome.ObservedUnattributed(1, 2), "observed after independent read"); checkCase(f.observations == 2, "two samples") }
    run { val f = Fake(); f.value = "4"; checkCase(Loop.simulate(1, 0, goal, f) == Loop.Outcome.ObservedUnattributed(0, 1), "already observed"); checkCase(f.executes == 0, "no redundant dispatch") }
    run { val f = Fake(); f.authorized = false; checkCase(Loop.simulate(1, 0, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.DENIED, 0), "gate denied"); checkCase(f.executes == 0, "denied never dispatches") }
    run { val f = Fake(); f.active = false; checkCase(Loop.simulate(1, 0, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.CANCELLED, 0), "STOP before observe"); checkCase(f.observations == 0, "no observation after STOP") }
    run { val f = Fake(); f.dispatched = false; checkCase(Loop.simulate(1, 0, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.EXECUTION_FAILED, 1), "execution failure not success") }
    run { val f = Fake(); f.mutate = false; checkCase(Loop.simulate(1, 0, goal, f) == Loop.Outcome.Stopped(Loop.StopReason.BUDGET_EXHAUSTED, 3), "bounded retries"); checkCase(f.executes == 3, "exact action cap"); checkCase(f.observations == 4, "reobserved after every dispatch") }
    run { val f = Fake(); val o = Loop.simulate(1, 0, goal, object : Loop.Port by f { override fun observe() = Loop.Snapshot(1, 10, mapOf("audio.volume" to "8")) }); checkCase(o == Loop.Outcome.Stopped(Loop.StopReason.INVALID_SNAPSHOT, 1), "replayed epoch fails closed") }
    run { val f = Fake(); val o = Loop.simulate(1, 0, goal, object : Loop.Port by f { override fun authorize(ticket: Loop.Ticket, step: Loop.Step): Boolean { f.active = false; return true } }); checkCase(o == Loop.Outcome.Stopped(Loop.StopReason.CANCELLED, 0), "STOP after gate before execute"); checkCase(f.executes == 0, "no execute after STOP") }
    println("CG-05 ISOLATED CLOSED LOOP: PASS; checks=$checks; android=NOT_RUN")
}
