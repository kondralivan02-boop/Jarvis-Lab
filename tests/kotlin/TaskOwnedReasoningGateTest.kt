package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveVolumeMeaningPort as Port
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge
import io.jarvis.mobile.agent.runtime.cognitive.TaskOwnedReasoningGate as Gate

fun main() {
    var checks = 0
    fun assertThat(ok: Boolean, what: String) { check(ok) { what }; checks++ }
    TaskOwnershipContract.restart()
    TaskContext.invalidateAll()

    val now = 10_000L
    val epoch = AgentCommandCancellation.snapshot()
    val task = TaskContext.begin(epoch)
    val pending = requireNotNull(TaskContext.beginMeaning(task, TaskContext.Meaning(),
        TaskContext.Turn("u1", TaskContext.Origin.USER_TURN), epoch))
    val clarified = requireNotNull(TaskContext.clarifyMeaning(pending.token, 2,
        TaskContext.Turn("u2", TaskContext.Origin.USER_TURN), epoch))
    val cognitive = Bridge.CognitiveRef(7000, 901, 3, epoch, 9)
    fun continuity(revision: Long = clarified.token.revision,
                   origin: Bridge.MeaningOrigin = Bridge.MeaningOrigin.USER_TURN): Bridge.Verdict.Continuity {
        val shadow = Bridge.ShadowRef(task.taskId, task.requestGeneration, epoch, revision, origin)
        return Bridge.inspect(Bridge.Input(shadow, cognitive, epoch, 3, task.requestGeneration,
            revision, Bridge.ResultRef(null, null, false), TaskContext.isFresh(task)))
            as Bridge.Verdict.Continuity
    }
    fun world(epochValue: Long = 9) = Core.World(epochValue, listOf(
        Core.Observation(Core.Fact("audio.media.volume.index", "6"), now, Core.Source.DEVICE_ADAPTER),
        Core.Observation(Core.Fact("audio.media.volume.max", "15"), now, Core.Source.DEVICE_ADAPTER)
    ))
    fun live(
        active: Boolean = TaskContext.isFresh(task),
        session: Long = 3,
        request: Long = task.requestGeneration,
        cancel: Long = epoch,
        revision: Long = clarified.token.revision,
        worldEpoch: Long = 9
    ) = Gate.LiveState(active, session, request, cancel, revision, worldEpoch)
    fun meaningFields() = Port.MeaningFields(clarified.meaning.downSteps,
        clarified.meaning.conditions, clarified.meaning.negations,
        clarified.meaning.order, clarified.meaning.unsupported)
    fun candidate(c: Bridge.Verdict.Continuity = continuity()): Port.Verdict.Candidate {
        val result = Port.inspect(Port.Input(c, meaningFields(), world(), now,
            Port.LiveState(true, epoch, 3, task.requestGeneration, clarified.token.revision)))
        return result as? Port.Verdict.Candidate ?: error("expected candidate, got $result")
    }

    assertThat(!Gate.LIVE_INTEGRATION_ENABLED && Gate.runtimeEntry() == Gate.Verdict.Disabled,
        "owned reasoning stays OFF")

    val ready = continuity()
    val typed = candidate(ready)
    val bound = Gate.bindOwnership(ready, typed, TaskOwnershipContract.production) as? Gate.BindVerdict.Bound
        ?: error("bindOwnership failed")
    assertThat(bound.owned.binding.identity.shadowTaskId == task.taskId &&
        bound.owned.binding.identity.cognitiveTaskId == 7000L &&
        bound.owned.binding.identity.ledgerTaskId == 901L &&
        bound.owned.binding.identity.requestGeneration == task.requestGeneration &&
        bound.owned.binding.identity.meaningRevision == clarified.token.revision &&
        !bound.owned.authorityGranted,
        "bind keeps distinct ids and grants no authority")

    val owned = Gate.proposeIfOwned(bound.owned, { live() }, world(), now)
    assertThat(owned is Gate.Verdict.OwnedProposal, "owned propose succeeded")
    val token = owned as Gate.Verdict.OwnedProposal
    val revealed = Gate.revealIfOwned(token, { live() }) as Gate.RevealVerdict.Revealed
    val steps = (revealed.proposal as? Core.Proposal.Plan)?.steps
    assertThat(steps != null && steps.single().capabilityId == "audio.media.set_volume" &&
        !revealed.authorityGranted && !revealed.androidDispatched &&
        revealed.shadowTaskId == task.taskId && revealed.cognitiveTaskId == 7000L,
        "revealIfOwned yields a typed plan without dispatch")

    val again = Gate.bindOwnership(ready, typed, TaskOwnershipContract.production) as Gate.BindVerdict.Bound
    val stale = Gate.proposeIfOwned(bound.owned, { live() }, world(), now)
    assertThat(stale == Gate.Verdict.Rejected(Gate.Rejection.NO_OWNER) ||
        stale == Gate.Verdict.Rejected(Gate.Rejection.STALE_OWNER),
        "re-bind rejects the previous owned decision, got $stale")
    assertThat(Gate.proposeIfOwned(again.owned, { live() }, world(), now) is Gate.Verdict.OwnedProposal,
        "newest owner can still propose")

    TaskOwnershipContract.cancel(again.owned.binding)
    assertThat(Gate.proposeIfOwned(again.owned, { live() }, world(), now) ==
        Gate.Verdict.Rejected(Gate.Rejection.NO_OWNER), "cancel rejects owned propose")
    assertThat(Gate.revealIfOwned(token, { live() }) ==
        Gate.RevealVerdict.Rejected(Gate.Rejection.NO_OWNER),
        "cancel rejects revealIfOwned of the earlier proposal")

    val rebound = Gate.bindOwnership(ready, typed, TaskOwnershipContract.production) as Gate.BindVerdict.Bound
    val reboundToken = Gate.proposeIfOwned(rebound.owned, { live() }, world(), now)
        as Gate.Verdict.OwnedProposal
    assertThat(Gate.revealIfOwned(reboundToken, { live() }) is Gate.RevealVerdict.Revealed,
        "fresh proposal remains revealable while owner is live")
    assertThat(Gate.proposeIfOwned(rebound.owned, { live(request = task.requestGeneration + 1) },
        world(), now) == Gate.Verdict.Rejected(Gate.Rejection.STALE_OWNER),
        "stale request generation rejects the decision")
    assertThat(Gate.proposeIfOwned(rebound.owned, { live(revision = 1) }, world(), now) ==
        Gate.Verdict.Rejected(Gate.Rejection.STALE_OWNER),
        "stale meaning revision rejects the decision")
    assertThat(Gate.proposeIfOwned(rebound.owned, { live(worldEpoch = 10) }, world(), now) ==
        Gate.Verdict.Rejected(Gate.Rejection.STALE_OWNER),
        "world/context change rejects the decision")
    assertThat(Gate.revealIfOwned(reboundToken, { live(revision = 1) }) ==
        Gate.RevealVerdict.Rejected(Gate.Rejection.STALE_OWNER),
        "revealIfOwned rejects after meaning change")

    val epochLive = java.util.concurrent.atomic.AtomicLong(epoch)
    val stoppedMid = Gate.proposeIfOwned(rebound.owned, {
        Gate.LiveState(true, 3, task.requestGeneration, epochLive.get(),
            clarified.token.revision, 9).also {
            epochLive.compareAndSet(epoch, epoch + 1)
        }
    }, world(), now)
    assertThat(stoppedMid == Gate.Verdict.Rejected(Gate.Rejection.CANCELLED_DURING_REASONING),
        "STOP during reasoning rejects mid-call, got $stoppedMid")

    AgentCommandCancellation.cancel()
    val afterStop = AgentCommandCancellation.snapshot()
    assertThat(Gate.proposeIfOwned(rebound.owned, { live(cancel = afterStop) }, world(), now) ==
        Gate.Verdict.Rejected(Gate.Rejection.STALE_OWNER),
        "STOP/cancel epoch rejects the decision")
    assertThat(Gate.revealIfOwned(reboundToken, { live(cancel = afterStop) }) ==
        Gate.RevealVerdict.Rejected(Gate.Rejection.STALE_OWNER),
        "revealIfOwned rejects after STOP")

    TaskOwnershipContract.restart()
    TaskContext.invalidateAll()
    val epoch2 = AgentCommandCancellation.snapshot()
    val task2 = TaskContext.begin(epoch2)
    val meaning2 = requireNotNull(TaskContext.beginMeaning(task2, TaskContext.Meaning(),
        TaskContext.Turn("v1", TaskContext.Origin.USER_TURN), epoch2))
    val clarified2 = requireNotNull(TaskContext.clarifyMeaning(meaning2.token, 2,
        TaskContext.Turn("v2", TaskContext.Origin.USER_TURN), epoch2))
    val c2 = Bridge.CognitiveRef(7001, 902, 3, epoch2, 9)
    val shadow2 = Bridge.ShadowRef(task2.taskId, task2.requestGeneration, epoch2,
        clarified2.token.revision, Bridge.MeaningOrigin.USER_TURN)
    val cont2 = Bridge.inspect(Bridge.Input(shadow2, c2, epoch2, 3, task2.requestGeneration,
        clarified2.token.revision, Bridge.ResultRef(null, null, false), true))
        as Bridge.Verdict.Continuity
    val modelCont = Bridge.inspect(Bridge.Input(
        shadow2.copy(meaningOrigin = Bridge.MeaningOrigin.MODEL), c2, epoch2, 3,
        task2.requestGeneration, clarified2.token.revision,
        Bridge.ResultRef(null, null, false), true)) as Bridge.Verdict.Continuity
    val cand2 = Port.inspect(Port.Input(cont2, Port.MeaningFields(clarified2.meaning.downSteps,
        emptyList(), emptySet(), emptyList(), emptySet()), world(), now,
        Port.LiveState(true, epoch2, 3, task2.requestGeneration, clarified2.token.revision)))
        as Port.Verdict.Candidate
    assertThat(Gate.bindOwnership(modelCont, cand2, TaskOwnershipContract.production) ==
        Gate.BindVerdict.Rejected(Gate.Rejection.NON_USER_MEANING),
        "model meaning cannot own a cognitive decision")
    val foreignShadow = Bridge.ShadowRef(task2.taskId + 99, task2.requestGeneration, epoch2,
        clarified2.token.revision, Bridge.MeaningOrigin.USER_TURN)
    val foreignCont = Bridge.inspect(Bridge.Input(foreignShadow,
        Bridge.CognitiveRef(7002, 903, 3, epoch2, 9), epoch2, 3, task2.requestGeneration,
        clarified2.token.revision, Bridge.ResultRef(null, null, false), true))
        as Bridge.Verdict.Continuity
    assertThat(Gate.bindOwnership(foreignCont, cand2, TaskOwnershipContract.production) ==
        Gate.BindVerdict.Rejected(Gate.Rejection.ID_MISMATCH),
        "candidate shadow id must match continuity")
    val wrongWorldCont = Bridge.inspect(Bridge.Input(shadow2,
        Bridge.CognitiveRef(7001, 902, 3, epoch2, 99), epoch2, 3, task2.requestGeneration,
        clarified2.token.revision, Bridge.ResultRef(null, null, false), true))
        as Bridge.Verdict.Continuity
    assertThat(Gate.bindOwnership(wrongWorldCont, cand2, TaskOwnershipContract.production) ==
        Gate.BindVerdict.Rejected(Gate.Rejection.WORLD_EPOCH_MISMATCH),
        "candidate world epoch must match continuity")

    val ok = Gate.bindOwnership(cont2, cand2, TaskOwnershipContract.production) as Gate.BindVerdict.Bound
    val fresh = Gate.proposeIfOwned(ok.owned, {
        Gate.LiveState(true, 3, task2.requestGeneration, epoch2, clarified2.token.revision, 9)
    }, world(), now)
    assertThat(fresh is Gate.Verdict.OwnedProposal &&
        Gate.revealIfOwned(fresh as Gate.Verdict.OwnedProposal, {
            Gate.LiveState(true, 3, task2.requestGeneration, epoch2, clarified2.token.revision, 9)
        }) is Gate.RevealVerdict.Revealed,
        "fresh owned path still plans without completion claim")

    println("TASK_OWNED_REASONING_GATE_PASS checks=$checks android=NOT_RUN")
}
