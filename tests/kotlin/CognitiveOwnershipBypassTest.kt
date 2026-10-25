package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

/**
 * Negative tests: IsolatedCognitiveCycle must not reason without a live owner,
 * and cancelled/rebound owners must not reuse sealed proposals.
 * Deterministic single-thread simulations (not race harnesses) unless noted.
 */
fun main() {
    var passes = 0
    fun probe(name: String, block: () -> Unit) {
        IsolatedCognitiveCycle.restart()
        TaskOwnershipContract.restart()
        try {
            block()
            passes++
            println("BYPASS_PASS $name")
        } catch (error: Throwable) {
            throw AssertionError("BYPASS_FAIL $name: ${error.message}", error)
        }
    }

    val now = 10_000L
    val off = GoalReasoningCore.Fact("device.flashlight.enabled", "false")
    val on = GoalReasoningCore.Fact("device.flashlight.enabled", "true")
    val capability = GoalReasoningCore.Capability(
        "device.flashlight.set", setOf(off), setOf(on), setOf("device.flashlight.enabled")
    )
    val binding = CognitiveStepHandoff.Binding(capability, Action.SetFlashlight(true))
    val identity = IsolatedCognitiveCycle.Identity(7000, 901, 3, 12, 5)
    fun world() = GoalReasoningCore.World(
        5, listOf(GoalReasoningCore.Observation(off, now, GoalReasoningCore.Source.DEVICE_ADAPTER))
    )
    fun ledger() = TaskEvidenceLedger.Snapshot(
        901, TaskEvidenceLedger.Route.LOCAL, TaskEvidenceLedger.Status.STATE_CONFIRMED,
        VoiceTaskTrace.Evidence.STATE_CONFIRMED, now, now - 1, 1,
        actionReceipts = TaskEvidenceLedger.ActionReceipts(1, 1, 0)
    )
    fun event(id: Long) = CognitiveAttentionGate.Event(
        eventId = id, generation = 3, observedAtMs = now,
        source = CognitiveAttentionGate.Source.LOCAL_ASR,
        kind = CognitiveAttentionGate.Kind.UTTERANCE,
        confidencePercent = 90, addressed = true,
        meaningHint = CognitiveAttentionGate.MeaningHint.COMMAND
    )
    fun attention() = CognitiveAttentionGate.State(
        3, now, true, CognitiveAttentionGate.Microphone.LISTENING, false, false, true
    )
    fun input(id: Long, active: () -> Boolean = { true }) = IsolatedCognitiveCycle.Input(
        event(id), attention(), identity, now, now,
        GoalReasoningCore.Goal(setOf(on)), world(), listOf(capability), listOf(binding),
        ledger(), null, null, active, { 12 }, { 3 }, { 5 }
    )
    fun issueOwner() = TaskOwnershipContract.issue(
        101, 7000, 901, 3, 11, 12, 2, 5
    )

    probe("reasoning without owner is rejected (closes GoalReasoningCore bypass)") {
        val r = IsolatedCognitiveCycle.run(input(1))
        check(r.stage == IsolatedCognitiveCycle.Stage.REJECTED && r.reason == "OWNERSHIP_REQUIRED") {
            "expected OWNERSHIP_REQUIRED got ${r.stage}/${r.reason}"
        }
        check(!r.reasoningInvoked || r.reasoning == null) { "must not publish a plan without owner" }
        check(IsolatedCognitiveCycle.reasoningInvocations() == 0)
    }

    probe("direct GoalReasoningCore.propose still exists outside the cycle (documented residual)") {
        val p = GoalReasoningCore.propose(
            GoalReasoningCore.Goal(setOf(on)), world(), listOf(capability), now, maxSteps = 4
        )
        check(p is GoalReasoningCore.Proposal.Plan) { "residual direct propose still callable: $p" }
        // The isolated cycle must not be that residual path.
        val r = IsolatedCognitiveCycle.run(input(2))
        check(r.reason == "OWNERSHIP_REQUIRED")
    }

    probe("cancel after owned propose rejects reveal (stale proposal)") {
        val ownedBind = issueOwner()
        val live = {
            TaskOwnedReasoningGate.LiveState(true, 3, 11, 12, 2, 5)
        }
        val proposed = TaskOwnedReasoningGate.proposeIfBoundOwner(
            ownedBind, GoalReasoningCore.Goal(setOf(on)), listOf(capability), live, world(), now
        )
        check(proposed is TaskOwnedReasoningGate.Verdict.OwnedProposal)
        TaskOwnershipContract.cancel(ownedBind)
        val revealed = TaskOwnedReasoningGate.revealIfOwned(
            proposed as TaskOwnedReasoningGate.Verdict.OwnedProposal, live
        )
        check(revealed is TaskOwnedReasoningGate.RevealVerdict.Rejected) { "stale reveal: $revealed" }
    }

    probe("rebind rejects previous owned proposal reveal") {
        val first = issueOwner()
        val live = { TaskOwnedReasoningGate.LiveState(true, 3, 11, 12, 2, 5) }
        val token = TaskOwnedReasoningGate.proposeIfBoundOwner(
            first, GoalReasoningCore.Goal(setOf(on)), listOf(capability), live, world(), now
        ) as TaskOwnedReasoningGate.Verdict.OwnedProposal
        TaskOwnershipContract.issue(101, 7000, 901, 3, 12, 12, 2, 5) // rebind newer requestGeneration
        val revealed = TaskOwnedReasoningGate.revealIfOwned(token, live)
        check(revealed is TaskOwnedReasoningGate.RevealVerdict.Rejected) { "rebind reveal: $revealed" }
    }

    probe("MODEL origin cannot bind as user command") {
        val cog = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 5, 9)
        val model = TaskContinuityBridge.inspect(
            TaskContinuityBridge.Input(
                TaskContinuityBridge.ShadowRef(
                    101, 11, 5, 2, TaskContinuityBridge.MeaningOrigin.MODEL
                ),
                cog, 5, 3, 11, 2, TaskContinuityBridge.ResultRef(null, null, false), true
            )
        ) as TaskContinuityBridge.Verdict.Continuity
        val world = GoalReasoningCore.World(
            9,
            listOf(
                GoalReasoningCore.Observation(
                    GoalReasoningCore.Fact("audio.media.volume.index", "6"), now,
                    GoalReasoningCore.Source.DEVICE_ADAPTER
                ),
                GoalReasoningCore.Observation(
                    GoalReasoningCore.Fact("audio.media.volume.max", "15"), now,
                    GoalReasoningCore.Source.DEVICE_ADAPTER
                )
            )
        )
        // Candidate from USER continuity for capability bytes; bind must still reject MODEL.
        val user = TaskContinuityBridge.inspect(
            TaskContinuityBridge.Input(
                TaskContinuityBridge.ShadowRef(
                    101, 11, 5, 2, TaskContinuityBridge.MeaningOrigin.USER_TURN
                ),
                cog, 5, 3, 11, 2, TaskContinuityBridge.ResultRef(null, null, false), true
            )
        ) as TaskContinuityBridge.Verdict.Continuity
        val cand = CognitiveVolumeMeaningPort.inspect(
            CognitiveVolumeMeaningPort.Input(
                user,
                CognitiveVolumeMeaningPort.MeaningFields(2, emptyList(), emptySet(), emptyList(), emptySet()),
                world, now,
                CognitiveVolumeMeaningPort.LiveState(true, 5, 3, 11, 2)
            )
        ) as CognitiveVolumeMeaningPort.Verdict.Candidate
        val v = TaskOwnedReasoningGate.bindOwnership(model, cand, TaskOwnershipContract.production)
        check(v == TaskOwnedReasoningGate.BindVerdict.Rejected(
            TaskOwnedReasoningGate.Rejection.NON_USER_MEANING
        )) { "MODEL bind: $v" }
    }

    probe("owned cycle path succeeds with dispatch=0") {
        issueOwner()
        val r = IsolatedCognitiveCycle.run(input(9))
        check(r.stage == IsolatedCognitiveCycle.Stage.FEEDBACK && r.reasoningInvoked) {
            "owned cycle ${r.stage}/${r.reason}"
        }
        check(!r.androidDispatched && !r.authorityGranted)
    }

    probe("cancelled task event rejected independent of LRU") {
        issueOwner()
        val owned = TaskOwnershipContract.liveOwner()!!
        TaskOwnershipContract.cancel(owned)
        val r = IsolatedCognitiveCycle.run(input(10))
        check(r.stage == IsolatedCognitiveCycle.Stage.REJECTED && r.reason == "OWNERSHIP_REQUIRED") {
            "cancelled owner ${r.stage}/${r.reason}"
        }
    }

    println("COGNITIVE_OWNERSHIP_BYPASS_PASS probes=$passes")
}
