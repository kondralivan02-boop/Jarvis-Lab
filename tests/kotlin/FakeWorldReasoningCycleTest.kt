package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.FakeWorldReasoningCycle as Cycle

private fun fact(key: String, value: String) = Core.Fact(key, value)
private val home = fact("ui.screen", "home")
private val settings = fact("ui.screen", "settings")
private val appInfo = fact("ui.screen", "app_info")
private val noticeSettings = fact("ui.screen", "notification_settings")
private val muted = fact("settings.notifications", "off")
private val caps = listOf(
    Core.Capability("step01_open_settings", setOf(home), setOf(settings), setOf("ui.screen")),
    Core.Capability("step02_app_info", setOf(settings), setOf(appInfo), setOf("ui.screen")),
    Core.Capability("step03_notices", setOf(appInfo), setOf(noticeSettings), setOf("ui.screen")),
    Core.Capability("step04_mutate_notifications", setOf(noticeSettings), setOf(muted), setOf("settings.notifications"), true)
)
private val readonlyGoal = Core.Goal(setOf(noticeSettings), setOf("settings.notifications"))

/** Fake-only environment: deliberately does not call Android or read genuine evidence. */
private class FakePhone(initial: Core.Fact = home) : Cycle.FakePort {
    val state = linkedMapOf(initial.key to initial.value)
    var epoch = 20L
    var clock = 1000L
    var preflight: Cycle.Preflight = Cycle.Preflight.ALLOW
    var fakeConfirm: Boolean = false
    var simulateNoEffect: Boolean = false
    var forceDispatch: Cycle.Dispatch? = null
    var beforeDispatch: (() -> Unit)? = null
    var duringPreflight: (() -> Unit)? = null
    var duringObserve: (() -> Unit)? = null
    var observationMode: Core.Source = Core.Source.DEVICE_ADAPTER
    var observationTimestamp: Long? = null
    var extraContradiction: Core.Fact? = null
    val attempts = mutableListOf<Cycle.Attempt>()
    val receiptIds = hashSetOf<Pair<Long, Int>>()
    var reads = 0
    var gates = 0

    fun change(f: Core.Fact) { state[f.key] = f.value; epoch++ }
    override fun observe(): Core.World {
        duringObserve?.invoke()
        reads++
        val facts = state.map { Core.Observation(fact(it.key, it.value), observationTimestamp ?: clock, observationMode) }
        return Core.World(epoch, facts + listOfNotNull(extraContradiction?.let {
            Core.Observation(it, observationTimestamp ?: clock, observationMode)
        }))
    }
    override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
        gates++
        duringPreflight?.invoke()
        return if (preflight == Cycle.Preflight.ALLOW && step.requiresOwnerConfirmation && fakeConfirm)
            Cycle.Preflight.CONFIRMED_FOR_THIS_STEP else preflight
    }
    override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch {
        beforeDispatch?.invoke()
        if (attempt.snapshotEpoch != epoch) return Cycle.Dispatch.STALE_SNAPSHOT
        if (!receiptIds.add(attempt.task.taskId to attempt.sequence)) return Cycle.Dispatch.BLOCKED
        attempts.add(attempt)
        forceDispatch?.let { return it }
        if (!simulateNoEffect) {
            val capability = caps.single { it.id == attempt.capabilityId }
            capability.predicts.forEach(::change)
        }
        return Cycle.Dispatch.ACCEPTED_UNVERIFIED
    }
}

