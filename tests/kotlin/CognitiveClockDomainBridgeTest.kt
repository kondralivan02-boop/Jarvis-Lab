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
    println("COGNITIVE_CLOCK_DOMAIN_BRIDGE_PASS checks=$checks android=NOT_RUN authority=false")
}
