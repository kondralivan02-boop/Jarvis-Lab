package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveVolumeMeaningPort as Port

/** Source-backed TaskContext + read-only symbolic grounding, not Android execution. */
fun main() {
    var checks = 0
    fun assertThat(ok: Boolean, what: String) { check(ok) { what }; checks++ }
    val now = 10000L
    val epoch = AgentCommandCancellation.snapshot()
    val task = TaskContext.begin(epoch)
    val pending = requireNotNull(TaskContext.beginMeaning(task, TaskContext.Meaning(),
        TaskContext.Turn("u1", TaskContext.Origin.USER_TURN), epoch))
    val cognitive = Bridge.CognitiveRef(7000, 901, 3, epoch, 9)
    fun continuity(revision: Long = pending.token.revision,
                   origin: Bridge.MeaningOrigin = Bridge.MeaningOrigin.USER_TURN): Bridge.Verdict.Continuity {
        val shadow = Bridge.ShadowRef(task.taskId, task.requestGeneration, epoch, revision, origin)
        return Bridge.inspect(Bridge.Input(shadow, cognitive, epoch, 3, task.requestGeneration,
            revision, Bridge.ResultRef(null, null, false), TaskContext.isFresh(task))) as Bridge.Verdict.Continuity
    }
    fun fields(meaning: TaskContext.Meaning) = Port.MeaningFields(meaning.downSteps,
        meaning.conditions, meaning.negations, meaning.order, meaning.unsupported)
    fun world(index: String = "6", maximum: String = "15",
              source: Core.Source = Core.Source.DEVICE_ADAPTER,
              timestampMs: Long = now,
              extra: List<Core.Observation> = emptyList()): Core.World = Core.World(9,
        listOf(Core.Observation(Core.Fact("audio.media.volume.index", index), timestampMs, source),
            Core.Observation(Core.Fact("audio.media.volume.max", maximum), timestampMs, source)) + extra)
    fun live(epochNow: Long = AgentCommandCancellation.snapshot(),
             revision: Long = pending.token.revision,
             active: Boolean = TaskContext.isFresh(task),
             session: Long = 3) = Port.LiveState(active, epochNow, session,
        TaskContext.current()?.requestGeneration ?: -1, revision)
    fun input(meaning: TaskContext.Meaning, c: Bridge.Verdict.Continuity = continuity(),
              world: Core.World = world(), live: Port.LiveState = live()) =
        Port.Input(c, fields(meaning), world, now, live)
    fun rejected(result: Port.Verdict, reason: Port.Rejection) =
        assertThat(result == Port.Verdict.Rejected(reason), "expected $reason got $result")

    assertThat(!Port.LIVE_INTEGRATION_ENABLED && Port.runtimeEntry() == Port.Verdict.Disabled,
        "experiment must stay OFF")
    rejected(Port.inspect(input(pending.meaning)), Port.Rejection.MISSING_QUANTITY)
    val clarified = requireNotNull(TaskContext.clarifyMeaning(pending.token, 2,
        TaskContext.Turn("u2", TaskContext.Origin.USER_TURN), epoch))
    assertThat(clarified.token.revision == 2L && !TaskContext.isMeaningFresh(pending.token, epoch),
        "real clarification advances meaning revision")
    val ready = continuity(revision = clarified.token.revision)
    val currentLive = live(revision = clarified.token.revision)
    val candidate = Port.inspect(input(clarified.meaning, ready, live = currentLive))
        as? Port.Verdict.Candidate ?: error("read-only volume candidate missing")
    assertThat(candidate.goal.desired.single() == Core.Fact("audio.media.volume.index", "4") &&
        candidate.shadowTaskId == task.taskId && candidate.meaningRevision == clarified.token.revision,
        "two volume steps grounded without changing task identity")
    val symbolic = Core.propose(candidate.goal, world(), listOf(candidate.capability), now)
    assertThat(symbolic is Core.Proposal.Plan && symbolic.steps.single().capabilityId ==
        "audio.media.set_volume", "existing symbolic planner consumes typed candidate")
    assertThat(!candidate.authorityGranted && !candidate.deviceEffectVerified && !candidate.taskCompleted,
        "no Android authority, proof or completion")
    rejected(Port.inspect(input(clarified.meaning, ready, live = live(revision = 1))),
        Port.Rejection.STALE_TASK)
    rejected(Port.inspect(input(clarified.meaning, ready, live = live(session = 4, revision = 2))),
        Port.Rejection.STALE_TASK)
    rejected(Port.inspect(input(clarified.meaning, continuity(2, Bridge.MeaningOrigin.CELL), live = currentLive)),
        Port.Rejection.NON_USER_MEANING)
    rejected(Port.inspect(input(clarified.meaning, continuity(2, Bridge.MeaningOrigin.MODEL), live = currentLive)),
        Port.Rejection.NON_USER_MEANING)
    rejected(Port.inspect(input(clarified.meaning.copy(conditions = listOf("after sunset")), ready,
        live = currentLive)), Port.Rejection.UNRESOLVED_CONSTRAINTS)
    rejected(Port.inspect(input(clarified.meaning.copy(negations = setOf("do not change calls")), ready,
        live = currentLive)), Port.Rejection.UNRESOLVED_CONSTRAINTS)
    rejected(Port.inspect(input(clarified.meaning.copy(order = listOf("after Wi-Fi")), ready,
        live = currentLive)), Port.Rejection.UNRESOLVED_CONSTRAINTS)
    rejected(Port.inspect(input(clarified.meaning.copy(unsupported = setOf("ambient mood")), ready,
        live = currentLive)), Port.Rejection.UNSUPPORTED_MEANING)
    rejected(Port.inspect(input(clarified.meaning, ready, world(source = Core.Source.MEMORY_OR_MODEL),
        currentLive)), Port.Rejection.STALE_OR_UNTRUSTED_WORLD)
    rejected(Port.inspect(input(clarified.meaning, ready, world(source = Core.Source.SYNTHETIC_DIAGNOSTIC),
        currentLive)), Port.Rejection.STALE_OR_UNTRUSTED_WORLD)
    rejected(Port.inspect(input(clarified.meaning, ready, world(timestampMs = 0L), currentLive)),
        Port.Rejection.STALE_OR_UNTRUSTED_WORLD)
    rejected(Port.inspect(input(clarified.meaning, ready, world(maximum = "0"), currentLive)),
        Port.Rejection.INVALID_VOLUME_WORLD)
    rejected(Port.inspect(input(clarified.meaning, ready, world(index = "20"), currentLive)),
        Port.Rejection.INVALID_VOLUME_WORLD)
    rejected(Port.inspect(input(clarified.meaning, ready, world(extra = listOf(
        Core.Observation(Core.Fact("audio.media.volume.index", "7"), now, Core.Source.DEVICE_ADAPTER))),
        currentLive)), Port.Rejection.INVALID_VOLUME_WORLD)
    AgentCommandCancellation.cancel()
    rejected(Port.inspect(input(clarified.meaning, ready, live = live(revision = 2))),
        Port.Rejection.STALE_TASK)
    TaskContext.invalidateAll()
    assertThat(!TaskContext.isMeaningFresh(clarified.token, epoch), "no lasting permission or memory")
    println("STAGE_C_VOLUME_MEANING_PASS checks=$checks android=NOT_RUN cell=UNCHANGED")
}
