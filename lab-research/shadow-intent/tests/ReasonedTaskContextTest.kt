package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.IntentKind
import io.jarvis.mobile.lab.research.shadow.ReasonedTaskContext as Context

fun main() {
    var assertions = 0
    fun verify(ok: Boolean) { check(ok); assertions++ }
    fun decision(text: String) = LogicalIntentCandidate.reason(text)
    fun start(text: String, steps: Int = 0, id: Long = 7, epoch: Long = 19) =
        Context.begin(id, epoch, decision(text), steps)
    fun receipt(step: Int, type: Context.Outcome, origin: Context.Origin = Context.Origin.EXECUTION_ADAPTER,
                id: Long = 7, epoch: Long = 19) = Context.Event.Receipt(id, epoch, step, type, origin)
    val confirmed = Context.Outcome.STATE_CONFIRMED
    val returned = Context.Outcome.RETURNED_UNVERIFIED

    for ((text, expected) in listOf(
        "что такое будильник" to Context.Phase.ANSWER_ONLY,
        "не делай скриншот" to Context.Phase.ACKNOWLEDGE_PROHIBITION,
        "сделай снимок" to Context.Phase.CLARIFY,
        "расскажи про таймер а потом поставь таймер" to Context.Phase.CLARIFY,
        "мне нужен таймер" to Context.Phase.DEFER
    )) {
        val initial = start(text)
        verify(initial.phase == expected && initial.expectedSteps == 0 && initial.receipts.isEmpty())
        verify(Context.advance(initial, receipt(1, confirmed)) === initial)
        verify(Context.advance(initial, Context.Event.ModelReturned(7, 19)) === initial)
    }

    val requested = start("поставь таймер", 2)
    verify(requested.phase == Context.Phase.AWAITING_EVIDENCE && requested.intent.kind == IntentKind.SET_TIMER)
    verify(!requested.needsExecutionReview && requested.confirmedSteps == 0)
    verify(Context.advance(requested, receipt(1, confirmed, Context.Origin.MODEL)) === requested)
    verify(Context.advance(requested, receipt(1, confirmed, id = 8)) === requested)
    verify(Context.advance(requested, receipt(1, confirmed, epoch = 18)) === requested)
    verify(Context.advance(requested, receipt(0, confirmed)) === requested)
    verify(Context.advance(requested, receipt(3, confirmed)) === requested)
    val onlyModel = Context.advance(requested, Context.Event.ModelReturned(7, 19))
    verify(onlyModel.modelReturned && onlyModel.phase == Context.Phase.RESULT_UNVERIFIED)
    verify(!onlyModel.needsExecutionReview && onlyModel.confirmedSteps == 0)
    val first = Context.advance(onlyModel, receipt(1, confirmed))
    verify(first.confirmedSteps == 1 && !first.needsExecutionReview)
    val partial = Context.advance(first, receipt(2, returned))
    verify(partial.phase == Context.Phase.RESULT_UNVERIFIED && partial.confirmedSteps == 1)
    val duplicate = Context.advance(partial, receipt(1, returned))
    verify(duplicate === partial)
    val done = Context.advance(partial, receipt(2, confirmed))
    verify(done.needsExecutionReview && done.confirmedSteps == 2)
    verify(Context.advance(done, receipt(2, Context.Outcome.FAILED)) === done)
    verify(Context.advance(done, Context.Event.Stop(7, 19)) === done)

    for ((type, terminal) in listOf(
        Context.Outcome.BLOCKED to Context.Phase.BLOCKED,
        Context.Outcome.FAILED to Context.Phase.FAILED,
        Context.Outcome.CANCELLED to Context.Phase.CANCELLED
    )) {
        val stopped = Context.advance(requested, receipt(1, type))
        verify(stopped.phase == terminal && !stopped.needsExecutionReview)
        verify(Context.advance(stopped, receipt(2, confirmed)) === stopped)
        verify(Context.advance(stopped, Context.Event.ModelReturned(7, 19)) === stopped)
    }
    val cancelled = Context.advance(requested, Context.Event.Stop(7, 19))
    verify(cancelled.phase == Context.Phase.CANCELLED)
    verify(Context.advance(cancelled, receipt(1, confirmed)) === cancelled)
    verify(Context.advance(requested, Context.Event.Stop(7, 20)) === requested)
    val needsOwner = Context.advance(requested, Context.Event.OwnerConfirmationRequired(7, 19))
    verify(needsOwner.phase == Context.Phase.WAITING_OWNER_CONFIRMATION)
    verify(Context.advance(needsOwner, receipt(1, confirmed)) === needsOwner)
    verify(Context.advance(needsOwner, Context.Event.ModelReturned(7, 19)) === needsOwner)
    verify(Context.advance(needsOwner, Context.Event.Stop(7, 19)).phase == Context.Phase.CANCELLED)
    val safety = start("открой камеру но не делай фото", 1)
    verify(safety.intent.prohibitsCameraCapture)
    verify(Context.advance(safety, receipt(1, confirmed)).needsExecutionReview)

    val invalid = listOf<() -> Unit>(
        { start("поставь таймер", 0) }, { start("поставь таймер", 5) },
        { start("что такое таймер", 1) }, { start("сделай снимок", 1) },
        { start("поставь таймер", 1, id = 0) }, { start("поставь таймер", 1, epoch = 0) }
    )
    for (checkInvalid in invalid) {
        var rejected = false
        try { checkInvalid() } catch (_: IllegalArgumentException) { rejected = true }
        verify(rejected)
    }
    verify(Context.Snapshot::class.java.declaredFields.none {
        listOf("transcript", "audio", "reply", "token", "secret").any { forbidden ->
            it.name.contains(forbidden, ignoreCase = true)
        }
    })
    println("REASONED TASK CONTEXT JVM: PASS; assertions=$assertions")
}
