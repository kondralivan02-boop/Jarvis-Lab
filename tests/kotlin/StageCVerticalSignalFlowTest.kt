package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveAttentionGate as Attention
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff as Handoff
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveEvidenceReview as Review

/**
 * Stage-C acceptance fixture. One *manually connected* multi-area read-only
 * signal path on real Kotlin contracts. No model, Android execution, or second
 * runtime is activated; fake observations must NEVER count as device proof.
 */
fun main() {
    var checks = 0
    fun verify(condition: Boolean, why: String) { check(condition) { why }; checks++ }
    val now = 10_000L
    val epoch = AgentCommandCancellation.snapshot()
    val task = TaskContext.begin(epoch)
    val meaning = requireNotNull(TaskContext.beginMeaning(
        task, TaskContext.Meaning(), TaskContext.Turn("structured-user-turn", TaskContext.Origin.USER_TURN), epoch
    ))
    val cognitive = Bridge.CognitiveRef(7000, 901, 3, epoch, 19)
    val shadow = Bridge.ShadowRef(task.taskId, task.requestGeneration, epoch,
        meaning.token.revision, Bridge.MeaningOrigin.USER_TURN)

    // Source 1: attention is a bounded addressable event, not an Android command.
    val attentionEvent = Attention.Event(eventId = 100, generation = 3, observedAtMs = now,
        source = Attention.Source.LOCAL_ASR, kind = Attention.Kind.UTTERANCE,
        confidencePercent = 98, addressed = true, payloadBytes = 32,
        meaningHint = Attention.MeaningHint.COMMAND)
    val attentionState = Attention.State(3, now, true, Attention.Microphone.LISTENING,
        hasActiveTurn = true, awaitingClarification = false, deliberationBudgetAvailable = true)
    val attention = Attention.inspect(attentionEvent, attentionState)
    verify(attention.attention == Attention.Attention.DELIBERATE &&
        attention.proposedBehavior == Attention.Behavior.WAIT && !attention.authorityGranted,
        "attention selects reasoning but grants no Android authority")
    verify(Attention.inspect(attentionEvent.copy(source = Attention.Source.MEMORY), attentionState).attention ==
        Attention.Attention.IGNORE, "CELL origin cannot substitute for user's command")

    // Source 2: continuity carries independent shadow, cognitive, and ledger IDs.
    fun inspect(who: Bridge.ShadowRef = shadow, cog: Bridge.CognitiveRef = cognitive,
        result: Bridge.ResultRef = Bridge.ResultRef(null, null, false),
        currentEpoch: Long = AgentCommandCancellation.snapshot(),
        active: Boolean = TaskContext.isFresh(task)) = Bridge.inspect(Bridge.Input(
        who, cog, currentEpoch, cog.sessionGeneration,
        TaskContext.current()?.requestGeneration ?: -1, who.meaningRevision, result, active
    ))
    val open = inspect() as? Bridge.Verdict.Continuity
        ?: error("real task did not open the read-only cognitive link")
    verify(open.shadow.taskId == task.taskId && open.cognitive.cognitiveTaskId == 7000L &&
        open.cognitive.ledgerTaskId == 901L && open.shadow.taskId !in setOf(7000L, 901L),
        "task/CG-06/ledger identities are not collapsed")
    verify(open.handoffIfCurrent(true, epoch, 3, task.requestGeneration, meaning.token.revision) != null,
        "current context may pass metadata, not action authority")

    // Source 3: manually authored symbolic goal and two-step capability graph.
    // No general semantic mapper exists: this fixture must not claim to have
    // inferred goals, prohibitions or preconditions from natural language.
    val home = Core.Fact("ui.screen", "home")
    val settings = Core.Fact("ui.screen", "internet_settings")
    val normal = Core.Fact("audio.media.volume.percent", "70")
    val quiet = Core.Fact("audio.media.volume.percent", "30")
    val goal = Core.Goal(setOf(settings, quiet))
    val navigate = Core.Capability("ui.open_settings", setOf(home), setOf(settings), setOf("ui.screen"))
    val quietMode = Core.Capability("audio.media.set_volume", setOf(settings), setOf(quiet), setOf("audio.media.volume.percent"))
    val registry = listOf(navigate, quietMode)
    val bindings = listOf(
        Handoff.Binding(navigate, Action.InternetSettings),
        Handoff.Binding(quietMode, Action.SetVolume(30))
    )
    fun world(worldEpoch: Long, vararg facts: Core.Fact, source: Core.Source = Core.Source.DEVICE_ADAPTER) =
        Core.World(worldEpoch, facts.map { Core.Observation(it, now, source) })
    val initialWorld = world(19, home, normal)
    val proposal = Core.propose(goal, initialWorld, registry, now) as? Core.Proposal.Plan
        ?: error("symbolic core did not plan the declared two-step goal")
    verify(proposal.steps.map { it.capabilityId } == listOf("ui.open_settings", "audio.media.set_volume"),
        "reasoning proposes two dependent steps, not an Android call")
    val firstStep = Handoff.inspectReadOnly(Handoff.Inspection(7000, epoch, epoch,
        goal, initialWorld, initialWorld, bindings, now)) as? Handoff.Verdict.RequiresNativeGate
        ?: error("first proposed step was not handed off for native review")
    verify(firstStep.capabilityId == navigate.id && firstStep.action == Action.InternetSettings &&
        !firstStep.nativeConfirmationSatisfied && !firstStep.authorityGranted &&
        !firstStep.deviceEffectVerified, "only first step is proposed without dispatch")

    // Source 4: fake executor returns a diagnostic ledger and a separately
    // constructed synthetic world. Neither is a real Android attestation.
    fun receipt(id: Long = 901, evidence: VoiceTaskTrace.Evidence = VoiceTaskTrace.Evidence.STATE_CONFIRMED,
                confirmed: Int = 1, updatedAt: Long = now, route: Ledger.Route = Ledger.Route.LOCAL) =
        Ledger.Snapshot(id, route, Ledger.Status.STATE_CONFIRMED, evidence, updatedAt,
            updatedAt - 10, 10, actionReceipts = Ledger.ActionReceipts(
                total = confirmed, stateConfirmed = confirmed))
    val firstReceipt = receipt()
    val firstFeedbackWorld = world(20, settings, normal)
    val cognitive20 = cognitive.copy(worldEpoch = 20)
    val continued = inspect(cog = cognitive20,
        result = Bridge.ResultRef(firstReceipt, VoiceTaskTrace.Evidence.STATE_CONFIRMED, false))
        as? Bridge.Verdict.Continuity ?: error("first fake receipt was not passed to review")
    verify(!continued.resultConfirmed && !continued.deviceEffectVerified &&
        !continued.taskCompleted && !continued.androidDispatched,
        "coherent synthetic ledger never verifies the device")
    val reviewOne = Review.inspect(Review.Input(continued.evidenceTaskRef(), epoch, now,
        continued.ledger, firstFeedbackWorld, cognitive20.worldEpoch, goal, registry)) { TaskContext.isFresh(task) }
    verify(reviewOne.kind == Review.Kind.NEXT_PLAN_CANDIDATE &&
        (reviewOne.proposal as? Core.Proposal.Plan)?.steps?.singleOrNull()?.capabilityId == quietMode.id,
        "evidence review feeds the remaining symbolic step back to reasoning")
    verify(!reviewOne.taskCompleted && !reviewOne.deviceEffectVerified && !reviewOne.authorityGranted,
        "review remains advisory, not proof")
    val secondStep = Handoff.inspectReadOnly(Handoff.Inspection(7000, epoch, epoch,
        goal, firstFeedbackWorld, firstFeedbackWorld, bindings, now))
        as? Handoff.Verdict.RequiresNativeGate ?: error("remaining step not handed off")
    verify(secondStep.capabilityId == quietMode.id && secondStep.action == Action.SetVolume(30) &&
        !secondStep.authorityGranted, "second step remains a typed candidate only")

    // A second independent *fake* observation closes the symbolic goal, but
    // must not imply a real phone state change or a completed user task.
    val finalWorld = world(21, settings, quiet)
    val cognitive21 = cognitive.copy(worldEpoch = 21)
    val lastReceipt = receipt(confirmed = 2)
    val last = inspect(cog = cognitive21,
        result = Bridge.ResultRef(lastReceipt, VoiceTaskTrace.Evidence.STATE_CONFIRMED, false))
        as? Bridge.Verdict.Continuity ?: error("final fake evidence rejected unexpectedly")
    val finalReview = Review.inspect(Review.Input(last.evidenceTaskRef(), epoch, now,
        last.ledger, finalWorld, cognitive21.worldEpoch, goal, registry)) { TaskContext.isFresh(task) }
    verify(finalReview.kind == Review.Kind.GOAL_OBSERVED_CANDIDATE &&
        finalReview.proposal is Core.Proposal.AlreadyObserved,
        "fresh synthetic observation makes a goal-observed *candidate*")
    verify(!last.resultConfirmed && !last.taskCompleted && !finalReview.deviceEffectVerified &&
        !finalReview.taskCompleted, "goal candidate is not verified device completion")

    // Negative signal routes must not become a new 'neural' source of authority.
    verify(inspect(cog = cognitive21, result = Bridge.ResultRef(receipt(id = 902),
        VoiceTaskTrace.Evidence.STATE_CONFIRMED, false)) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.ID_ALIAS), "foreign ledger cannot cross this synapse")
    verify(inspect(cog = cognitive21, result = Bridge.ResultRef(receipt(route = Ledger.Route.CLOUD),
        VoiceTaskTrace.Evidence.STATE_CONFIRMED, false)) ==
        Bridge.Verdict.Rejected(Bridge.Rejection.CLOUD_ROUTE), "cloud-origin ledger is not native evidence")
    val oldLedger = receipt(updatedAt = now - 5_001)
    val oldReview = Review.inspect(Review.Input(continued.evidenceTaskRef(), epoch, now,
        oldLedger, firstFeedbackWorld, 20, goal, registry)) { TaskContext.isFresh(task) }
    verify(oldReview.kind == Review.Kind.REJECTED && oldReview.reason == Review.Reason.EXPIRED_LEDGER,
        "expired feedback cannot drive replanning")
    val modelWorld = world(20, settings, normal, source = Core.Source.MEMORY_OR_MODEL)
    val modelReview = Review.inspect(Review.Input(continued.evidenceTaskRef(), epoch, now,
        firstReceipt, modelWorld, 20, goal, registry)) { TaskContext.isFresh(task) }
    verify(modelReview.kind == Review.Kind.NEEDS_OBSERVATION &&
        modelReview.reason == Review.Reason.EXPIRED_OR_UNTRUSTED_WORLD,
        "model/CELL facts cannot replace observed world")
    val prohibited = Core.Goal(setOf(quiet), forbiddenMutationKeys = setOf("audio.media.volume.percent"))
    verify(Core.propose(prohibited, firstFeedbackWorld, registry, now) ==
        Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "forbidden mutation blocks predicted effect")
    verify(Handoff.inspectReadOnly(Handoff.Inspection(7000, epoch, epoch + 1,
        goal, firstFeedbackWorld, firstFeedbackWorld, bindings, now)) ==
        Handoff.Verdict.Rejected(Handoff.Rejection.CANCELLED_OR_REPLACED),
        "stale epoch is not an action candidate")

    AgentCommandCancellation.cancel()
    verify(!AgentCommandCancellation.isActive(epoch) &&
        open.handoffIfCurrent(true, AgentCommandCancellation.snapshot(), 3,
            task.requestGeneration, meaning.token.revision) == null,
        "STOP blocks the pending link")
    verify(inspect(cog = cognitive21) == Bridge.Verdict.Rejected(Bridge.Rejection.CANCELLED),
        "old task identity cannot be used after STOP")
    TaskContext.invalidateAll()
    verify(!Bridge.LIVE_INTEGRATION_ENABLED && Bridge.runtimeEntry() == Bridge.Verdict.Disabled &&
        Handoff.runtimeEntry() == Handoff.Verdict.Disabled,
        "no new runtime route or Android dispatcher is enabled")

    println("STAGE_C_VERTICAL_SIGNAL_FLOW_PASS checks=$checks android=NOT_RUN model_weights=NOT_RUN")
}
