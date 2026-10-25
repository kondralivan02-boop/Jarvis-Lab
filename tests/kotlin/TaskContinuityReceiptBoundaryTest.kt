package io.jarvis.mobile.agent.runtime.cognitive
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

fun main() {
  val shadow = TaskContinuityBridge.ShadowRef(11, 4, 12, 1, TaskContinuityBridge.MeaningOrigin.USER_TURN)
  val cognitive = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 12, 5)
  fun inspect(receipts: Ledger.ActionReceipts, status: Ledger.Status = Ledger.Status.STATE_CONFIRMED,
              evidence: VoiceTaskTrace.Evidence = VoiceTaskTrace.Evidence.STATE_CONFIRMED,
              route: Ledger.Route = Ledger.Route.LOCAL): TaskContinuityBridge.Verdict {
    val ledger = Ledger.Snapshot(901, route, status, evidence, 10_000, 9_000, 1_000, actionReceipts = receipts)
    return TaskContinuityBridge.inspect(TaskContinuityBridge.Input(shadow, cognitive, 12, 3, 4, 1,
        TaskContinuityBridge.ResultRef(ledger, evidence, false), true))
  }
  fun rejected(receipts: Ledger.ActionReceipts) =
      inspect(receipts) == TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CONTRADICTED_RESULT)
  var passed = 0
  fun verify(ok: Boolean, name: String) { check(ok) { name }; passed++ }
  verify(inspect(Ledger.ActionReceipts(4, stateConfirmed = 4)) is TaskContinuityBridge.Verdict.Continuity,
      "four local receipts preserve read-only continuity")
  verify(rejected(Ledger.ActionReceipts(5, stateConfirmed = 5)), "five receipts exceed four-action budget")
  verify(rejected(Ledger.ActionReceipts(1, stateConfirmed = 2)), "mismatched total")
  verify(rejected(Ledger.ActionReceipts(1, stateConfirmed = 1, failed = -1)), "negative count")
  verify(rejected(Ledger.ActionReceipts(Int.MAX_VALUE, stateConfirmed = Int.MAX_VALUE)), "huge count")
  verify(inspect(Ledger.ActionReceipts(1, returnedUnverified = 1),
      Ledger.Status.RETURNED_UNVERIFIED, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)
      is TaskContinuityBridge.Verdict.Continuity, "coherent unverified receipt stays unverified")
  verify(inspect(Ledger.ActionReceipts(2, returnedUnverified = 1),
      Ledger.Status.RETURNED_UNVERIFIED, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED) ==
      TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CONTRADICTED_RESULT),
      "incoherent unverified receipt rejected")
  verify(inspect(Ledger.ActionReceipts(5, stateConfirmed = 5), route = Ledger.Route.CLOUD) ==
      TaskContinuityBridge.Verdict.Rejected(TaskContinuityBridge.Rejection.CLOUD_ROUTE),
      "cloud exclusion keeps priority")
  println("TASK CONTINUITY RECEIPT BOUNDARY: PASS; checks=$passed; android=NOT_RUN")
}
