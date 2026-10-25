package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveAttentionGate as Attention
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveEvidenceReview as Review
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff as Handoff
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.IsolatedCognitiveCycle as Cycle

fun main() {
    var scenarios = 0
    fun verify(ok: Boolean, message: String) { check(ok) { message } }

    val now = 10_000L
    val off = Core.Fact("device.flashlight.enabled", "false")
    val on = Core.Fact("device.flashlight.enabled", "true")
    val capability = Core.Capability(
        "device.flashlight.set", setOf(off), setOf(on), setOf("device.flashlight.enabled")
    )
    val binding = Handoff.Binding(capability, Action.SetFlashlight(true))
    val identity = Cycle.Identity(7000, 901, 3, 12, 5)
    fun bindOwner(
        who: Cycle.Identity = identity,
        requestGeneration: Long = 11,
        meaningRevision: Long = 2,
        shadowTaskId: Long = 101
    ) {
        TaskOwnershipContract.issue(
            shadowTaskId = shadowTaskId,
            cognitiveTaskId = who.cognitiveTaskId,
            ledgerTaskId = who.ledgerTaskId,
            sessionGeneration = who.sessionGeneration,
            requestGeneration = requestGeneration,
            cancellationEpoch = who.cancellationEpoch,
            meaningRevision = meaningRevision,
            worldEpoch = who.worldEpoch
        )
    }
    fun scenario(name: String, block: () -> Unit) {
        Cycle.restart()
        TaskOwnershipContract.restart()
        bindOwner()
        try {
            block()
        } catch (error: Throwable) {
            throw AssertionError("FAIL $name: ${error.message}", error)
        }
        scenarios++
    }
    fun world(fact: Core.Fact = off, time: Long = now, epoch: Long = 5L) =
        Core.World(epoch, listOf(Core.Observation(fact, time, Core.Source.DEVICE_ADAPTER)))
    fun ledger(
        status: TaskEvidenceLedger.Status = TaskEvidenceLedger.Status.STATE_CONFIRMED,
        evidence: VoiceTaskTrace.Evidence = VoiceTaskTrace.Evidence.STATE_CONFIRMED,
        confirmed: Int = 1,
        unverified: Int = 0,
        updated: Long = now
    ) = TaskEvidenceLedger.Snapshot(
        901, TaskEvidenceLedger.Route.LOCAL, status, evidence, updated, updated - 1, 1,
        actionReceipts = TaskEvidenceLedger.ActionReceipts(
            total = confirmed + unverified, stateConfirmed = confirmed, returnedUnverified = unverified
        )
    )
    fun event(
        id: Long,
        kind: Attention.Kind = Attention.Kind.UTTERANCE,
        source: Attention.Source = Attention.Source.LOCAL_ASR,
        meaning: Attention.MeaningHint = Attention.MeaningHint.COMMAND,
        generation: Long = 3
    ) = Attention.Event(
        eventId = id, generation = generation, observedAtMs = now, source = source,
        kind = kind, confidencePercent = 90, addressed = true, meaningHint = meaning
    )
    fun attention(budget: Boolean = true, generation: Long = 3) = Attention.State(
        generation, now, agentEnabled = true, microphone = Attention.Microphone.LISTENING,
        hasActiveTurn = false, awaitingClarification = false, deliberationBudgetAvailable = budget
    )
    fun input(
        id: Long,
        kind: Attention.Kind = Attention.Kind.UTTERANCE,
        source: Attention.Source = Attention.Source.LOCAL_ASR,
        meaning: Attention.MeaningHint = Attention.MeaningHint.COMMAND,
        budget: Boolean = true,
        startedAtMs: Long = now,
        goal: Core.Goal? = Core.Goal(setOf(on)),
        observed: Core.World? = world(),
        capabilities: List<Core.Capability> = listOf(capability),
        bindings: List<Handoff.Binding> = listOf(binding),
        snapshot: TaskEvidenceLedger.Snapshot? = ledger(),
        typedAction: Action? = null,
        typedResult: Result<String>? = null,
        active: () -> Boolean = { true },
        epoch: () -> Long = { 12 },
        generation: () -> Long = { 3 },
        worldEpoch: () -> Long = { 5 },
        eventGeneration: Long = 3,
        attentionGeneration: Long = 3,
        who: Cycle.Identity = identity
    ) = Cycle.Input(
        event(id, kind, source, meaning, eventGeneration), attention(budget, attentionGeneration), who,
        now, startedAtMs, goal, observed, capabilities, bindings, snapshot, typedAction, typedResult,
        active, epoch, generation, worldEpoch
    )
    fun closed(result: Cycle.Feedback) {
        verify(!result.authorityGranted && !result.deviceEffectVerified && !result.androidDispatched &&
            !result.taskCompleted && !result.claimedAndroidCancellation && result.retries == 0,
            "closed flags ${result.stage}")
        verify(result.cognitiveTaskId != result.ledgerTaskId, "task ids stay distinct")
        verify(!Handoff.LIVE_INTEGRATION_ENABLED && Handoff.runtimeEntry() == Handoff.Verdict.Disabled,
            "live integration stays off")
    }

    scenario("full successful cycle") {
        val planned = Cycle.run(input(1))
        closed(planned)
        verify(planned.stage == Cycle.Stage.FEEDBACK && planned.reasoningInvoked, "plan reached feedback")
        verify(planned.attention == Attention.Attention.DELIBERATE, "deliberate")
        val plan = planned.reasoning
        verify(plan is Core.Proposal.Plan && plan.steps.size <= Cycle.MAX_STEPS, "bounded plan")
        verify(planned.handoff is Handoff.Verdict.RequiresNativeGate, "proposal stays behind native gate")
        verify(planned.review?.kind == Review.Kind.NEXT_PLAN_CANDIDATE, "review suggests a next step")
        verify(planned.suggestedCapabilityId == capability.id && !planned.goalSeenInCallerWorld, "suggestion is not execution")
        verify(planned.review?.taskCompleted == false, "review completion bit stays false")
        val seen = Cycle.run(input(2, observed = world(on)))
        closed(seen)
        verify(seen.review?.kind == Review.Kind.GOAL_OBSERVED_CANDIDATE && seen.goalSeenInCallerWorld &&
            seen.suggestedCapabilityId == null && !seen.taskCompleted, "observed candidate is not Android success")
        verify(Cycle.reasoningInvocations() == 2, "no automatic retry")
    }
    scenario("IGNORE does not reason") {
        val ignored = Cycle.run(input(3, kind = Attention.Kind.AMBIENT_SPEECH))
        closed(ignored)
        verify(ignored.stage == Cycle.Stage.IGNORED && !ignored.reasoningInvoked && ignored.handoff == null &&
            Cycle.reasoningInvocations() == 0, "ignore stops before reasoning")
    }
    scenario("OBSERVE does not dispatch") {
        val observed = Cycle.run(input(4, kind = Attention.Kind.DEVICE_OBSERVATION, source = Attention.Source.ANDROID_SENSOR))
        closed(observed)
        verify(observed.stage == Cycle.Stage.OBSERVED && !observed.reasoningInvoked && observed.handoff == null,
            "observation is not a dispatch")
    }
    scenario("uncertain intent asks instead of planning") {
        val unclear = Cycle.run(input(5, meaning = Attention.MeaningHint.INCOMPLETE))
        closed(unclear)
        verify(unclear.stage == Cycle.Stage.CLARIFICATION && unclear.behavior == Attention.Behavior.ASK_CLARIFICATION &&
            !unclear.reasoningInvoked, "uncertain intent does not plan")
    }
    scenario("cancel during reasoning") {
        var calls = 0
        val cancelled = Cycle.run(input(6, active = { ++calls < 2 }))
        closed(cancelled)
        verify(cancelled.stage == Cycle.Stage.CANCELLED_DURING_REASONING && cancelled.reasoningInvoked &&
            cancelled.handoff == null && cancelled.review == null, "reasoning cancel publishes no step")
    }
    scenario("cancel before feedback") {
        var calls = 0
        val cancelled = Cycle.run(input(7, active = { ++calls < 3 }))
        closed(cancelled)
        verify(cancelled.stage == Cycle.Stage.CANCELLED_BEFORE_FEEDBACK && cancelled.review == null &&
            cancelled.suggestedCapabilityId == null, "feedback is not emitted after cancel")
    }
    scenario("stale generation is dropped") {
        val stale = Cycle.run(input(8, generation = { 4 }))
        closed(stale)
        verify(stale.stage == Cycle.Stage.REJECTED && stale.reason == "STALE_GENERATION" &&
            !stale.reasoningInvoked, "old generation does not reason")
    }
    scenario("mismatched cancellation epoch") {
        val stale = Cycle.run(input(9, epoch = { 13 }))
        closed(stale)
        verify(stale.stage == Cycle.Stage.REJECTED && stale.reason == "STALE_EPOCH" &&
            !stale.reasoningInvoked, "foreign epoch does not propose")
    }
    scenario("changed world epoch") {
        val changed = Cycle.run(input(10, worldEpoch = { 6 }))
        closed(changed)
        verify(changed.handoff == Handoff.Verdict.Rejected(Handoff.Rejection.WORLD_CHANGED) &&
            changed.suggestedCapabilityId == null, "new world epoch drops the old proposal")
    }
    scenario("stale and contradictory observations") {
        val stale = Cycle.run(input(11, observed = world(time = now - 5_001)))
        closed(stale)
        verify(stale.handoff == Handoff.Verdict.Rejected(Handoff.Rejection.STALE_OR_UNTRUSTED_OBSERVATION) &&
            stale.suggestedCapabilityId == null, "stale observation is not a plan")
        val clash = Cycle.run(input(12, observed = Core.World(5, listOf(
            Core.Observation(off, now, Core.Source.DEVICE_ADAPTER),
            Core.Observation(on, now, Core.Source.DEVICE_ADAPTER)
        ))))
        closed(clash)
        verify(clash.handoff == Handoff.Verdict.Rejected(Handoff.Rejection.CONTRADICTORY_WORLD) &&
            clash.suggestedCapabilityId == null, "contradiction is not a plan")
    }
    scenario("unconfirmed action stays unconfirmed") {
        val returned = Cycle.run(input(
            13,
            snapshot = ledger(
                status = TaskEvidenceLedger.Status.RETURNED_UNVERIFIED,
                evidence = VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED,
                confirmed = 0, unverified = 1
            ),
            typedAction = Action.SetFlashlight(true),
            typedResult = Result.success("sent")
        ))
        closed(returned)
        verify(returned.singleActionEvidence == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED, "dispatch text is unverified")
        verify(returned.review?.kind == Review.Kind.NEEDS_OBSERVATION && returned.suggestedCapabilityId == null,
            "unconfirmed action is not upgraded")
        verify(Cycle.reasoningInvocations() == 1, "positive text does not retry")
    }
    scenario("partial task is not complete") {
        val partial = Cycle.run(input(14, observed = world(on), snapshot = ledger(confirmed = 1, unverified = 1)))
        closed(partial)
        val partialReview = partial.review
        verify(partialReview != null && partialReview.kind == Review.Kind.NEEDS_OBSERVATION &&
            !partial.taskCompleted && !partialReview.taskCompleted, "one confirmed receipt does not finish the task")
    }
    scenario("duplicate event does not run again") {
        val first = Cycle.run(input(15))
        val second = Cycle.run(input(15))
        closed(first)
        closed(second)
        verify(second.stage == Cycle.Stage.DUPLICATE && Cycle.reasoningInvocations() == 1 &&
            Cycle.stored().size == 1, "duplicate does not re-execute")
    }
    scenario("same event ID is valid for a new cognitive task") {
        val first = Cycle.run(input(41))
        val nextIdentity = identity.copy(cognitiveTaskId = 7001)
        bindOwner(who = nextIdentity, shadowTaskId = 102)
        val next = Cycle.run(input(41, who = nextIdentity))
        val duplicate = Cycle.run(input(41, who = nextIdentity))
        closed(first); closed(next); closed(duplicate)
        verify(first.stage == Cycle.Stage.FEEDBACK && next.stage == Cycle.Stage.FEEDBACK,
            "a new cognitive task may reuse an event ID")
        verify(duplicate.stage == Cycle.Stage.DUPLICATE && Cycle.reasoningInvocations() == 2,
            "replay of the new task must still be blocked")
    }
    scenario("a new cancellation epoch has its own event history") {
        val first = Cycle.run(input(42))
        val nextIdentity = identity.copy(cancellationEpoch = 13)
        bindOwner(who = nextIdentity, shadowTaskId = 103)
        val next = Cycle.run(input(42, who = nextIdentity, epoch = { 13 }))
        closed(first); closed(next)
        verify(first.stage == Cycle.Stage.FEEDBACK && next.stage == Cycle.Stage.FEEDBACK &&
            Cycle.reasoningInvocations() == 2, "new epoch must not inherit duplicate IDs")
    }
    scenario("event budget is bounded per task, not per process") {
        repeat(Cycle.MAX_SEEN_EVENTS) { i ->
            val result = Cycle.run(input(100L + i, kind = Attention.Kind.AMBIENT_SPEECH))
            verify(result.stage == Cycle.Stage.IGNORED, "within-task capacity")
        }
        val full = Cycle.run(input(999, kind = Attention.Kind.AMBIENT_SPEECH))
        verify(full.stage == Cycle.Stage.BUDGET && !full.reasoningInvoked,
            "one task cannot exceed its bounded event history")
        val next = Cycle.run(input(100, kind = Attention.Kind.AMBIENT_SPEECH,
            who = identity.copy(cognitiveTaskId = 7002)))
        closed(next)
        verify(next.stage == Cycle.Stage.IGNORED, "next task must have a fresh event budget")
        verify(Cycle.stored().size <= Cycle.MAX_STORED_RESULTS, "stored feedback stays bounded")
    }
    scenario("stale callbacks do not poison event history") {
        val stale = Cycle.run(input(43, generation = { 4 }))
        val fresh = Cycle.run(input(43))
        closed(stale); closed(fresh)
        verify(stale.stage == Cycle.Stage.REJECTED &&
            fresh.stage == Cycle.Stage.FEEDBACK &&
            Cycle.reasoningInvocations() == 1, "stale ID cannot block a current event")
    }
        scenario("no compute budget") {
        val starved = Cycle.run(input(16, budget = false))
        closed(starved)
        verify(starved.stage == Cycle.Stage.OBSERVED && starved.reason == "RESOURCE_BUDGET" &&
            !starved.reasoningInvoked, "no budget skips reasoning")
        val slow = Cycle.run(input(17, startedAtMs = now - 5_001))
        closed(slow)
        verify(slow.stage == Cycle.Stage.BUDGET && !slow.reasoningInvoked, "processing window is bounded")
    }
    scenario("no valid plan") {
        val missing = Core.Capability("ui.noop", setOf(Core.Fact("ui.screen", "home")),
            setOf(Core.Fact("ui.screen", "details")), setOf("ui.screen"))
        val blocked = Cycle.run(input(18, capabilities = listOf(missing), bindings = listOf(Handoff.Binding(missing, Action.Home))))
        closed(blocked)
        verify(blocked.handoff == Handoff.Verdict.Rejected(Handoff.Rejection.NO_SAFE_PLAN) &&
            blocked.review?.kind == Review.Kind.NO_SAFE_PLAN && blocked.suggestedCapabilityId == null,
            "impossible goal does not invent an action")
    }
    scenario("process restart restores no authority") {
        val before = Cycle.run(input(19))
        verify(before.stage == Cycle.Stage.FEEDBACK && Cycle.stored().size == 1, "result exists only in memory")
        Cycle.endProcess()
        val dead = Cycle.run(input(20))
        verify(dead.stage == Cycle.Stage.INACTIVE && Cycle.stored().isEmpty() && !dead.authorityGranted,
            "dead process keeps nothing")
        Cycle.restart()
        verify(Cycle.stored().isEmpty() && Cycle.reasoningInvocations() == 0, "restart is empty")
        val after = Cycle.run(input(19))
        closed(after)
        verify(after.stage == Cycle.Stage.FEEDBACK && !after.authorityGranted && !after.deviceEffectVerified,
            "new process still has no permit")
    }
    scenario("STOP does not claim an Android cancel") {
        val stopped = Cycle.run(input(21, kind = Attention.Kind.STOP, source = Attention.Source.USER_CONTROL))
        closed(stopped)
        verify(stopped.stage == Cycle.Stage.STOP_ADVISORY && !stopped.reasoningInvoked && stopped.handoff == null,
            "STOP advisory does not cancel a sent operation")
    }

    var probeFailures = 0
    fun probe(name: String, block: () -> Unit) {
        Cycle.restart()
        TaskOwnershipContract.restart()
        bindOwner()
        try {
            block()
            scenarios++
            println("PROBE_PASS $name")
        } catch (error: Throwable) {
            probeFailures++
            println("PROBE_FAIL $name: ${error.message}")
        }
    }
    val taskB = identity.copy(cognitiveTaskId = 7001)
    val generation4 = identity.copy(sessionGeneration = 4)
    val epoch13 = identity.copy(cancellationEpoch = 13)

    probe("task A then task B then replay of task A is duplicate") {
        val first = Cycle.run(input(50))
        bindOwner(who = taskB, shadowTaskId = 201)
        val other = Cycle.run(input(51, who = taskB))
        bindOwner(who = identity, shadowTaskId = 101)
        val replay = Cycle.run(input(50))
        closed(first); closed(other); closed(replay)
        verify(first.stage == Cycle.Stage.FEEDBACK && other.stage == Cycle.Stage.FEEDBACK,
            "both tasks reason once")
        verify(replay.stage == Cycle.Stage.DUPLICATE,
            "replay of task A expected DUPLICATE actual ${replay.stage}")
        verify(Cycle.reasoningInvocations() == 2,
            "replay must not reason again, invocations=${Cycle.reasoningInvocations()}")
    }
    probe("return to the previous session generation keeps its replay") {
        val first = Cycle.run(input(52))
        bindOwner(who = generation4, shadowTaskId = 202)
        val other = Cycle.run(input(
            53, who = generation4, generation = { 4 },
            eventGeneration = 4, attentionGeneration = 4
        ))
        bindOwner(who = identity, shadowTaskId = 101)
        val replay = Cycle.run(input(52))
        closed(first); closed(other); closed(replay)
        verify(first.stage == Cycle.Stage.FEEDBACK && other.stage == Cycle.Stage.FEEDBACK,
            "a new generation may reason")
        verify(replay.stage == Cycle.Stage.DUPLICATE,
            "generation switch-back expected DUPLICATE actual ${replay.stage}")
        verify(Cycle.reasoningInvocations() == 2,
            "generation replay invocations=${Cycle.reasoningInvocations()}")
    }
    probe("return to the previous cancellation epoch keeps its replay") {
        val first = Cycle.run(input(54))
        bindOwner(who = epoch13, shadowTaskId = 203)
        val other = Cycle.run(input(55, who = epoch13, epoch = { 13 }))
        bindOwner(who = identity, shadowTaskId = 101)
        val replay = Cycle.run(input(54))
        closed(first); closed(other); closed(replay)
        verify(first.stage == Cycle.Stage.FEEDBACK && other.stage == Cycle.Stage.FEEDBACK,
            "a new epoch may reason")
        verify(replay.stage == Cycle.Stage.DUPLICATE,
            "epoch switch-back expected DUPLICATE actual ${replay.stage}")
        verify(Cycle.reasoningInvocations() == 2,
            "epoch replay invocations=${Cycle.reasoningInvocations()}")
    }
    probe("same-scope STOP replay is duplicate") {
        val stop = Cycle.run(input(56, kind = Attention.Kind.STOP, source = Attention.Source.USER_CONTROL))
        val replay = Cycle.run(input(56, kind = Attention.Kind.STOP, source = Attention.Source.USER_CONTROL))
        closed(stop); closed(replay)
        verify(stop.stage == Cycle.Stage.STOP_ADVISORY && replay.stage == Cycle.Stage.DUPLICATE,
            "same-scope STOP replay expected DUPLICATE actual ${replay.stage}")
    }
    probe("STOP replay after another task is duplicate") {
        val stop = Cycle.run(input(57, kind = Attention.Kind.STOP, source = Attention.Source.USER_CONTROL))
        val other = Cycle.run(input(58, who = taskB, kind = Attention.Kind.AMBIENT_SPEECH))
        val replay = Cycle.run(input(57, kind = Attention.Kind.STOP, source = Attention.Source.USER_CONTROL))
        closed(stop); closed(other); closed(replay)
        verify(stop.stage == Cycle.Stage.STOP_ADVISORY && other.stage == Cycle.Stage.IGNORED,
            "STOP then other task")
        verify(replay.stage == Cycle.Stage.DUPLICATE,
            "STOP switch-back expected DUPLICATE actual ${replay.stage}")
    }
    probe("process restart discards replay history") {
        val before = Cycle.run(input(59))
        bindOwner(who = taskB, shadowTaskId = 204)
        Cycle.run(input(60, who = taskB))
        verify(before.stage == Cycle.Stage.FEEDBACK, "restart setup")
        Cycle.endProcess()
        val dead = Cycle.run(input(59))
        verify(dead.stage == Cycle.Stage.INACTIVE && Cycle.stored().isEmpty(), "dead process")
        Cycle.restart()
        TaskOwnershipContract.restart()
        bindOwner()
        val after = Cycle.run(input(59))
        closed(after)
        verify(after.stage == Cycle.Stage.FEEDBACK && Cycle.reasoningInvocations() == 1,
            "fresh process may accept the event again, stage=${after.stage} invocations=${Cycle.reasoningInvocations()}")
    }
    probe("stored feedback stays capped across task switches") {
        repeat(20) { i ->
            val who = if (i % 2 == 0) identity else taskB
            bindOwner(who = who, shadowTaskId = 300L + i)
            Cycle.run(input(5000L + i, who = who))
        }
        verify(Cycle.stored().size == Cycle.MAX_STORED_RESULTS,
            "stored ${Cycle.stored().size}")
    }
    // NEGATIVE / BOUNDARY: LRU eviction drops replay history for eldest scopes.
    // This documents the real guarantee — do NOT auto-fix production to restore
    // process-lifetime rejection; report separately if a stronger contract is needed.
    probe("replay after MAX_SEEN_SCOPES eviction is NOT duplicate (LRU boundary)") {
        val firstWho = identity.copy(cognitiveTaskId = 80_000L)
        val first = Cycle.run(input(61, who = firstWho, kind = Attention.Kind.AMBIENT_SPEECH))
        verify(first.stage == Cycle.Stage.IGNORED, "first scope accepted actual ${first.stage}")
        verify(Cycle.seenScopeCount() == 1, "one scope after first")
        // Fill enough distinct scopes to force eviction of the eldest (firstWho).
        for (i in 1..Cycle.MAX_SEEN_SCOPES) {
            val who = identity.copy(cognitiveTaskId = 80_000L + i)
            val r = Cycle.run(input(61, who = who, kind = Attention.Kind.AMBIENT_SPEECH))
            verify(r.stage == Cycle.Stage.IGNORED, "fill scope $i actual ${r.stage}")
        }
        verify(Cycle.seenScopeCount() == Cycle.MAX_SEEN_SCOPES,
            "LRU capped at ${Cycle.MAX_SEEN_SCOPES} actual ${Cycle.seenScopeCount()}")
        val replayAfterEviction = Cycle.run(
            input(61, who = firstWho, kind = Attention.Kind.AMBIENT_SPEECH)
        )
        // Architectural boundary (not a silent bug to auto-fix): after eviction,
        // the same eventId in the evicted scope is accepted again — NOT DUPLICATE.
        verify(
            replayAfterEviction.stage != Cycle.Stage.DUPLICATE,
            "REPLAY_BOUNDARY: after LRU eviction expected non-DUPLICATE " +
                "actual ${replayAfterEviction.stage} (MAX_SEEN_SCOPES=" +
                "${Cycle.MAX_SEEN_SCOPES}; process-lifetime rejection is NOT guaranteed)"
        )
        verify(replayAfterEviction.stage == Cycle.Stage.IGNORED,
            "evicted scope replay re-accepted as IGNORED actual ${replayAfterEviction.stage}")
        println(
            "REPLAY_BOUNDARY_DOC: IsolatedCognitiveCycle rejects duplicate eventIds " +
                "only while the EventScope remains in the LRU " +
                "(MAX_SEEN_SCOPES=${Cycle.MAX_SEEN_SCOPES}). After eviction, a replay " +
                "of the same eventId in that scope is NOT guaranteed DUPLICATE until " +
                "process death."
        )
    }
    probe("one task keeps its 32-event budget after leaving and returning") {
        repeat(Cycle.MAX_SEEN_EVENTS) { i ->
            val result = Cycle.run(input(3000L + i, kind = Attention.Kind.AMBIENT_SPEECH))
            verify(result.stage == Cycle.Stage.IGNORED, "fill $i actual ${result.stage}")
        }
        val away = Cycle.run(input(4000, who = taskB, kind = Attention.Kind.AMBIENT_SPEECH))
        verify(away.stage == Cycle.Stage.IGNORED, "other task actual ${away.stage}")
        val overflow = Cycle.run(input(3999, kind = Attention.Kind.AMBIENT_SPEECH))
        verify(overflow.stage == Cycle.Stage.BUDGET,
            "33rd event of task A expected BUDGET actual ${overflow.stage}")
        verify(Cycle.stored().size <= Cycle.MAX_STORED_RESULTS, "stored ${Cycle.stored().size}")
    }
    probe("concurrent same event is accepted once") {
        val threads = 8
        repeat(80) { round ->
            Cycle.restart()
            val barrier = java.util.concurrent.CyclicBarrier(threads)
            val stages = arrayOfNulls<Cycle.Stage>(threads)
            val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
            val workers = List(threads) { index ->
                Thread {
                    try {
                        barrier.await()
                        stages[index] = Cycle.run(input(70, kind = Attention.Kind.AMBIENT_SPEECH)).stage
                    } catch (error: Throwable) {
                        errors.add(error.javaClass.simpleName + ":" + error.message)
                    }
                }
            }
            workers.forEach { it.start() }
            workers.forEach { it.join() }
            verify(errors.isEmpty(), "round $round threw $errors")
            val accepted = stages.count { it != null && it != Cycle.Stage.DUPLICATE }
            verify(accepted == 1, "round $round accepted=$accepted stages=${stages.toList()}")
        }
    }
    probe("concurrent distinct events stay recorded") {
        val threads = 8
        repeat(40) { round ->
            Cycle.restart()
            val barrier = java.util.concurrent.CyclicBarrier(threads)
            val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
            val workers = List(threads) { index ->
                Thread {
                    try {
                        barrier.await()
                        Cycle.run(input(8000L + index, kind = Attention.Kind.AMBIENT_SPEECH))
                    } catch (error: Throwable) {
                        errors.add(error.javaClass.simpleName + ":" + error.message)
                    }
                }
            }
            workers.forEach { it.start() }
            workers.forEach { it.join() }
            verify(errors.isEmpty(), "round $round threw $errors")
            repeat(threads) { index ->
                val replay = Cycle.run(input(8000L + index, kind = Attention.Kind.AMBIENT_SPEECH))
                verify(replay.stage == Cycle.Stage.DUPLICATE,
                    "round $round id $index replay ${replay.stage}")
            }
        }
    }
    probe("concurrent readers of coordinator state do not crash") {
        repeat(40) { round ->
            Cycle.restart()
            val barrier = java.util.concurrent.CyclicBarrier(4)
            val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
            val writer = Thread {
                try {
                    barrier.await()
                    repeat(30) { i -> Cycle.run(input(9000L + i, kind = Attention.Kind.AMBIENT_SPEECH)) }
                } catch (error: Throwable) {
                    errors.add("writer:" + error.javaClass.simpleName + ":" + error.message)
                }
            }
            val readers = List(3) {
                Thread {
                    try {
                        barrier.await()
                        repeat(30) {
                            Cycle.stored()
                            Cycle.reasoningInvocations()
                        }
                    } catch (error: Throwable) {
                        errors.add("reader:" + error.javaClass.simpleName + ":" + error.message)
                    }
                }
            }
            readers.forEach { it.start() }
            writer.start()
            writer.join()
            readers.forEach { it.join() }
            verify(errors.isEmpty(), "round $round threw $errors")
        }
    }
    verify(probeFailures == 0, "regression probes failed=$probeFailures")

    Cycle.restart()
    TaskOwnershipContract.restart()
    bindOwner()
    val first = Cycle.run(input(30))
    Cycle.restart()
    TaskOwnershipContract.restart()
    bindOwner()
    val second = Cycle.run(input(30))
    verify(first == second, "same input produces the same feedback")
    println("CG06_ISOLATED_CYCLE_PASS scenarios=$scenarios determinism=IDENTICAL")
}
