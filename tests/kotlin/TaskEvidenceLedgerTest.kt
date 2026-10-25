package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

fun main() {
    TaskEvidenceLedger.resetForTest()
    TaskEvidenceLedger.begin(1)
    TaskEvidenceLedger.route(1, TaskEvidenceLedger.Route.LOCAL)
    check(TaskEvidenceLedger.get(1)?.status == TaskEvidenceLedger.Status.RUNNING)
    TaskEvidenceLedger.localResult(1, Action.SetFlashlight(false), Result.success("Flashlight off confirmed"))
    check(TaskEvidenceLedger.get(1)?.status == TaskEvidenceLedger.Status.STATE_CONFIRMED)
    check(TaskEvidenceLedger.get(1)?.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(TaskEvidenceLedger.get(1)?.actionReceipts?.total == 1)
    check(TaskEvidenceLedger.get(1)?.actionReceipts?.stateConfirmed == 1)
    check((TaskEvidenceLedger.get(1)?.durationMs ?: -1) >= 0L)
    check(TaskEvidenceLedger.get(1)?.startedAtMs != null)
    TaskEvidenceLedger.failed(1)
    check(TaskEvidenceLedger.get(1)?.status == TaskEvidenceLedger.Status.STATE_CONFIRMED)

    // Learned meaning is tied to this one task, but never becomes authority.
    // A goal observed by two independent native samples is not an action.
    TaskEvidenceLedger.begin(450)
    TaskEvidenceLedger.route(450, TaskEvidenceLedger.Route.LOCAL)
    TaskEvidenceLedger.goalObserved(450)
    check(TaskEvidenceLedger.get(450)?.status == TaskEvidenceLedger.Status.RUNNING)
    TaskEvidenceLedger.meaningOrigin(450, TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
    TaskEvidenceLedger.goalObserved(450)
    val observed = checkNotNull(TaskEvidenceLedger.get(450))
    check(observed.status == TaskEvidenceLedger.Status.GOAL_OBSERVED)
    check(observed.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(observed.meaningOrigin == TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
    check(observed.actionReceipts.total == 0 && !observed.hadConfirmation)
    TaskEvidenceLedger.localResult(450, Action.SetFlashlight(false), Result.success("Flashlight off confirmed"))
    check(TaskEvidenceLedger.get(450)?.actionReceipts?.total == 0)

    TaskEvidenceLedger.begin(451)
    TaskEvidenceLedger.route(451, TaskEvidenceLedger.Route.LOCAL)
    TaskEvidenceLedger.meaningOrigin(451, TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
    TaskEvidenceLedger.pendingConfirmation(451)
    TaskEvidenceLedger.localResult(451, Action.SetFlashlight(false), Result.success("Flashlight off confirmed"))
    val learned = checkNotNull(TaskEvidenceLedger.get(451))
    check(learned.status == TaskEvidenceLedger.Status.STATE_CONFIRMED)
    check(learned.meaningOrigin == TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
    check(learned.hadConfirmation && learned.actionReceipts.stateConfirmed == 1)
    check(TaskEvidenceLedger.detailedDiagnostic().contains("meaning_origin=LOCAL_BRAIN"))
    TaskEvidenceLedger.begin(452)
    TaskEvidenceLedger.route(452, TaskEvidenceLedger.Route.LOCAL)
    TaskEvidenceLedger.meaningOrigin(452, TaskEvidenceLedger.MeaningOrigin.LOCAL_RULE)
    TaskEvidenceLedger.meaningOrigin(452, TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
    TaskEvidenceLedger.goalObserved(452)
    check(TaskEvidenceLedger.get(452)?.status == TaskEvidenceLedger.Status.RUNNING)
    check(TaskEvidenceLedger.get(452)?.meaningOrigin == TaskEvidenceLedger.MeaningOrigin.LOCAL_RULE)
    TaskEvidenceLedger.cancelled(452)
    TaskEvidenceLedger.meaningOrigin(452, TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
    check(TaskEvidenceLedger.get(452)?.meaningOrigin == TaskEvidenceLedger.MeaningOrigin.LOCAL_RULE)

    TaskEvidenceLedger.begin(2)
    TaskEvidenceLedger.route(2, TaskEvidenceLedger.Route.LOCAL)
    TaskEvidenceLedger.localResult(2, Action.Home, Result.success("Home OK"))
    check(TaskEvidenceLedger.get(2)?.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED)

    TaskEvidenceLedger.begin(3)
    TaskEvidenceLedger.route(3, TaskEvidenceLedger.Route.CLOUD)
    TaskEvidenceLedger.modelReturned(3)
    check(TaskEvidenceLedger.get(3)?.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED)
    TaskEvidenceLedger.localResult(3, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
    check(TaskEvidenceLedger.get(3)?.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED)
    check(TaskEvidenceLedger.get(3)?.actionReceipts?.total == 0)
    check(TaskEvidenceLedger.latencyDiagnostic().contains("local_n=2"))
    check(TaskEvidenceLedger.latencyDiagnostic().contains("cloud_n=1"))
    val journal = TaskEvidenceLedger.detailedDiagnostic()
    check(journal.contains("task=1 route=LOCAL status=STATE_CONFIRMED"))
    check(journal.contains("task=3 route=CLOUD status=RETURNED_UNVERIFIED"))
    check(!journal.contains("Flashlight off confirmed"))
    check(TaskEvidenceLedger.latencyDiagnostic().contains("p50_ms="))
    check(TaskEvidenceLedger.latencyDiagnostic().contains("p90_ms="))

    // Cloud voice tasks count individual Android outcomes without promoting
    // the whole multi-step request to fully verified execution.
    TaskEvidenceLedger.begin(300)
    TaskEvidenceLedger.route(300, TaskEvidenceLedger.Route.CLOUD)
    TaskEvidenceLedger.recordActionResult(300, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
    TaskEvidenceLedger.recordActionResult(300, Action.SetFlashlight(false), Result.success("Flashlight off confirmed"))
    TaskEvidenceLedger.recordActionResult(300, Action.Home, Result.success("Home OK"))
    TaskEvidenceLedger.recordActionResult(300, Action.Home, Result.failure(SecurityException("blocked")))
    val cloudSteps = checkNotNull(TaskEvidenceLedger.get(300)).actionReceipts
    check(cloudSteps.total == 4)
    check(cloudSteps.stateConfirmed == 2)
    check(cloudSteps.returnedUnverified == 1)
    check(cloudSteps.blocked == 1)
    check(cloudSteps.failed == 0)
    check(cloudSteps.cancelled == 0)
    TaskEvidenceLedger.modelReturned(300)
    check(TaskEvidenceLedger.get(300)?.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED)
    check(TaskEvidenceLedger.detailedDiagnostic().contains("actions_total=4"))
    check(TaskEvidenceLedger.detailedDiagnostic().contains("actions_state_confirmed=2"))
    TaskEvidenceLedger.recordActionResult(300, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
    check(TaskEvidenceLedger.get(300)?.actionReceipts?.total == 4)
    TaskEvidenceLedger.begin(301)
    TaskEvidenceLedger.cancelled(301)
    TaskEvidenceLedger.recordActionResult(301, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
    check(TaskEvidenceLedger.get(301)?.actionReceipts?.total == 0)
    TaskEvidenceLedger.recordActionResult(99999, Action.Home, Result.success("Home OK"))
    check(TaskEvidenceLedger.get(99999) == null)

    // Result typing must not confuse ON/OFF or retain failure payloads.
    TaskEvidenceLedger.begin(302)
    TaskEvidenceLedger.route(302, TaskEvidenceLedger.Route.CLOUD)
    TaskEvidenceLedger.recordActionResult(302, Action.SetFlashlight(true), Result.success("Flashlight off confirmed"))
    TaskEvidenceLedger.recordActionResult(302, Action.SetFlashlight(false), Result.success("Flashlight on confirmed"))
    TaskEvidenceLedger.recordActionResult(302, Action.Home, Result.failure(IllegalStateException("PRIVATE_FAILURE_PAYLOAD")))
    TaskEvidenceLedger.recordActionResult(302, Action.Home, Result.failure(java.util.concurrent.CancellationException("PRIVATE_CANCEL_PAYLOAD")))
    val typed = checkNotNull(TaskEvidenceLedger.get(302))
    check(typed.status == TaskEvidenceLedger.Status.RUNNING)
    check(typed.actionReceipts.total == 4)
    check(typed.actionReceipts.stateConfirmed == 0)
    check(typed.actionReceipts.returnedUnverified == 2)
    check(typed.actionReceipts.failed == 1)
    check(typed.actionReceipts.cancelled == 1)
    check(typed.actionReceipts.blocked == 0)
    check(!TaskEvidenceLedger.detailedDiagnostic().contains("PRIVATE_"))
    check(TaskEvidenceLedger.get(300)?.actionReceipts?.total == 4)
    TaskEvidenceLedger.cancelled(302)
    TaskEvidenceLedger.recordActionResult(302, Action.Home, Result.success("Home OK"))
    check(TaskEvidenceLedger.get(302)?.actionReceipts == typed.actionReceipts)

    TaskEvidenceLedger.begin(4)
    TaskEvidenceLedger.pendingConfirmation(4)
    check(TaskEvidenceLedger.get(4)?.status == TaskEvidenceLedger.Status.WAITING_CONFIRMATION)
    check(TaskEvidenceLedger.get(4)?.durationMs == null)
    TaskEvidenceLedger.localResult(4, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
    check(TaskEvidenceLedger.get(4)?.status == TaskEvidenceLedger.Status.STATE_CONFIRMED)
    check(TaskEvidenceLedger.get(4)?.hadConfirmation == true)
    check(TaskEvidenceLedger.latencyDiagnostic().contains("local_n=2"))

    TaskEvidenceLedger.begin(5)
    TaskEvidenceLedger.cancelled(5)
    val cancelledDuration = TaskEvidenceLedger.get(5)?.durationMs
    check(cancelledDuration != null && cancelledDuration >= 0L)
    TaskEvidenceLedger.localResult(5, Action.SetFlashlight(false), Result.success("Flashlight off confirmed"))
    check(TaskEvidenceLedger.get(5)?.status == TaskEvidenceLedger.Status.CANCELLED)
    check(TaskEvidenceLedger.get(5)?.durationMs == cancelledDuration)

    TaskEvidenceLedger.begin(6)
    TaskEvidenceLedger.blocked(6)
    check(TaskEvidenceLedger.get(6)?.status == TaskEvidenceLedger.Status.BLOCKED)
    TaskEvidenceLedger.begin(7)
    TaskEvidenceLedger.failed(7)
    check(TaskEvidenceLedger.get(7)?.status == TaskEvidenceLedger.Status.FAILED)
    TaskEvidenceLedger.begin(8)
    TaskEvidenceLedger.localResult(8, Action.SetFlashlight(false), Result.failure(IllegalStateException("broken")))
    check(TaskEvidenceLedger.get(8)?.status == TaskEvidenceLedger.Status.FAILED)
    TaskEvidenceLedger.begin(151)
    TaskEvidenceLedger.localResult(151, Action.Home, Result.failure(SecurityException("denied")))
    check(TaskEvidenceLedger.get(151)?.status == TaskEvidenceLedger.Status.BLOCKED)
    TaskEvidenceLedger.begin(8)
    check(TaskEvidenceLedger.get(8)?.status == TaskEvidenceLedger.Status.FAILED)
    TaskEvidenceLedger.begin(152)
    TaskEvidenceLedger.localResult(
        152, Action.Home, Result.failure(java.util.concurrent.CancellationException("cancelled"))
    )
    check(TaskEvidenceLedger.get(152)?.status == TaskEvidenceLedger.Status.CANCELLED)

    TaskEvidenceLedger.localResult(999, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
    check(TaskEvidenceLedger.get(999) == null)

    for (id in 9L..150L) TaskEvidenceLedger.begin(id)
    check(TaskEvidenceLedger.recent(100).size == 32)
    check(TaskEvidenceLedger.get(1) == null)
    check(TaskEvidenceLedger.recent(-2).isEmpty())
    check(TaskEvidenceLedger.diagnostic().length < 600)
    val gate = java.util.concurrent.CountDownLatch(1)
    val failures = java.util.concurrent.atomic.AtomicInteger(0)
    val workers = (0..3).map { worker ->
        Thread {
            try {
                gate.await()
                repeat(60) { n ->
                    val id = (worker * 1000L) + n + 1000L
                    TaskEvidenceLedger.begin(id)
                    TaskEvidenceLedger.route(id, TaskEvidenceLedger.Route.LOCAL)
                    TaskEvidenceLedger.localResult(id, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
                }
            } catch (_: Throwable) {
                failures.incrementAndGet()
            }
        }.also { it.start() }
    }
    gate.countDown()
    workers.forEach { it.join() }
    check(failures.get() == 0)
    check(TaskEvidenceLedger.recent(500).size == 32)
    check(TaskEvidenceLedger.latencyDiagnostic().contains("p50_ms="))
    // A successful dispatch is not an observation of the Android end-state.
    fun verify(action: Action, result: Result<String>, successReply: String) =
        CompletionVerifier.local(action, result, successReply)

    val torchOn = verify(
        Action.SetFlashlight(true), Result.success("Flashlight on confirmed"), "Фонарик включён."
    )
    check(torchOn.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(torchOn.reply == "Фонарик включён.")

    val torchOff = verify(
        Action.SetFlashlight(false), Result.success("Flashlight off confirmed"), "Фонарик выключен."
    )
    check(torchOff.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(torchOff.reply == "Фонарик выключен.")

    val fakeTorch = verify(
        Action.SetFlashlight(true), Result.success("Request sent"), "Фонарик включён."
    )
    check(fakeTorch.evidence == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)
    check(!fakeTorch.reply.contains("включён"))

    for (action in listOf(Action.Home, Action.Back, Action.Recents, Action.Notifications)) {
        val dispatch = verify(action, Result.success("Gesture completed"), "Готово.")
        check(dispatch.evidence == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)
        check(dispatch.reply.contains("не подтверждён"))
    }

    val volume = verify(
        Action.SetVolume(37), Result.success("Media volume 38% confirmed"), "Громкость изменена."
    )
    check(volume.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(volume.reply == "Громкость изменена.")

    val broken = verify(
        Action.SetFlashlight(false), Result.failure(IllegalStateException("broken")), "Готово."
    )
    check(broken.evidence == VoiceTaskTrace.Evidence.FAILED)
    check(broken.reply == "Не удалось выполнить действие.")

    val denied = verify(Action.Home, Result.failure(SecurityException("denied")), "Готово.")
    check(denied.evidence == VoiceTaskTrace.Evidence.BLOCKED)
    check(denied.reply == "Действие заблокировано.")
    val cancelled = verify(
        Action.Home,
        Result.failure(java.util.concurrent.CancellationException("cancelled")),
        "Готово."
    )
    check(cancelled.evidence == VoiceTaskTrace.Evidence.CANCELLED)
    check(cancelled.reply == "Команда отменена.")
    // A caller-provided success string is never trusted without verified evidence.
    val claimed = verify(Action.Home, Result.success("Home OK"), "Я точно всё сделал!")
    check(claimed.reply != "Я точно всё сделал!")
    println("CompletionVerifier PASS: confirmed, unverified, failure, denial, false-claim guard")

    println("TaskEvidenceLedgerTest PASS: proof gate, cancellation, bounds, concurrency, latency samples")
}