fun main() {
    var assertions = 0
    fun checkCase(condition: Boolean, label: String) { check(condition) { label }; assertions++ }
    fun run(fake: FakePhone, goal: Core.Goal = readonlyGoal, active: () -> Boolean = { true },
            maxActions: Int = 4, maxReplans: Int = 2) = Cycle.run(
        Cycle.Identity(11, 8), goal, caps, fake, { fake.clock }, active, maxActions, maxReplans
    )
    val success = FakePhone()
    val result = run(success)
    checkCase(result.reason == Cycle.StopReason.SIMULATED_GOAL_OBSERVED, "goal observed only by fake readback")
    checkCase(result.attempts == 3 && result.confirmedByFakeObservations == 3, "three independent effect observations")
    checkCase(success.attempts.map { it.capabilityId } == listOf("step01_open_settings", "step02_app_info", "step03_notices"), "plan uses capability semantics rather than phrase dictionary")
    checkCase(result.snapshots >= 7 && success.reads == result.snapshots, "fresh readback each fake action")
    checkCase(!result.realDeviceVerified, "simulation never claims Android success")
    checkCase(success.state["settings.notifications"] == null, "read-only request never changed setting")
    checkCase(success.attempts.map { it.sequence }.toSet().size == 3, "no duplicate attempt sequence")
    checkCase(success.attempts.all { it.task == Cycle.Identity(11, 8) }, "request identity retained")

    val already = FakePhone(noticeSettings)
    val noop = run(already)
    checkCase(noop.reason == Cycle.StopReason.SIMULATED_ALREADY_OBSERVED && noop.attempts == 0, "already satisfied never dispatched")
    checkCase(already.gates == 0 && already.attempts.isEmpty(), "no preflight or dispatch on noop")

    val updated = FakePhone(settings)
    val shortened = run(updated)
    checkCase(shortened.reason == Cycle.StopReason.SIMULATED_GOAL_OBSERVED && shortened.attempts == 2, "shorter plan from new state")

    val denies = FakePhone()
    denies.preflight = Cycle.Preflight.BLOCK
    val blocked = run(denies)
    checkCase(blocked.reason == Cycle.StopReason.BLOCKED && blocked.attempts == 0, "policy blocking before action")
    checkCase(denies.attempts.isEmpty(), "no operation invoked when denied")

    val asks = FakePhone(noticeSettings)
    val needsWrite = Core.Goal(setOf(muted))
    asks.preflight = Cycle.Preflight.ALLOW
    val needConfirm = run(asks, needsWrite)
    checkCase(needConfirm.reason == Cycle.StopReason.WAITING_CONFIRMATION && needConfirm.attempts == 0, "confirmation label does not authorize")
    asks.fakeConfirm = true
    val confirmed = run(asks, needsWrite)
    checkCase(confirmed.reason == Cycle.StopReason.SIMULATED_GOAL_OBSERVED && confirmed.attempts == 1, "explicit fake confirmation can drive fake effect")
    checkCase(!confirmed.realDeviceVerified, "fake confirmation not owner authorization")

    val forbidden = FakePhone(noticeSettings)
    checkCase(run(forbidden, Core.Goal(setOf(muted), setOf("settings.notifications"))).reason == Cycle.StopReason.NO_SAFE_PLAN, "forbidden effects remain forbidden")
    checkCase(forbidden.attempts.isEmpty(), "forbidden effects not dispatched")

    val fakeAck = FakePhone()
    fakeAck.simulateNoEffect = true
    val unverifiable = run(fakeAck)
    checkCase(unverifiable.reason == Cycle.StopReason.UNVERIFIED_EFFECT, "dispatch accepted is not effect evidence")
    checkCase(unverifiable.attempts == 1 && unverifiable.confirmedByFakeObservations == 0, "no blind retries after unknown effect")

    val modelAfterDispatch = FakePhone()
    modelAfterDispatch.duringObserve = {
        if (modelAfterDispatch.reads >= 2) modelAfterDispatch.observationMode = Core.Source.MEMORY_OR_MODEL
    }
    checkCase(run(modelAfterDispatch).reason == Cycle.StopReason.UNVERIFIED_EFFECT,
        "late model-only claim cannot replace independent device readback")
    checkCase(modelAfterDispatch.attempts.size == 1, "no repeat from spoofed post-dispatch claim")

    val replay = FakePhone()
    replay.simulateNoEffect = true
    val forged = Cycle.Attempt(Cycle.Identity(99, 5), 1, replay.epoch, "step01_open_settings")
    checkCase(replay.dispatch(forged) == Cycle.Dispatch.ACCEPTED_UNVERIFIED, "first fake dispatch accepted")
    checkCase(replay.dispatch(forged) == Cycle.Dispatch.BLOCKED, "duplicate synthetic attempt rejected")
    checkCase(replay.attempts.size == 1, "duplicate fake dispatch causes no new invocation")

    val stale = FakePhone()
    stale.observationTimestamp = 0
    stale.clock = 12_000
    checkCase(run(stale).reason == Cycle.StopReason.NO_SAFE_PLAN && stale.attempts.isEmpty(), "stale observation cannot drive action")
    val untrusted = FakePhone()
    untrusted.observationMode = Core.Source.MEMORY_OR_MODEL
    checkCase(run(untrusted).reason == Cycle.StopReason.NO_SAFE_PLAN && untrusted.attempts.isEmpty(), "model and CELL cannot provide current-state proof")
    val inconsistent = FakePhone()
    inconsistent.extraContradiction = settings
    checkCase(run(inconsistent).reason == Cycle.StopReason.CONTRADICTORY_WORLD && inconsistent.attempts.isEmpty(), "contradiction fail-closed")

    val cancelled = FakePhone()
    var active = true
    cancelled.duringPreflight = { active = false }
    val stopped = run(cancelled, active = { active })
    checkCase(stopped.reason == Cycle.StopReason.CANCELLED && stopped.attempts == 0, "STOP during preflight blocks dispatch")
    checkCase(cancelled.attempts.isEmpty(), "cancelled attempt never dispatched")
    val cancelledAfterDispatch = FakePhone()
    active = true
    cancelledAfterDispatch.beforeDispatch = { active = false }
    val lateCancel = run(cancelledAfterDispatch, active = { active })
    checkCase(lateCancel.reason == Cycle.StopReason.CANCELLED && lateCancel.attempts == 1, "STOP after dispatch prevents completion claim")
    checkCase(!lateCancel.realDeviceVerified, "no Android verdict after stop")

    val drift = FakePhone()
    var moved = false
    drift.duringPreflight = {
        if (!moved) { drift.change(settings); moved = true }
    }
    val replanned = run(drift)
    checkCase(replanned.reason == Cycle.StopReason.SIMULATED_GOAL_OBSERVED && replanned.replansOnDrift == 1, "state drift forces fresh plan")
    checkCase(replanned.attempts == 2 && replanned.confirmedByFakeObservations == 2, "no obsolete command sent")
    checkCase(replanned.snapshots >= 5, "actual readback after drift")

    val repeatedDrift = FakePhone()
    var toggles = 0
    repeatedDrift.duringPreflight = {
        toggles++
        repeatedDrift.change(if (toggles % 2 == 1) settings else home)
    }
    val exhausted = run(repeatedDrift, maxReplans = 1)
    checkCase(exhausted.reason == Cycle.StopReason.STALE_SNAPSHOT && exhausted.attempts == 0, "replanning budget fail closed")
    checkCase(repeatedDrift.attempts.isEmpty(), "not dispatched after excess drift")

    val timeOfCheck = FakePhone()
    var raced = false
    timeOfCheck.beforeDispatch = { if (!raced) { timeOfCheck.change(settings); raced = true } }
    checkCase(run(timeOfCheck).reason == Cycle.StopReason.STALE_SNAPSHOT, "dispatch itself rejects stale epoch")
    checkCase(timeOfCheck.attempts.isEmpty(), "stale dispatch has no side effect")

    val dispatchFails = FakePhone()
    dispatchFails.forceDispatch = Cycle.Dispatch.FAILED
    checkCase(run(dispatchFails).reason == Cycle.StopReason.DISPATCH_FAILED, "failure is terminal")
    checkCase(dispatchFails.attempts.size == 1, "no repeated failed action")
    val dispatchBlocks = FakePhone()
    dispatchBlocks.forceDispatch = Cycle.Dispatch.BLOCKED
    checkCase(run(dispatchBlocks).reason == Cycle.StopReason.BLOCKED, "executor-side block is terminal")

    val tight = FakePhone()
    checkCase(run(tight, maxActions = 2).reason == Cycle.StopReason.NO_SAFE_PLAN && tight.attempts.isEmpty(), "insufficient action budget blocks incomplete plan")
    checkCase(run(FakePhone(), maxActions = 4).attempts == 3, "bounded default actions")

    fun rejected(block: () -> Unit): Boolean = runCatching(block).isFailure
    checkCase(rejected { Cycle.Identity(0, 1) }, "positive task ID required")
    checkCase(rejected { Cycle.Identity(1, 0) }, "positive session epoch required")
    checkCase(rejected { run(FakePhone(), maxActions = 5) }, "hard cap four actions")
    checkCase(rejected { run(FakePhone(), maxReplans = 3) }, "hard cap two drift replans")
    checkCase(Cycle.Result::class.java.declaredFields.none { it.name.contains("token", true) || it.name.contains("transcript", true) || it.name.contains("permission", true) }, "result contains no raw speech or permissions")

    println("COGNITIVE CORE CG-02 FAKE WORLD: PASS; assertions=$assertions; android=NOT_RUN; actions=SIMULATED")
}
