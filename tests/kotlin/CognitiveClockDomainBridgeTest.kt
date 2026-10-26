package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveClockDomainBridge as Bridge
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveEvidenceReview as Review
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core

fun main() {
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    val key = "device.flashlight.enabled"
    val on = Core.Fact(key, "true")
    val off = Core.Fact(key, "false")
    val goal = Core.Goal(setOf(on))
    val capability = Core.Capability("device.flashlight.set", setOf(off), setOf(on), setOf(key))
    val world = Core.World(19, listOf(Core.Observation(on, 12_190, Core.Source.DEVICE_ADAPTER)))
    fun ledger(start: Long = 10_010, updated: Long = 10_100) = Ledger.Snapshot(
        902, Ledger.Route.LOCAL, Ledger.Status.STATE_CONFIRMED,
        VoiceTaskTrace.Evidence.STATE_CONFIRMED, updated, start, updated-start,
        actionReceipts = Ledger.ActionReceipts(total=1, stateConfirmed=1))
    fun input(snap: Ledger.Snapshot? = ledger(), w: Core.World = world) = Review.Input(
        Review.TaskRef(901, 902, 7), 7, 10_200, snap, w, 19, goal, listOf(capability))
    val before = Bridge.PairSample(10_000, 12_000)
    val after = Bridge.PairSample(10_200, 12_200)
    fun inspect(snap: Ledger.Snapshot? = ledger(), first: Bridge.PairSample = before,
        last: Bridge.PairSample = after, w: Core.World = world, active: () -> Boolean = {true}) =
        Bridge.inspectReadOnly(input(snap, w), first, last, active)
    fun denied(actual: Bridge.Verdict, reason: Bridge.Rejection) =
        verify(actual == Bridge.Verdict.Rejected(reason), "expected $reason, got $actual")

    verify(!Bridge.LIVE_INTEGRATION_ENABLED && Bridge.runtimeEntry() == Bridge.Verdict.Disabled,
        "Lab-only: no production runtime")
    val good = inspect() as? Bridge.Verdict.Reviewed ?: error("Expected aligned advisory")
    verify(good.advisory.kind == Review.Kind.GOAL_OBSERVED_CANDIDATE,
        "ledger converted into same elapsedRealtime time base as device")
    verify(!good.authorityGranted && !good.deviceEffectVerified && !good.taskCompleted,
        "alignment cannot authorize, verify or complete")
    denied(inspect(last = Bridge.PairSample(10_200, 17_200)), Bridge.Rejection.CLOCK_DRIFT_OR_SUSPEND)
    denied(inspect(last = Bridge.PairSample(10_200, 12_251)), Bridge.Rejection.CLOCK_DRIFT_OR_SUSPEND)
    verify(inspect(last = Bridge.PairSample(10_200, 12_240)) is Bridge.Verdict.Reviewed,
        "skew within bound can be conservatively reviewed")
    denied(inspect(first = Bridge.PairSample(-1, 12_000)), Bridge.Rejection.INVALID_SAMPLE)
    denied(inspect(last = Bridge.PairSample(9_999, 12_200)), Bridge.Rejection.INVALID_SAMPLE)
    denied(inspect(last = Bridge.PairSample(10_200, 11_999)), Bridge.Rejection.INVALID_SAMPLE)
    denied(inspect(last = Bridge.PairSample(70_001, 72_001)), Bridge.Rejection.INVALID_SAMPLE)
    denied(inspect(snap = ledger(start=9_999)), Bridge.Rejection.LEDGER_OUTSIDE_WINDOW)
    denied(inspect(snap = ledger(updated=10_201)), Bridge.Rejection.LEDGER_OUTSIDE_WINDOW)
    denied(inspect(snap = ledger(start=10_101, updated=10_100)), Bridge.Rejection.LEDGER_OUTSIDE_WINDOW)
    denied(inspect(snap=null), Bridge.Rejection.LEDGER_OUTSIDE_WINDOW)
    denied(inspect(active={false}), Bridge.Rejection.INVALID_SAMPLE)
    val staleWorld = Core.World(19, listOf(Core.Observation(on, 1_000, Core.Source.DEVICE_ADAPTER)))
    val stale = inspect(w=staleWorld) as Bridge.Verdict.Reviewed
    verify(stale.advisory.kind == Review.Kind.NEEDS_OBSERVATION &&
        stale.advisory.reason == Review.Reason.EXPIRED_OR_UNTRUSTED_WORLD,
        "converted ledger does not make old Android observations fresh")
    val modelWorld = Core.World(19, listOf(Core.Observation(on, 12_190, Core.Source.MEMORY_OR_MODEL)))
    verify((inspect(w=modelWorld) as Bridge.Verdict.Reviewed).advisory.kind == Review.Kind.NEEDS_OBSERVATION,
        "converted ledger cannot promote a model state to device observation")
    val syntheticWorld = Core.World(19, listOf(Core.Observation(on, 12_190, Core.Source.SYNTHETIC_DIAGNOSTIC)))
    verify((inspect(w=syntheticWorld) as Bridge.Verdict.Reviewed).advisory.kind == Review.Kind.NEEDS_OBSERVATION,
        "diagnostic world cannot prove device state")
    val noAuthority = inspect(snap=ledger().copy(status=Ledger.Status.CANCELLED)) as Bridge.Verdict.Reviewed
    verify(noAuthority.advisory.kind == Review.Kind.STOP_CANCELLED, "existing STOP wins")
    val wrongId = inspect(snap=ledger().copy(id=999)) as Bridge.Verdict.Reviewed
    verify(wrongId.advisory.kind == Review.Kind.REJECTED, "existing ledger task-id gate retained")

    // Deterministic host-only clock skew, ledger window, and overflow stress.
    fun stressInspect(nano: Long, elapsed: Long, window: Long, skew: Long,
                      started: Long = nano + 100L, updated: Long = nano + window - 100L): Bridge.Verdict {
        val endNano = nano + window
        val endElapsed = elapsed + window + skew
        val evidence = ledger(started, updated)
        val observed = Core.World(19, listOf(Core.Observation(
            on, endElapsed - 10L, Core.Source.DEVICE_ADAPTER)))
        return Bridge.inspectReadOnly(
            input(evidence, observed).copy(nowMs = endElapsed),
            Bridge.PairSample(nano, elapsed),
            Bridge.PairSample(endNano, endElapsed)) { true }
    }
    val random = java.util.Random(20261026L)
    var reviewedCases = 0
    var driftRejectedCases = 0
    repeat(30_000) {
        val nano = random.nextInt(1_000_000).toLong()
        val elapsed = nano + random.nextInt(100_000).toLong()
        val window = 200L + random.nextInt(58_800)
        val skew = (random.nextInt(111) - 55).toLong()
        val verdict = stressInspect(nano, elapsed, window, skew)
        if (skew in -50L..50L) {
            verify(verdict is Bridge.Verdict.Reviewed &&
                !verdict.authorityGranted && !verdict.deviceEffectVerified && !verdict.taskCompleted,
                "aligned sample rejected or promoted: window=$window skew=$skew")
            reviewedCases++
        } else {
            verify(verdict == Bridge.Verdict.Rejected(Bridge.Rejection.CLOCK_DRIFT_OR_SUSPEND),
                "excess skew accepted: window=$window skew=$skew")
            driftRejectedCases++
        }
    }
    for (window in listOf(200L, 1_000L, 60_000L)) {
        verify(stressInspect(10_000L, 12_000L, window, 0L) is Bridge.Verdict.Reviewed,
            "legal boundary window=$window")
    }
    denied(stressInspect(10_000L, 12_000L, 60_001L, 0L), Bridge.Rejection.INVALID_SAMPLE)
    verify(stressInspect(100L, Long.MAX_VALUE - 205L, 200L, 0L, 150L, 250L)
        is Bridge.Verdict.Reviewed, "near Long.MAX_VALUE valid sample")
    denied(stressInspect(100L, Long.MAX_VALUE - 155L, 200L, -50L, 150L, 300L),
        Bridge.Rejection.OVERFLOW)
    println("CLOCK_DOMAIN_STRESS_PASS reviewed=$reviewedCases driftRejected=$driftRejectedCases")

    println("COGNITIVE_CLOCK_DOMAIN_BRIDGE_PASS checks=$checks android=NOT_RUN authority=false")
}
