package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge

fun main() {
    var checks = 0
    fun verify(ok: Boolean, message: String) {
        check(ok) { message }
        checks++
    }
    val shadow = Bridge.ShadowRef(11, 4, 12, 1, Bridge.MeaningOrigin.USER_TURN)
    val cognitive = Bridge.CognitiveRef(7000, 901, 3, 12, 5)
    fun ledger(
        status: TaskEvidenceLedger.Status,
        evidence: VoiceTaskTrace.Evidence,
        route: TaskEvidenceLedger.Route = TaskEvidenceLedger.Route.LOCAL,
        id: Long = 901,
        confirmed: Int = 0,
        unverified: Int = 0
    ) = TaskEvidenceLedger.Snapshot(
        id, route, status, evidence, 10_000, 9_000, 1_000,
        actionReceipts = TaskEvidenceLedger.ActionReceipts(
            total = confirmed + unverified,
            stateConfirmed = confirmed,
            returnedUnverified = unverified
        )
    )
    fun input(
        who: Bridge.ShadowRef = shadow,
        cog: Bridge.CognitiveRef = cognitive,
        epoch: Long = 12,
        session: Long = 3,
        generation: Long = 4,
        meaningRevision: Long = 1,
        result: Bridge.ResultRef = Bridge.ResultRef(null, null, false),
        active: Boolean = true
    ) = Bridge.Input(who, cog, epoch, session, generation, meaningRevision, result, active)
    fun accepted(result: Bridge.Verdict): Bridge.Verdict.Continuity {
        verify(result is Bridge.Verdict.Continuity, "expected continuity, got $result")
        return result as Bridge.Verdict.Continuity
    }

    verify(!Bridge.LIVE_INTEGRATION_ENABLED && Bridge.runtimeEntry() == Bridge.Verdict.Disabled,
        "runtime entry stays disabled")

    val open = accepted(Bridge.inspect(input()))
    verify(!open.authorityGranted && !open.deviceEffectVerified && !open.androidDispatched &&
        !open.taskCompleted && !open.resultConfirmed, "open continuity grants nothing")
    verify(open.shadow == shadow && open.cognitive == cognitive, "ids are copied unchanged")
    verify(open.shadow.requestGeneration != open.cognitive.sessionGeneration &&
        open.shadow.meaningRevision != open.cognitive.worldEpoch, "generations stay separate fields")
    val identity = open.cycleIdentity()
    verify(identity.cognitiveTaskId == 7000L && identity.ledgerTaskId == 901L &&
        identity.sessionGeneration == 3L && identity.cancellationEpoch == 12L &&
        identity.worldEpoch == 5L && identity.cognitiveTaskId != identity.ledgerTaskId,
        "cycle identity keeps CG-06 ids")
    val ref = open.evidenceTaskRef()
    verify(ref.cognitiveTaskId == 7000L && ref.ledgerTaskId == 901L && ref.cancellationEpoch == 12L,
        "evidence ref uses the ledger id")
    val currentHandoff = open.handoffIfCurrent(true, 12, 3, 4, 1)
    verify(currentHandoff != null && currentHandoff.taskId == 7000L &&
        currentHandoff.taskId != open.shadow.taskId &&
        currentHandoff.expectedCancellationEpoch == 12L &&
        currentHandoff.observedCancellationEpoch == 12L &&
        !currentHandoff.authorityGranted && !currentHandoff.deviceEffectVerified,
        "handoff retains identity and still grants no authority")
    verify(open.handoffIfCurrent(true, 13, 3, 4, 1) == null,
        "STOP after inspect revokes the pending handoff")
    verify(open.handoffIfCurrent(true, 12, 4, 4, 1) == null,
        "replaced session after inspect rejects handoff")
    verify(open.handoffIfCurrent(true, 12, 3, 5, 1) == null,
        "replaced request after inspect rejects handoff")
    verify(open.handoffIfCurrent(true, 12, 3, 4, 2) == null,
        "clarification after inspect rejects stale meaning")
    verify(open.handoffIfCurrent(false, 12, 3, 4, 1) == null,
        "inactive task after inspect rejects handoff")
    verify(Bridge.inspect(input()) == open, "inspect has no stored task")

    val cancelled = Bridge.inspect(input(epoch = 13))
    verify(cancelled == Bridge.Verdict.Rejected(Bridge.Rejection.CANCELLED), "current epoch cancels continuity")
    val replaced = Bridge.inspect(input(cog = cognitive.copy(cancellationEpoch = 13)))
    verify(replaced == Bridge.Verdict.Rejected(Bridge.Rejection.EPOCH_MISMATCH),
        "shadow and cognitive epochs must already agree")
    val staleSession = Bridge.inspect(input(session = 4))
    verify(staleSession == Bridge.Verdict.Rejected(Bridge.Rejection.STALE_SESSION), "stale session is dropped")
    val staleRequest = Bridge.inspect(input(generation = 5))
    verify(staleRequest == Bridge.Verdict.Rejected(Bridge.Rejection.STALE_REQUEST), "stale shadow generation is dropped")
    val staleMeaning = Bridge.inspect(input(meaningRevision = 2))
    verify(staleMeaning == Bridge.Verdict.Rejected(Bridge.Rejection.STALE_MEANING),
        "clarification must invalidate the old meaning token even for the same request")
    val revisedMeaning = accepted(Bridge.inspect(input(
        who = shadow.copy(meaningRevision = 2), meaningRevision = 2
    )))
    verify(revisedMeaning.shadow.meaningRevision == 2L, "current clarification revision is accepted")
    val worldEpochAsRevision = Bridge.inspect(input(meaningRevision = cognitive.worldEpoch))
    verify(worldEpochAsRevision == Bridge.Verdict.Rejected(Bridge.Rejection.STALE_MEANING),
        "world epoch must not stand in for the meaning revision")
    val inactive = Bridge.inspect(input(active = false))
    verify(inactive == Bridge.Verdict.Rejected(Bridge.Rejection.INACTIVE), "inactive task passes nothing")

    verify(
        runCatching { cognitive.copy(cognitiveTaskId = 901) }.exceptionOrNull()?.message?.contains("DISTINCT_TASK_IDS") == true,
        "cognitive and ledger ids cannot be aliased at construction"
    )
    val shadowAsLedger = Bridge.inspect(input(who = shadow.copy(taskId = 901)))
    verify(shadowAsLedger == Bridge.Verdict.Rejected(Bridge.Rejection.ID_ALIAS),
        "shadow id cannot be reused as the ledger id")
    val shadowAsCognitive = Bridge.inspect(input(who = shadow.copy(taskId = 7000)))
    verify(shadowAsCognitive == Bridge.Verdict.Rejected(Bridge.Rejection.ID_ALIAS),
        "shadow id cannot be reused as the cognitive id")
    val foreignLedger = Bridge.inspect(input(result = Bridge.ResultRef(
        ledger(TaskEvidenceLedger.Status.RETURNED_UNVERIFIED, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, id = 902, unverified = 1),
        VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, false
    )))
    verify(foreignLedger == Bridge.Verdict.Rejected(Bridge.Rejection.ID_ALIAS), "ledger id must be the cognitive ledger id")

    val unverified = ledger(
        TaskEvidenceLedger.Status.RETURNED_UNVERIFIED,
        VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED,
        unverified = 1
    )
    val passed = accepted(Bridge.inspect(input(result = Bridge.ResultRef(
        unverified, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, false
    ))))
    verify(passed.ledger == unverified && !passed.resultConfirmed && !passed.androidDispatched,
        "unverified result is passed and not confirmed")

    val confirmedShape = ledger(
        TaskEvidenceLedger.Status.STATE_CONFIRMED,
        VoiceTaskTrace.Evidence.STATE_CONFIRMED,
        confirmed = 1
    )
    val carried = accepted(Bridge.inspect(input(result = Bridge.ResultRef(
        confirmedShape, VoiceTaskTrace.Evidence.STATE_CONFIRMED, false
    ))))
    verify(carried.ledger == confirmedShape && !carried.resultConfirmed && !carried.taskCompleted &&
        !carried.deviceEffectVerified, "a coherent snapshot is still not a device confirmation")

    val claimed = Bridge.inspect(input(result = Bridge.ResultRef(
        confirmedShape, VoiceTaskTrace.Evidence.STATE_CONFIRMED, true
    )))
    verify(claimed == Bridge.Verdict.Rejected(Bridge.Rejection.FALSE_CONFIRMATION),
        "a confirmation claim is rejected")
    val mismatched = Bridge.inspect(input(result = Bridge.ResultRef(
        confirmedShape, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, false
    )))
    verify(mismatched == Bridge.Verdict.Rejected(Bridge.Rejection.CONTRADICTED_RESULT),
        "typed evidence that disagrees with the ledger is not confirmation")
    val lyingStatus = Bridge.inspect(input(result = Bridge.ResultRef(
        ledger(TaskEvidenceLedger.Status.STATE_CONFIRMED, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, unverified = 1),
        VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, false
    )))
    verify(lyingStatus == Bridge.Verdict.Rejected(Bridge.Rejection.FALSE_CONFIRMATION),
        "STATE_CONFIRMED status with unverified evidence is rejected")
    val cloud = Bridge.inspect(input(result = Bridge.ResultRef(
        ledger(
            TaskEvidenceLedger.Status.STATE_CONFIRMED, VoiceTaskTrace.Evidence.STATE_CONFIRMED,
            route = TaskEvidenceLedger.Route.CLOUD, confirmed = 1
        ),
        VoiceTaskTrace.Evidence.STATE_CONFIRMED, false
    )))
    verify(cloud == Bridge.Verdict.Rejected(Bridge.Rejection.CLOUD_ROUTE),
        "a confirmed cloud snapshot is not local task evidence")
    val cloudUnverified = Bridge.inspect(input(result = Bridge.ResultRef(
        ledger(TaskEvidenceLedger.Status.RETURNED_UNVERIFIED,
            VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED,
            route = TaskEvidenceLedger.Route.CLOUD, unverified = 1),
        VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, false
    )))
    verify(cloudUnverified == Bridge.Verdict.Rejected(Bridge.Rejection.CLOUD_ROUTE),
        "a cloud unverified response must not enter local continuity")
    val cloudRunning = Bridge.inspect(input(result = Bridge.ResultRef(
        ledger(TaskEvidenceLedger.Status.RUNNING, VoiceTaskTrace.Evidence.NONE,
            route = TaskEvidenceLedger.Route.CLOUD),
        VoiceTaskTrace.Evidence.NONE, false
    )))
    verify(cloudRunning == Bridge.Verdict.Rejected(Bridge.Rejection.CLOUD_ROUTE),
        "even a running cloud snapshot remains out of local continuity")
    val model = Bridge.inspect(input(
        who = shadow.copy(meaningOrigin = Bridge.MeaningOrigin.MODEL),
        result = Bridge.ResultRef(confirmedShape, VoiceTaskTrace.Evidence.STATE_CONFIRMED, false)
    ))
    verify(model == Bridge.Verdict.Rejected(Bridge.Rejection.FALSE_CONFIRMATION),
        "model origin cannot confirm a result")
    val cell = Bridge.inspect(input(
        who = shadow.copy(meaningOrigin = Bridge.MeaningOrigin.CELL),
        result = Bridge.ResultRef(confirmedShape, VoiceTaskTrace.Evidence.STATE_CONFIRMED, false)
    ))
    verify(cell == Bridge.Verdict.Rejected(Bridge.Rejection.FALSE_CONFIRMATION),
        "CELL origin cannot confirm a result")
    val modelUnverified = accepted(Bridge.inspect(input(
        who = shadow.copy(meaningOrigin = Bridge.MeaningOrigin.MODEL),
        result = Bridge.ResultRef(unverified, VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, false)
    )))
    verify(modelUnverified.meaningOrigin == Bridge.MeaningOrigin.MODEL && !modelUnverified.resultConfirmed,
        "model provenance is preserved on an unconfirmed result")

    println("TASK_CONTINUITY_BRIDGE_PASS checks=$checks android=NOT_RUN")
}
