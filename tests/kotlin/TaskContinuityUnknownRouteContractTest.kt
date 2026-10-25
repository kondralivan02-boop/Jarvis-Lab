package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace as Trace

fun main() {
    val shadow = TaskContinuityBridge.ShadowRef(11, 4, 12, 1,
        TaskContinuityBridge.MeaningOrigin.USER_TURN)
    val cognitive = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 12, 5)
    fun inspect(status: Ledger.Status, evidence: Trace.Evidence,
                route: Ledger.Route = Ledger.Route.UNKNOWN,
                receipts: Ledger.ActionReceipts = Ledger.ActionReceipts(),
                epoch: Long = 12): TaskContinuityBridge.Verdict {
        val ledger = Ledger.Snapshot(901, route, status, evidence, 10_000, 9_000, 1_000,
            actionReceipts = receipts)
        return TaskContinuityBridge.inspect(TaskContinuityBridge.Input(
            shadow, cognitive, epoch, 3, 4, 1,
            TaskContinuityBridge.ResultRef(ledger, evidence, false), true))
    }
    val rejected = TaskContinuityBridge.Verdict.Rejected(
        TaskContinuityBridge.Rejection.CONTRADICTED_RESULT)
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    verify(inspect(Ledger.Status.RUNNING, Trace.Evidence.NONE) is TaskContinuityBridge.Verdict.Continuity,
        "unrouted empty running ledger remains read-only")
    verify(inspect(Ledger.Status.WAITING_CONFIRMATION, Trace.Evidence.NONE)
        is TaskContinuityBridge.Verdict.Continuity,
        "unrouted empty waiting ledger remains read-only")
    for ((status, evidence) in listOf(
        Ledger.Status.FAILED to Trace.Evidence.FAILED,
        Ledger.Status.BLOCKED to Trace.Evidence.BLOCKED,
        Ledger.Status.CANCELLED to Trace.Evidence.CANCELLED,
        Ledger.Status.RETURNED_UNVERIFIED to Trace.Evidence.RETURNED_UNVERIFIED
    )) verify(inspect(status, evidence) == rejected,
        "unrouted terminal $status must not enter local continuity")
    val receipt = Ledger.ActionReceipts(1, returnedUnverified = 1)
    verify(inspect(Ledger.Status.RUNNING, Trace.Evidence.NONE, receipts = receipt) == rejected,
        "unrouted running ledger with action receipts is not local evidence")
    verify(inspect(Ledger.Status.WAITING_CONFIRMATION, Trace.Evidence.NONE, receipts = receipt) == rejected,
        "unrouted waiting ledger with action receipts is not local evidence")
    verify(inspect(Ledger.Status.FAILED, Trace.Evidence.FAILED, route = Ledger.Route.LOCAL)
        is TaskContinuityBridge.Verdict.Continuity,
        "local failure still passes as unverified read-only")
    verify(inspect(Ledger.Status.FAILED, Trace.Evidence.FAILED, route = Ledger.Route.CLOUD) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CLOUD_ROUTE),
        "cloud route retains explicit exclusion")
    verify(inspect(Ledger.Status.STATE_CONFIRMED, Trace.Evidence.STATE_CONFIRMED,
        receipts = Ledger.ActionReceipts(1, stateConfirmed = 1)) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.FALSE_CONFIRMATION),
        "unrouted confirmation retains false-confirmation priority")
    verify(inspect(Ledger.Status.RUNNING, Trace.Evidence.NONE,
        route = Ledger.Route.CLOUD, receipts = receipt) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CLOUD_ROUTE),
        "cloud exclusion precedes unresolved-route receipt rejection")
    verify(inspect(Ledger.Status.FAILED, Trace.Evidence.FAILED, epoch = 13) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CANCELLED),
        "STOP retains precedence over unrouted evidence")
    println("TASK CONTINUITY UNKNOWN ROUTE: PASS; checks=$checks; android=NOT_RUN")
}
