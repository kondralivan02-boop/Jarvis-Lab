package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace as Trace

fun main() {
    val shadow = TaskContinuityBridge.ShadowRef(11, 4, 12, 1,
        TaskContinuityBridge.MeaningOrigin.USER_TURN)
    val cognitive = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 12, 5)
    fun inspect(evidence: Trace.Evidence?, ledger: Ledger.Snapshot? = null,
                epoch: Long = 12, claimed: Boolean = false) = TaskContinuityBridge.inspect(
        TaskContinuityBridge.Input(shadow, cognitive, epoch, 3, 4, 1,
            TaskContinuityBridge.ResultRef(ledger, evidence, claimed), true))
    val contradicted = TaskContinuityBridge.Verdict.Rejected(
        TaskContinuityBridge.Rejection.CONTRADICTED_RESULT)
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }

    verify(inspect(null) is TaskContinuityBridge.Verdict.Continuity,
        "no ledger and no evidence stays unverified")
    verify(inspect(Trace.Evidence.NONE) is TaskContinuityBridge.Verdict.Continuity,
        "explicit NONE without ledger stays unverified")
    for (evidence in listOf(Trace.Evidence.RETURNED_UNVERIFIED, Trace.Evidence.FAILED,
        Trace.Evidence.BLOCKED, Trace.Evidence.CANCELLED)) {
        verify(inspect(evidence) == contradicted,
            "orphan $evidence must not cross the continuity boundary")
    }
    verify(inspect(Trace.Evidence.STATE_CONFIRMED) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.FALSE_CONFIRMATION),
        "orphan confirmation keeps stronger rejection")
    verify(inspect(Trace.Evidence.FAILED, epoch = 13) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CANCELLED),
        "STOP rejection keeps priority")
    verify(inspect(Trace.Evidence.FAILED, claimed = true) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.FALSE_CONFIRMATION),
        "caller confirmation claim keeps priority")
    val ledger = Ledger.Snapshot(901, Ledger.Route.LOCAL, Ledger.Status.FAILED,
        Trace.Evidence.FAILED, 10_000, 9_000, 1_000)
    val accepted = inspect(Trace.Evidence.FAILED, ledger)
    verify(accepted is TaskContinuityBridge.Verdict.Continuity && !accepted.resultConfirmed,
        "matched ledger-backed failure remains read-only")
    println("TASK CONTINUITY ORPHAN EVIDENCE: PASS; checks=$checks; android=NOT_RUN")
}
