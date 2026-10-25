package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.runtime.cognitive.MeaningGoalConnector
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--restart") {
        // A fresh JVM starts at STOP epoch zero; align the test epoch before creating meaning.
        while (AgentCommandCancellation.snapshot() < 7) AgentCommandCancellation.cancel()
        val old = TaskContext.MeaningToken(args[1], 1, 1, 7, 1)
        val fresh = TaskContext.begin(7)
        val newMeaning = requireNotNull(TaskContext.beginMeaning(fresh, TaskContext.Meaning(), TaskContext.Turn("first", TaskContext.Origin.USER_TURN), 7))
        check(newMeaning.token.taskId == old.taskId && newMeaning.token.generation == old.generation)
        check(TaskContext.clarifyMeaning(old, 2, TaskContext.Turn("second", TaskContext.Origin.USER_TURN), 7) == null)
        println("PROCESS_RESTART_PASS")
        return
    }
    var checks = 0
    while (AgentCommandCancellation.snapshot() < 7) AgentCommandCancellation.cancel()
    fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }
    fun start(meaning: TaskContext.Meaning = TaskContext.Meaning()): TaskContext.MeaningSnapshot {
        val task = TaskContext.begin(7)
        return requireNotNull(TaskContext.beginMeaning(task, meaning, TaskContext.Turn("first", TaskContext.Origin.USER_TURN), 7))
    }
    val conditions = mutableListOf("only when music is playing")
    val first = start(TaskContext.Meaning(conditions = conditions, negations = setOf("do not mute"), order = listOf("after reply")))
    conditions.clear()
    verify(first.meaning.conditions.size == 1, "input mutation cannot erase conditions")
    verify(first.meaning.downSteps == null, "missing quantity remains unknown")
    verify(TaskContext.clarifyMeaning(first.token, 2, TaskContext.Turn("first", TaskContext.Origin.USER_TURN), 7) == null, "same turn cannot clarify itself")
    val second = requireNotNull(TaskContext.clarifyMeaning(first.token, 2, TaskContext.Turn("second", TaskContext.Origin.USER_TURN), 7))
    verify(second.token.taskId == first.token.taskId && second.token.revision == first.token.revision + 1, "same task and next revision")
    verify(second.meaning == first.meaning.copy(downSteps = 2), "quantity amendment preserves all semantic constraints")
    verify(second.turns.map { it.id } == listOf("first", "second"), "both turn origins retained")
    verify(TaskContext.clarifyMeaning(first.token, 3, TaskContext.Turn("late", TaskContext.Origin.USER_TURN), 7) == null, "stale revision rejected")
    verify(TaskContext.clarifyMeaning(second.token, 3, TaskContext.Turn("third", TaskContext.Origin.USER_TURN), 7) == null, "filled quantity cannot be silently overwritten")
    verify(MeaningGoalConnector.preview(second.token, 8, 15, 7, 1000) == null, "uninterpreted conditions/order/negation cannot be dropped by reasoner")
    val missing = start()
    verify(MeaningGoalConnector.preview(missing.token, 8, 15, 7, 1000) == null, "missing slot blocks planning")
    for (origin in listOf(TaskContext.Origin.MODEL, TaskContext.Origin.CELL)) {
        verify(TaskContext.clarifyMeaning(missing.token, 2, TaskContext.Turn("inferred", origin), 7) == null, "model/memory cannot fill user slot")
    }
    verify(TaskContext.clarifyMeaning(missing.token, 0, TaskContext.Turn("invalid", TaskContext.Origin.USER_TURN), 7) == null, "zero is not a default")
    val complete = requireNotNull(TaskContext.clarifyMeaning(missing.token, 2, TaskContext.Turn("second", TaskContext.Origin.USER_TURN), 7))
    val preview = requireNotNull(MeaningGoalConnector.preview(complete.token, 8, 15, 7, 1000))
    verify(preview.target == 6 && !preview.authorityGranted && !preview.deviceEffectVerified, "two steps previewed without authority or evidence")
    verify(preview.proposal == GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN),
        "caller-supplied volume cannot become trusted DEVICE_ADAPTER observation or a plan")
    verify(MeaningGoalConnector.preview(complete.token, 1, 15, 7, 1000) == null, "insufficient volume must not silently reduce requested quantity")
    verify(!TaskContext.isMeaningFresh(missing.token, 7), "old meaning cannot support result")
    TaskContext.cancel(requireNotNull(TaskContext.current()))
    verify(MeaningGoalConnector.preview(complete.token, 8, 15, 7, 1000) == null, "STOP invalidates proposal")
    val cancelled = start()
    verify(TaskContext.clarifyMeaning(cancelled.token, 2, TaskContext.Turn("second", TaskContext.Origin.USER_TURN), 8) == null, "changed cancellation epoch rejected")
    verify(!TaskContext.isMeaningFresh(cancelled.token, 8), "epoch mismatch cannot be fresh")
    val replaced = start()
    TaskContext.begin(7)
    verify(TaskContext.clarifyMeaning(replaced.token, 2, TaskContext.Turn("second", TaskContext.Origin.USER_TURN), 7) == null, "replacement generation rejected")
    val disabled = start()
    TaskContext.invalidateAll()
    verify(!TaskContext.isMeaningFresh(disabled.token, 7), "disable clears meaning")
    val unsupported = start(TaskContext.Meaning(unsupported = setOf("unless headphones")))
    val filled = requireNotNull(TaskContext.clarifyMeaning(unsupported.token, 2, TaskContext.Turn("second", TaskContext.Origin.USER_TURN), 7))
    verify(filled.meaning.unsupported == unsupported.meaning.unsupported && MeaningGoalConnector.preview(filled.token, 8, 15, 7, 1000) == null, "unsupported semantics retained and blocked")
    val stopEpoch = AgentCommandCancellation.snapshot()
    val stoppedTask = TaskContext.begin(stopEpoch)
    val beforeStop = requireNotNull(TaskContext.beginMeaning(stoppedTask, TaskContext.Meaning(downSteps = 2), TaskContext.Turn("before-stop", TaskContext.Origin.USER_TURN), stopEpoch))
    verify(MeaningGoalConnector.preview(beforeStop.token, 8, 15, stopEpoch, 1000) != null, "preview exists before real STOP")
    AgentCommandCancellation.cancel()
    verify(MeaningGoalConnector.preview(beforeStop.token, 8, 15, stopEpoch, 1000) == null, "replayed old epoch after actual STOP cannot produce preview")
    verify(TaskContext.meaning(beforeStop.token, stopEpoch) == null, "direct meaning lookup must reject replayed epoch after STOP")
    verify(!TaskContext.isMeaningFresh(beforeStop.token, stopEpoch), "freshness must reject replayed epoch after STOP")
    verify(TaskContext.clarifyMeaning(beforeStop.token, 3, TaskContext.Turn("stale-epoch", TaskContext.Origin.USER_TURN), stopEpoch) == null,
        "direct clarification must reject replayed epoch after STOP")
    verify(TaskContext.clarifyMeaning(beforeStop.token, 2, TaskContext.Turn("after-stop", TaskContext.Origin.USER_TURN), AgentCommandCancellation.snapshot()) == null, "real STOP cancellation epoch rejects second turn")
    val java = java.io.File(System.getProperty("java.home"), "bin/java").path
    val child = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
        "io.jarvis.mobile.agent.runtime.ClarificationMeaningTestKt", "--restart", first.token.processId).inheritIO().start()
    verify(child.waitFor() == 0, "old token rejected in actual new JVM despite colliding numeric identity")
    println("CLARIFICATION_PASS $checks")
}
