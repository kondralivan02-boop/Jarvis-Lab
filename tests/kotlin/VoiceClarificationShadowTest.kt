package io.jarvis.mobile.voice

import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.AgentRuntime
import io.jarvis.mobile.agent.runtime.LocalBrainShadowObserver
import io.jarvis.mobile.agent.runtime.TaskContext

/** Real AgentRuntime and TaskContext; Android dependencies are host stubs. */
fun main() {
    var checks = 0
    fun verify(value: Boolean, label: String) { check(value) { label }; checks++ }
    fun observe(text: String, id: String, at: Long) =
        VoiceClarificationShadow.observeAccepted(text, id, at)

    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED = true
    AgentCommandCancellation.epoch = 7
    VoiceClarificationShadow.reset()
    verify(observe("убавь громкость", "v1", 1_000) == null, "OFF without installed sink")
    verify(TaskContext.current() == null, "OFF allocates no task")
    LocalBrainShadowObserver.install(LocalBrainShadowObserver.Sink { _, _, _ -> })
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
    verify(observe("убавь громкость", "v2", 1_000) == null, "stable build blocked")
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED = false
    verify(observe("убавь громкость", "v3", 1_000) == null, "build flag OFF")
    BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED = true
    verify(observe("убавь громкость, но не выключай", "v4", 1_000) == null, "modifiers not dropped")
    verify(observe("убавь громкость.", "v5", 1_000) == null, "exact grammar only")

    val first = requireNotNull(observe("Убавь громкость", "v6", 1_000))
    verify(first.meaning.downSteps == null && first.token.revision == 1L, "quantity unknown")
    verify(first.turns.single().id == "v6", "first voice provenance")
    verify(!TaskContext.authorityFor(first.token.taskId), "shadow has no Android authority")
    val second = requireNotNull(observe("на два деления", "v7", 2_000))
    verify(second.token.taskId == first.token.taskId &&
        second.token.generation == first.token.generation, "same task and generation")
    verify(second.token.revision == 2L && second.meaning.downSteps == 2, "quantity filled")
    verify(second.turns.map { it.id } == listOf("v6", "v7"), "both turns retained")
    verify(TaskContext.isMeaningFresh(second.token, 7), "fresh for shadow preview")
    verify(observe("на три деления", "v8", 2_100) == null, "third turn cannot revise")
    verify(!TaskContext.isMeaningFresh(second.token, 7), "unrelated turn clears old meaning")

    val duplicate = requireNotNull(observe("уменьши громкость", "dup", 3_000))
    verify(observe("на 2 деления", "dup", 3_100) == null, "same turn cannot fill slot")
    verify(!TaskContext.isMeaningFresh(duplicate.token, 7), "duplicate clears slot")
    val expired = requireNotNull(observe("сделай громкость тише", "exp", 4_000))
    verify(observe("на одно деление", "exp2", 14_001) == null, "10s deadline")
    verify(!TaskContext.isMeaningFresh(expired.token, 7), "expired task cancelled")
    val backwards = requireNotNull(observe("убавь громкость", "back", 20_000))
    verify(observe("на два деления", "back2", 19_999) == null, "clock reversal")
    verify(!TaskContext.isMeaningFresh(backwards.token, 7), "clock reversal clears task")
    val unsupported = requireNotNull(observe("убавь громкость", "extra", 30_000))
    verify(observe("на два деления если играет музыка", "extra2", 30_100) == null,
        "second turn modifiers cannot be dropped")
    verify(!TaskContext.isMeaningFresh(unsupported.token, 7), "unsupported turn cancels slot")

    val stopped = requireNotNull(observe("убавь громкость", "stop", 40_000))
    AgentCommandCancellation.epoch++
    verify(observe("на два деления", "stop2", 40_100) == null, "STOP rejects old epoch")
    verify(!TaskContext.isMeaningFresh(stopped.token, 7), "STOP invalidates old meaning")
    AgentCommandCancellation.epoch = 7
    val reset = requireNotNull(observe("убавь громкость", "reset", 50_000))
    VoiceClarificationShadow.reset()
    verify(!TaskContext.isMeaningFresh(reset.token, 7), "service teardown clears meaning")
    verify(observe("на два деления", "reset2", 50_100) == null, "no post-reset attachment")
    // L-08: the same accepted voice task is lent to a read-only model sink,
    // not reopened by LocalBrainShadowObserver.observe().
    var delivered = 0
    var deliveredText: String? = null
    var deliveredMeaning: TaskContext.MeaningSnapshot? = null
    var borrowedActive: (() -> Boolean)? = null
    LocalBrainShadowObserver.install(object : LocalBrainShadowObserver.Sink {
        override fun enqueue(text: String, task: TaskContext.Task, active: () -> Boolean) = Unit
        override fun observeAcceptedMeaning(
            text: String, meaning: TaskContext.MeaningSnapshot, active: () -> Boolean
        ) {
            delivered++
            deliveredText = text
            deliveredMeaning = meaning
            borrowedActive = active
        }
    })
    val sharedFirst = requireNotNull(observe("убавь громкость", "shared1", 55_000))
    verify(delivered == 0, "incomplete first turn cannot reach weights")
    val shared = requireNotNull(observe("на два деления", "shared2", 55_100))
    verify(delivered == 1 && deliveredText == "убавь громкость",
        "accepted two-turn meaning reaches model exactly once")
    verify(deliveredMeaning == shared && shared.token.taskId == sharedFirst.token.taskId,
        "borrowed meaning retains original task identity and revision")
    val liveBorrow = requireNotNull(borrowedActive)
    verify(liveBorrow(), "accepted borrowed callback is fresh")
    verify(TaskContext.current()?.stage == TaskContext.Stage.OPENED,
        "model observation does not advance the voice-owned task")

    // Neither routing nor a stale/forged meaning may replace this task.
    AgentRuntime.matchLocal("на два деления", observeShadow = false)
    verify(TaskContext.isMeaningFresh(shared.token, 7),
        "local routing must preserve accepted two-turn meaning")
    verify(TaskContext.currentMeaningIfFresh(7)?.token == shared.token,
        "routing must not replace the accepted TaskContext owner")
    LocalBrainShadowObserver.observeAcceptedMeaning(
        "убавь громкость", shared.copy(meaning = shared.meaning.copy(downSteps = 3)))
    verify(delivered == 1 && liveBorrow(), "forged meaning cannot reach model or invalidate owner")

    // If a second observer independently opens a task, the old meaning MUST
    // become stale; closing the voice-owned slot must never cancel that
    // newer observer's task. This is diagnostic only, not a desired live path.
    LocalBrainShadowObserver.observe("shadow diagnostic", 7) { true }
    verify(!TaskContext.isMeaningFresh(shared.token, 7),
        "independent shadow begin invalidates the old meaning")
    verify(!liveBorrow(), "previous borrowed callback invalid after owner superseded")
    val independent = requireNotNull(TaskContext.current())
    verify(independent.taskId != shared.token.taskId,
        "independent shadow gets a distinct task id")
    VoiceClarificationShadow.reset()
    verify(TaskContext.isFresh(independent),
        "voice reset must not cancel a newer independent shadow task")
    TaskContext.close(independent)

    // The borrowed model cannot silently discard modifiers from valid USER_TURN
    // snapshots, even when their task identity and revision are otherwise fresh.
    val constrained = listOf(
        "negations" to TaskContext.Meaning(negations = setOf("не выключай")),
        "conditions" to TaskContext.Meaning(conditions = listOf("если играет музыка")),
        "order" to TaskContext.Meaning(order = listOf("сначала")),
        "unsupported" to TaskContext.Meaning(unsupported = setOf("unknown"))
    )
    for ((kind, typed) in constrained) {
        val task = TaskContext.begin(7)
        val one = requireNotNull(TaskContext.beginMeaning(
            task, typed, TaskContext.Turn("kind:$kind:first", TaskContext.Origin.USER_TURN), 7))
        val two = requireNotNull(TaskContext.clarifyMeaning(
            one.token, 2, TaskContext.Turn("kind:$kind:second", TaskContext.Origin.USER_TURN), 7))
        LocalBrainShadowObserver.observeAcceptedMeaning("убавь громкость", two)
        verify(delivered == 1, "$kind must not be dropped for model inference")
        TaskContext.cancel(task)
    }

    // STOP after accepted meaning must invalidate an already-delivered callback.
    requireNotNull(observe("убавь громкость", "stop-shared1", 57_000))
    val beforeStop = requireNotNull(observe("на два деления", "stop-shared2", 57_200))
    val stopBorrow = requireNotNull(borrowedActive)
    verify(stopBorrow() && TaskContext.isMeaningFresh(beforeStop.token, 7),
        "borrow is active before STOP")
    AgentCommandCancellation.epoch++
    verify(!stopBorrow() && !TaskContext.isMeaningFresh(beforeStop.token, 7),
        "STOP invalidates borrowed model callback")
    VoiceClarificationShadow.reset()
    AgentCommandCancellation.epoch = 7

    val disabled = requireNotNull(observe("убавь громкость", "off", 60_000))
    LocalBrainShadowObserver.install(null)
    verify(observe("на два деления", "off2", 60_100) == null, "switch OFF")
    verify(!TaskContext.isMeaningFresh(disabled.token, 7), "OFF invalidates context")
    verify(TaskContext.current() == null, "no live task after OFF")
    // A broken borrowed sink must not cancel/close the voice-owned context.
    var borrowedCalls = 0
    var throwingCallback: (() -> Boolean)? = null
    val brokenSink = object : LocalBrainShadowObserver.Sink {
        override fun enqueue(text: String, task: TaskContext.Task, active: () -> Boolean) =
            error("borrowed meaning must not enqueue an owned shadow task")
        override fun observeAcceptedMeaning(
            text: String, meaning: TaskContext.MeaningSnapshot, active: () -> Boolean
        ) {
            borrowedCalls++
            throwingCallback = active
            error("optional model failed")
        }
    }
    LocalBrainShadowObserver.install(brokenSink)
    requireNotNull(observe("убавь громкость", "broken1", 70_000))
    val retained = requireNotNull(observe("на два деления", "broken2", 70_100))
    verify(borrowedCalls == 1 && TaskContext.meaning(retained.token, 7) == retained,
        "throwing borrowed sink cannot mutate or cancel accepted meaning")
    verify(TaskContext.current()?.stage == TaskContext.Stage.OPENED &&
        !TaskContext.authorityFor(retained.token.taskId), "borrow grants no stage or authority")
    LocalBrainShadowObserver.observeAcceptedMeaning("", retained)
    LocalBrainShadowObserver.observeAcceptedMeaning("x".repeat(129), retained)
    verify(borrowedCalls == 1, "borrowed text remains bounded")
    val replacedCallback = requireNotNull(throwingCallback)
    verify(replacedCallback(), "failed sink does not revoke owner freshness")
    LocalBrainShadowObserver.install(brokenSink)
    val replacement = TaskContext.begin(7)
    verify(!replacedCallback(), "reinstalling the same sink revokes borrowed callback")
    LocalBrainShadowObserver.observeAcceptedMeaning("убавь громкость", retained)
    verify(borrowedCalls == 1 && TaskContext.isFresh(replacement),
        "stale borrowed delivery cannot replace or cancel successor")
    LocalBrainShadowObserver.install(null)
    VoiceClarificationShadow.reset()
    println("VOICE_CLARIFICATION_SHADOW_PASS $checks")
}
