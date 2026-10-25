package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge

/** Exercises the actual pinned TaskContext source, never a copied adapter API. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, detail: String) { check(ok) { detail }; checks++ }

    val e0 = AgentCommandCancellation.snapshot()
    val task = TaskContext.begin(e0)
    val first = requireNotNull(TaskContext.beginMeaning(
        task, TaskContext.Meaning(conditions = listOf("keep condition")),
        TaskContext.Turn("initial", TaskContext.Origin.USER_TURN), e0
    ))
    val shadow = Bridge.ShadowRef(task.taskId, task.requestGeneration, task.cancellationEpoch,
        first.token.revision, Bridge.MeaningOrigin.USER_TURN)
    val cognitive = Bridge.CognitiveRef(7000, 901, 3, e0, 5)
    fun request(who: Bridge.ShadowRef = shadow, cog: Bridge.CognitiveRef = cognitive,
                epoch: Long = AgentCommandCancellation.snapshot(),
                session: Long = cognitive.sessionGeneration,
                generation: Long = TaskContext.current()?.requestGeneration ?: -1,
                revision: Long = who.meaningRevision,
                active: Boolean = TaskContext.isFresh(task)): Bridge.Input = Bridge.Input(
        who, cog, epoch, session, generation, revision, Bridge.ResultRef(null, null, false), active
    )

    verify(TaskContext.isMeaningFresh(first.token, e0), "real meaning token is live")
    val result = Bridge.inspect(request()) as? Bridge.Verdict.Continuity
        ?: error("real shadow task must produce read-only continuity")
    verify(result.shadow.taskId == task.taskId && result.shadow.taskId != result.cognitive.cognitiveTaskId &&
        result.shadow.taskId != result.cognitive.ledgerTaskId, "independent IDs preserved")
    verify(result.cycleIdentity().cognitiveTaskId == cognitive.cognitiveTaskId &&
        result.evidenceTaskRef().ledgerTaskId == cognitive.ledgerTaskId, "real CG-06 identity preserved")
    verify(!result.authorityGranted && !result.androidDispatched && !result.taskCompleted &&
        !result.resultConfirmed && !TaskContext.authorityFor(task.taskId), "no authority or device proof")
    verify(result.handoffIfCurrent(true, e0, 3, task.requestGeneration, first.token.revision) != null,
        "current request yields advisory handoff data only")

    val clarified = requireNotNull(TaskContext.clarifyMeaning(first.token, 2,
        TaskContext.Turn("clarify", TaskContext.Origin.USER_TURN), e0))
    verify(clarified.token.taskId == task.taskId && clarified.token.generation == task.requestGeneration &&
        clarified.token.revision == first.token.revision + 1, "clarification retains ID and advances revision")
    verify(!TaskContext.isMeaningFresh(first.token, e0) && TaskContext.isMeaningFresh(clarified.token, e0),
        "only clarified meaning stays live")
    verify(Bridge.inspect(request(revision = clarified.token.revision)) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.STALE_MEANING), "old snapshot rejected after clarification")
    verify(result.handoffIfCurrent(true, e0, 3, task.requestGeneration, clarified.token.revision) == null,
        "old proposal cannot cross meaning revision")
    val updatedShadow = shadow.copy(meaningRevision = clarified.token.revision)
    val updated = Bridge.inspect(request(who = updatedShadow, revision = clarified.token.revision))
    verify(updated is Bridge.Verdict.Continuity && !updated.authorityGranted,
        "updated meaning can be inspected without granting authority")

    val e1 = AgentCommandCancellation.cancel()
    verify(e1 != e0 && !AgentCommandCancellation.isActive(e0) &&
        !TaskContext.isMeaningFresh(clarified.token, e0), "real STOP invalidates meaning")
    verify(Bridge.inspect(request(who = updatedShadow, epoch = e1, revision = clarified.token.revision)) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.CANCELLED), "STOP rejects old continuity")
    verify(result.handoffIfCurrent(true, e1, 3, task.requestGeneration, clarified.token.revision) == null,
        "STOP revokes earlier read-only handoff")
    TaskContext.cancel(task)
    verify(!TaskContext.isFresh(task), "explicit cancellation closes shadow task")

    val newTask = TaskContext.begin(e1)
    val fresh = requireNotNull(TaskContext.beginMeaning(newTask, TaskContext.Meaning(),
        TaskContext.Turn("new", TaskContext.Origin.USER_TURN), e1))
    verify(newTask.taskId != task.taskId && newTask.requestGeneration > task.requestGeneration,
        "replacement has distinct shadow task ID and generation")
    val newShadow = Bridge.ShadowRef(newTask.taskId, newTask.requestGeneration, newTask.cancellationEpoch,
        fresh.token.revision, Bridge.MeaningOrigin.USER_TURN)
    val newCog = cognitive.copy(cancellationEpoch = e1, sessionGeneration = 4)
    verify(Bridge.inspect(request(who = newShadow, cog = newCog, epoch = e1,
        session = 4, generation = newTask.requestGeneration,
        revision = fresh.token.revision, active = TaskContext.isFresh(newTask))) is Bridge.Verdict.Continuity,
        "replacement retains its own independent identity")
    val newer = TaskContext.begin(e1)
    verify(!TaskContext.isFresh(newTask) && TaskContext.isFresh(newer), "same-epoch replacement invalidates predecessor")
    verify(Bridge.inspect(request(who = newShadow, cog = newCog, epoch = e1,
        session = 4, generation = newer.requestGeneration, revision = fresh.token.revision,
        active = true)) == Bridge.Verdict.Rejected(Bridge.Rejection.STALE_REQUEST),
        "request replacement rejected even when cancellation epoch is unchanged")
    verify(!TaskContext.isMeaningFresh(fresh.token, e1), "replacement invalidates previous meaning token")
    verify(TaskContext.beginMeaning(newer, TaskContext.Meaning(),
        TaskContext.Turn("model", TaskContext.Origin.MODEL), e1) == null,
        "MODEL cannot inject a user-origin meaning")
    verify(TaskContext.beginMeaning(newer, TaskContext.Meaning(),
        TaskContext.Turn("cell", TaskContext.Origin.CELL), e1) == null,
        "CELL cannot inject a user-origin meaning")
    TaskContext.invalidateAll()
    verify(TaskContext.current() == null && !TaskContext.isFresh(newer),
        "cleanup invalidates active shadow task")
    verify(Bridge.runtimeEntry() == Bridge.Verdict.Disabled && !Bridge.LIVE_INTEGRATION_ENABLED,
        "isolated test does not enable runtime integration")
    println("STAGE_C_REAL_TASK_CONTEXT_PASS checks=$checks android=NOT_RUN")
}
