package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace as Trace
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge

fun main() {
    val shadow = Bridge.ShadowRef(11, 4, 12, 1, Bridge.MeaningOrigin.USER_TURN)
    val cognitive = Bridge.CognitiveRef(7000, 901, 3, 12, 5)
    fun inspect(status: Ledger.Status, evidence: Trace.Evidence,
                epoch: Long = 12, route: Ledger.Route = Ledger.Route.LOCAL): Bridge.Verdict {
        val snapshot = Ledger.Snapshot(901, route, status, evidence, 10_000, 9_000, 1_000)
        return Bridge.inspect(Bridge.Input(shadow, cognitive, epoch, 3, 4, 1,
            Bridge.ResultRef(snapshot, evidence, false), true))
    }
    val rejected = Bridge.Verdict.Rejected(Bridge.Rejection.CONTRADICTED_RESULT)
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    for ((status, evidence) in listOf(
        Ledger.Status.RUNNING to Trace.Evidence.NONE,
        Ledger.Status.WAITING_CONFIRMATION to Trace.Evidence.NONE,
        Ledger.Status.RETURNED_UNVERIFIED to Trace.Evidence.RETURNED_UNVERIFIED,
        Ledger.Status.BLOCKED to Trace.Evidence.BLOCKED,
        Ledger.Status.FAILED to Trace.Evidence.FAILED,
        Ledger.Status.CANCELLED to Trace.Evidence.CANCELLED
    )) verify(inspect(status, evidence) is Bridge.Verdict.Continuity,
        "valid $status/$evidence remains read-only continuity")
    for ((status, evidence) in listOf(
        Ledger.Status.RUNNING to Trace.Evidence.FAILED,
        Ledger.Status.WAITING_CONFIRMATION to Trace.Evidence.RETURNED_UNVERIFIED,
        Ledger.Status.RETURNED_UNVERIFIED to Trace.Evidence.BLOCKED,
        Ledger.Status.BLOCKED to Trace.Evidence.CANCELLED,
        Ledger.Status.FAILED to Trace.Evidence.RETURNED_UNVERIFIED,
        Ledger.Status.CANCELLED to Trace.Evidence.FAILED
    )) verify(inspect(status, evidence) == rejected,
        "contradictory $status/$evidence must fail closed")
    verify(inspect(Ledger.Status.GOAL_OBSERVED, Trace.Evidence.STATE_CONFIRMED) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.FALSE_CONFIRMATION),
        "already-observed goal cannot be treated as executed action")
    verify(inspect(Ledger.Status.GOAL_OBSERVED, Trace.Evidence.NONE) == rejected,
        "observed-goal status with wrong evidence must fail closed")
    verify(inspect(Ledger.Status.FAILED, Trace.Evidence.RETURNED_UNVERIFIED, epoch = 13) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.CANCELLED), "STOP has priority")
    verify(inspect(Ledger.Status.FAILED, Trace.Evidence.RETURNED_UNVERIFIED,
        route = Ledger.Route.CLOUD) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.CLOUD_ROUTE), "cloud exclusion has priority")
    println("TASK CONTINUITY STATUS/EVIDENCE: PASS; checks=$checks; android=NOT_RUN")
}
