package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveVolumeMeaningPort as Port
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveMeaningSnapshotBridge as Source

/** Source-anchored Lab JVM preflight; no Android observation or action performed. */
fun main() {
    var checks = 0
    fun verify(value: Boolean, label: String) { check(value) { label }; checks++ }
    val epoch = AgentCommandCancellation.snapshot()
    val task = TaskContext.begin(epoch)
    val first = requireNotNull(TaskContext.beginMeaning(task,
        TaskContext.Meaning(), TaskContext.Turn("source-u1", TaskContext.Origin.USER_TURN), epoch))
    val cog = Bridge.CognitiveRef(9021, 9022, 4, epoch, 19)
    fun binding(revision: Long, origin: Bridge.MeaningOrigin = Bridge.MeaningOrigin.USER_TURN) =
        Bridge.inspect(Bridge.Input(
            Bridge.ShadowRef(task.taskId, task.requestGeneration, epoch, revision, origin),
            cog, epoch, 4, task.requestGeneration, revision,
            Bridge.ResultRef(null, null, false), TaskContext.isFresh(task)
        )) as Bridge.Verdict.Continuity
    fun live(revision: Long) = Port.LiveState(TaskContext.isFresh(task),
        AgentCommandCancellation.snapshot(), 4, task.requestGeneration, revision)
    val world = Core.World(19, listOf(
        Core.Observation(Core.Fact("audio.media.volume.index", "6"), 10_000, Core.Source.DEVICE_ADAPTER),
        Core.Observation(Core.Fact("audio.media.volume.max", "15"), 10_000, Core.Source.DEVICE_ADAPTER)
    ))
    fun inspect(token: TaskContext.MeaningToken, revision: Long,
                origin: Bridge.MeaningOrigin = Bridge.MeaningOrigin.USER_TURN) =
        Source.inspectCurrent(binding(revision, origin), token, world, 10_000, live(revision))
    verify(!Source.LIVE_INTEGRATION_ENABLED && Source.runtimeEntry() == Port.Verdict.Disabled,
        "no live runtime")
    verify(inspect(first.token, 1) == Port.Verdict.Rejected(Port.Rejection.MISSING_QUANTITY),
        "unknown quantity requires clarification")
    val clarified = requireNotNull(TaskContext.clarifyMeaning(first.token, 2,
        TaskContext.Turn("source-u2", TaskContext.Origin.USER_TURN), epoch))
    val ready = inspect(clarified.token, 2) as? Port.Verdict.Candidate
        ?: error("current meaning did not reach the existing port")
    verify(ready.goal.desired.single() == Core.Fact("audio.media.volume.index", "4") &&
        !ready.authorityGranted && !ready.taskCompleted && !ready.deviceEffectVerified,
        "only verified source reaches read-only proposal")
    verify(inspect(first.token, 1) == Port.Verdict.Rejected(Port.Rejection.STALE_TASK),
        "old revision cannot be reused")
    verify(inspect(clarified.token.copy(taskId = task.taskId + 10), 2) ==
        Port.Verdict.Rejected(Port.Rejection.STALE_TASK), "forged task id refused")
    verify(inspect(clarified.token.copy(generation = task.requestGeneration + 1), 2) ==
        Port.Verdict.Rejected(Port.Rejection.STALE_TASK), "forged generation refused")
    verify(inspect(clarified.token.copy(epoch = epoch + 1), 2) ==
        Port.Verdict.Rejected(Port.Rejection.STALE_TASK), "forged epoch refused")
    verify(inspect(clarified.token, 2, Bridge.MeaningOrigin.MODEL) ==
        Port.Verdict.Rejected(Port.Rejection.NON_USER_MEANING), "model origin refused")
    verify(inspect(clarified.token, 2, Bridge.MeaningOrigin.CELL) ==
        Port.Verdict.Rejected(Port.Rejection.NON_USER_MEANING), "cell origin refused")
    val beforeClose = binding(2)
    TaskContext.close(task)
    verify(Source.inspectCurrent(beforeClose, clarified.token, world, 10_000, live(2)) ==
        Port.Verdict.Rejected(Port.Rejection.STALE_TASK), "closed task cannot reappear")
    println("STAGE_C_MEANING_SOURCE_PASS checks=$checks android=NOT_RUN authority=false")
}
