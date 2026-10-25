package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

fun main() {
    val shadow = TaskContinuityBridge.ShadowRef(11, 4, 12, 1,
        TaskContinuityBridge.MeaningOrigin.USER_TURN)
    val cognitive = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 12, 5)
    val normal = Ledger.Snapshot(901, Ledger.Route.LOCAL, Ledger.Status.RETURNED_UNVERIFIED,
        VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, 10_000, 9_000, 1_000,
        actionReceipts = Ledger.ActionReceipts(1, returnedUnverified = 1))
    fun inspect(ledger: Ledger.Snapshot?, epoch: Long = 12) = TaskContinuityBridge.inspect(
        TaskContinuityBridge.Input(shadow, cognitive, epoch, 3, 4, 1,
            TaskContinuityBridge.ResultRef(ledger, ledger?.evidence, false), true))
    val contradicted = TaskContinuityBridge.Verdict.Rejected(
        TaskContinuityBridge.Rejection.CONTRADICTED_RESULT)
    var checks = 0
    fun verify(condition: Boolean, label: String) { check(condition) { label }; checks++ }
    verify(inspect(normal) is TaskContinuityBridge.Verdict.Continuity,
        "valid monotonic ledger is accepted")
    verify(inspect(null) is TaskContinuityBridge.Verdict.Continuity,
        "missing ledger remains a valid unverified handoff")
    verify(inspect(normal.copy(startedAtMs = -1)) == contradicted,
        "negative monotonic start is rejected")
    verify(inspect(normal.copy(updatedAtMs = 8_999)) == contradicted,
        "update before start is rejected")
    verify(inspect(normal.copy(durationMs = -1)) == contradicted,
        "negative duration is rejected")
    verify(inspect(normal.copy(durationMs = 1_001)) == contradicted,
        "duration exceeding elapsed time is rejected")
    verify(inspect(normal.copy(durationMs = null)) is TaskContinuityBridge.Verdict.Continuity,
        "missing optional duration is not promoted to confirmation")
    verify(inspect(normal.copy(startedAtMs = -1, route = Ledger.Route.CLOUD)) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CLOUD_ROUTE),
        "cloud exclusion keeps priority")
    verify(inspect(normal.copy(startedAtMs = -1), epoch = 13) ==
        TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CANCELLED),
        "STOP keeps priority")
    println("TASK CONTINUITY TEMPORAL BOUNDARY: PASS; checks=$checks; android=NOT_RUN")
}
