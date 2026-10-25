package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import java.util.ArrayDeque

/**
 * Lab-only cognitive diagnostic harness. Typed scenarios only: no microphones,
 * models, network, permissions, or Android dispatch. Lives under src/lab and is
 * never wired into AgentRuntime.
 *
 * Every scenario records [androidDispatchCount]; it must stay 0. Bounded history
 * and stats caps prevent unbounded growth on-device.
 */
object LabCognitiveDiagnostics {
    const val MAX_HISTORY = 16
    const val MAX_RUN_COUNT = 256
    const val MAX_ERROR_COUNT = 64
    const val MAX_PROCESSING_MS_ACCUM = 60_000L
    const val MAX_MEMORY_BYTES_REPORTED = 64L * 1024L * 1024L

    enum class Scenario {
        FULL_CYCLE,
        ATTENTION_IGNORE,
        MEANING_CLARIFICATION,
        REASONING_PLAN,
        OWNERSHIP_BIND,
        OWNERSHIP_REBIND,
        FEEDBACK_REVIEW,
        STOP,
        CANCEL_DURING_REASONING,
        DUPLICATE_EVENT
    }

    enum class Verdict { PASS, FAIL }

    data class StageTiming(val stage: String, val durationNs: Long) {
        val durationMs: Long get() = durationNs / 1_000_000L
    }

    data class Result(
        val scenario: Scenario,
        val verdict: Verdict,
        val rejectionReason: String?,
        val cycleStage: IsolatedCognitiveCycle.Stage?,
        val stageTimings: List<StageTiming>,
        val fullDurationNs: Long,
        val androidDispatchCount: Long,
        val attention: CognitiveAttentionGate.Attention?,
        val reasoningInvoked: Boolean,
        val ownershipLive: Boolean,
        val notes: String
    ) {
        val fullDurationMs: Long get() = fullDurationNs / 1_000_000L
        val authorityGranted: Boolean get() = false
        val deviceEffectVerified: Boolean get() = false
    }

    data class Stats(
        val runCount: Long,
        val errorCount: Long,
        val processingTimeMs: Long,
        val memoryUsedBytes: Long,
        val androidDispatchCount: Long,
        val historySize: Int
    )

    private val history = ArrayDeque<Result>()
    private var runCount = 0L
    private var errorCount = 0L
    private var processingTimeMs = 0L
    private var androidDispatchCount = 0L

    @Synchronized
    fun history(): List<Result> = history.toList()

    @Synchronized
    fun stats(): Stats = Stats(
        runCount = runCount,
        errorCount = errorCount,
        processingTimeMs = processingTimeMs,
        memoryUsedBytes = reportedMemoryBytes(),
        androidDispatchCount = androidDispatchCount,
        historySize = history.size
    )

    /** Clears bounded diagnostic state. Does not touch Android or production runtime. */
    @Synchronized
    fun clear() {
        history.clear()
        runCount = 0L
        errorCount = 0L
        processingTimeMs = 0L
        androidDispatchCount = 0L
        IsolatedCognitiveCycle.restart()
        TaskOwnershipContract.restart()
    }

    fun run(scenario: Scenario): Result {
        val started = System.nanoTime()
        val timings = ArrayList<StageTiming>(8)
        fun timed(name: String, block: () -> Unit) {
            val t0 = System.nanoTime()
            block()
            timings += StageTiming(name, System.nanoTime() - t0)
        }

        IsolatedCognitiveCycle.restart()
        TaskOwnershipContract.restart()

        val now = 10_000L
        val off = GoalReasoningCore.Fact("device.flashlight.enabled", "false")
        val on = GoalReasoningCore.Fact("device.flashlight.enabled", "true")
        val capability = GoalReasoningCore.Capability(
            "device.flashlight.set", setOf(off), setOf(on), setOf("device.flashlight.enabled")
        )
        val binding = CognitiveStepHandoff.Binding(capability, Action.SetFlashlight(true))
        val identity = IsolatedCognitiveCycle.Identity(7000, 901, 3, 12, 5)
        fun world(fact: GoalReasoningCore.Fact = off) = GoalReasoningCore.World(
            5, listOf(GoalReasoningCore.Observation(fact, now, GoalReasoningCore.Source.DEVICE_ADAPTER))
        )
        fun ledger() = TaskEvidenceLedger.Snapshot(
            901, TaskEvidenceLedger.Route.LOCAL, TaskEvidenceLedger.Status.STATE_CONFIRMED,
            VoiceTaskTrace.Evidence.STATE_CONFIRMED, now, now - 1, 1,
            actionReceipts = TaskEvidenceLedger.ActionReceipts(
                total = 1, stateConfirmed = 1, returnedUnverified = 0
            )
        )
        fun event(
            id: Long,
            kind: CognitiveAttentionGate.Kind = CognitiveAttentionGate.Kind.UTTERANCE,
            source: CognitiveAttentionGate.Source = CognitiveAttentionGate.Source.LOCAL_ASR,
            meaning: CognitiveAttentionGate.MeaningHint = CognitiveAttentionGate.MeaningHint.COMMAND
        ) = CognitiveAttentionGate.Event(
            eventId = id, generation = 3, observedAtMs = now, source = source,
            kind = kind, confidencePercent = 90, addressed = true, meaningHint = meaning
        )
        fun attentionState() = CognitiveAttentionGate.State(
            3, now, agentEnabled = true,
            microphone = CognitiveAttentionGate.Microphone.LISTENING,
            hasActiveTurn = false, awaitingClarification = false,
            deliberationBudgetAvailable = true
        )
        fun cycleInput(
            id: Long,
            kind: CognitiveAttentionGate.Kind = CognitiveAttentionGate.Kind.UTTERANCE,
            meaning: CognitiveAttentionGate.MeaningHint = CognitiveAttentionGate.MeaningHint.COMMAND,
            active: () -> Boolean = { true },
            epoch: () -> Long = { 12 }
        ) = IsolatedCognitiveCycle.Input(
            event(id, kind, meaning = meaning), attentionState(), identity, now, now,
            GoalReasoningCore.Goal(setOf(on)), world(), listOf(capability), listOf(binding),
            ledger(), null, null, active, epoch, { 3 }, { 5 }
        )
        fun issueOwnerForCycle() {
            TaskOwnershipContract.issue(
                shadowTaskId = 101,
                cognitiveTaskId = identity.cognitiveTaskId,
                ledgerTaskId = identity.ledgerTaskId,
                sessionGeneration = identity.sessionGeneration,
                requestGeneration = 11,
                cancellationEpoch = identity.cancellationEpoch,
                meaningRevision = 2,
                worldEpoch = identity.worldEpoch
            )
        }

        var cycleStage: IsolatedCognitiveCycle.Stage? = null
        var attention: CognitiveAttentionGate.Attention? = null
        var reasoningInvoked = false
        var ownershipLive = false
        var rejection: String? = null
        var notes = ""
        var pass = false

        try {
            when (scenario) {
                Scenario.FULL_CYCLE -> {
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("attention+cycle") {
                        issueOwnerForCycle()
                        feedback = IsolatedCognitiveCycle.run(cycleInput(1))
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    pass = f.stage == IsolatedCognitiveCycle.Stage.FEEDBACK &&
                        f.reasoningInvoked &&
                        !f.androidDispatched &&
                        !f.authorityGranted
                    rejection = if (pass) null else f.reason
                    notes = "stage=${f.stage} review=${f.review?.kind}"
                }
                Scenario.ATTENTION_IGNORE -> {
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("attention") {
                        feedback = IsolatedCognitiveCycle.run(
                            cycleInput(2, kind = CognitiveAttentionGate.Kind.AMBIENT_SPEECH)
                        )
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    pass = f.stage == IsolatedCognitiveCycle.Stage.IGNORED && !f.reasoningInvoked
                    rejection = if (pass) null else f.reason
                    notes = "ignored ambient speech"
                }
                Scenario.MEANING_CLARIFICATION -> {
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("meaning") {
                        feedback = IsolatedCognitiveCycle.run(
                            cycleInput(3, meaning = CognitiveAttentionGate.MeaningHint.INCOMPLETE)
                        )
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    pass = f.stage == IsolatedCognitiveCycle.Stage.CLARIFICATION && !f.reasoningInvoked
                    rejection = if (pass) null else f.reason
                    notes = "incomplete meaning asks clarification"
                }
                Scenario.REASONING_PLAN -> {
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("reasoning") {
                        issueOwnerForCycle()
                        feedback = IsolatedCognitiveCycle.run(cycleInput(4))
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    pass = f.reasoning is GoalReasoningCore.Proposal.Plan &&
                        f.handoff is CognitiveStepHandoff.Verdict.RequiresNativeGate &&
                        !f.androidDispatched
                    rejection = if (pass) null else "NO_PLAN_OR_OPEN_GATE:${f.stage}"
                    notes = "plan stays behind native gate"
                }
                Scenario.OWNERSHIP_BIND -> {
                    var bound: TaskOwnershipContract.Binding? = null
                    timed("ownership") {
                        bound = TaskOwnershipContract.issue(
                            shadowTaskId = 101, cognitiveTaskId = 7000, ledgerTaskId = 901,
                            sessionGeneration = 3, requestGeneration = 11,
                            cancellationEpoch = 12, meaningRevision = 2, worldEpoch = 5
                        )
                    }
                    val b = requireNotNull(bound)
                    ownershipLive = b.current(true, 3, 11, 12, 2, 5)
                    pass = ownershipLive && !b.androidDispatched && !b.authorityGranted &&
                        TaskOwnershipContract.liveOwner() === b
                    rejection = if (pass) null else "OWNERSHIP_NOT_LIVE"
                    notes = "ownerGeneration=${b.identity.ownerGeneration}"
                }
                Scenario.OWNERSHIP_REBIND -> {
                    var first: TaskOwnershipContract.Binding? = null
                    var second: TaskOwnershipContract.Binding? = null
                    timed("ownership_rebind") {
                        first = TaskOwnershipContract.issue(
                            101, 7000, 901, 3, 11, 12, 2, 5
                        )
                        second = TaskOwnershipContract.issue(
                            101, 7000, 901, 3, 12, 12, 2, 5
                        )
                    }
                    val a = requireNotNull(first)
                    val b = requireNotNull(second)
                    ownershipLive = TaskOwnershipContract.liveOwner() === b
                    pass = ownershipLive &&
                        !a.current(true, 3, 11, 12, 2, 5) &&
                        b.current(true, 3, 12, 12, 2, 5) &&
                        a.identity.ownerGeneration < b.identity.ownerGeneration
                    rejection = if (pass) null else "REBIND_FAILED"
                    notes = "superseded=${a.identity.ownerGeneration} live=${b.identity.ownerGeneration}"
                }
                Scenario.FEEDBACK_REVIEW -> {
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("feedback") {
                        issueOwnerForCycle()
                        feedback = IsolatedCognitiveCycle.run(cycleInput(5))
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    val review = f.review
                    pass = f.stage == IsolatedCognitiveCycle.Stage.FEEDBACK &&
                        review != null &&
                        review.kind == CognitiveEvidenceReview.Kind.NEXT_PLAN_CANDIDATE &&
                        !review.taskCompleted &&
                        !f.taskCompleted
                    rejection = if (pass) null else "FEEDBACK_MISMATCH:${review?.kind}"
                    notes = "review is advisory only"
                }
                Scenario.STOP -> {
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("stop") {
                        feedback = IsolatedCognitiveCycle.run(
                            IsolatedCognitiveCycle.Input(
                                event(
                                    6,
                                    kind = CognitiveAttentionGate.Kind.STOP,
                                    source = CognitiveAttentionGate.Source.USER_CONTROL
                                ),
                                attentionState(), identity, now, now,
                                GoalReasoningCore.Goal(setOf(on)), world(), listOf(capability),
                                listOf(binding), ledger(), null, null, { true }, { 12 }, { 3 }, { 5 }
                            )
                        )
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    pass = f.stage == IsolatedCognitiveCycle.Stage.STOP_ADVISORY &&
                        !f.reasoningInvoked &&
                        f.behavior == CognitiveAttentionGate.Behavior.CANCEL
                    rejection = if (pass) null else f.reason
                    notes = "STOP advisory does not dispatch"
                }
                Scenario.CANCEL_DURING_REASONING -> {
                    var calls = 0
                    var feedback: IsolatedCognitiveCycle.Feedback? = null
                    timed("cancel") {
                        issueOwnerForCycle()
                        feedback = IsolatedCognitiveCycle.run(
                            cycleInput(7, active = { ++calls < 2 })
                        )
                    }
                    val f = requireNotNull(feedback)
                    cycleStage = f.stage
                    attention = f.attention
                    reasoningInvoked = f.reasoningInvoked
                    rejectIfDispatched(f)
                    pass = f.stage == IsolatedCognitiveCycle.Stage.CANCELLED_DURING_REASONING &&
                        f.handoff == null &&
                        f.review == null
                    rejection = if (pass) null else f.reason
                    notes = "cancel publishes no step"
                }
                Scenario.DUPLICATE_EVENT -> {
                    var first: IsolatedCognitiveCycle.Feedback? = null
                    var second: IsolatedCognitiveCycle.Feedback? = null
                    timed("duplicate") {
                        issueOwnerForCycle()
                        first = IsolatedCognitiveCycle.run(cycleInput(8))
                        second = IsolatedCognitiveCycle.run(cycleInput(8))
                    }
                    val a = requireNotNull(first)
                    val b = requireNotNull(second)
                    cycleStage = b.stage
                    attention = b.attention
                    reasoningInvoked = a.reasoningInvoked
                    rejectIfDispatched(a)
                    rejectIfDispatched(b)
                    pass = a.stage == IsolatedCognitiveCycle.Stage.FEEDBACK &&
                        b.stage == IsolatedCognitiveCycle.Stage.DUPLICATE &&
                        IsolatedCognitiveCycle.reasoningInvocations() == 1
                    rejection = if (pass) null else "DUPLICATE_NOT_BLOCKED"
                    notes = "replay rejected"
                }
            }
        } catch (error: Throwable) {
            pass = false
            rejection = error::class.simpleName + ":" + (error.message ?: "unknown")
            notes = "exception"
        }

        // Hard invariant: diagnostic harness never reaches Android dispatch.
        check(androidDispatchCount == 0L) { "DIAGNOSTIC_DISPATCH_NONZERO" }
        check(!CognitiveStepHandoff.LIVE_INTEGRATION_ENABLED)
        check(!TaskOwnershipContract.LIVE_INTEGRATION_ENABLED)
        check(!TaskOwnedReasoningGate.LIVE_INTEGRATION_ENABLED)
        check(!TaskContinuityBridge.LIVE_INTEGRATION_ENABLED)
        check(!CognitiveVolumeMeaningPort.LIVE_INTEGRATION_ENABLED)

        val fullNs = System.nanoTime() - started
        val result = Result(
            scenario = scenario,
            verdict = if (pass) Verdict.PASS else Verdict.FAIL,
            rejectionReason = rejection,
            cycleStage = cycleStage,
            stageTimings = timings.toList(),
            fullDurationNs = fullNs,
            androidDispatchCount = androidDispatchCount,
            attention = attention,
            reasoningInvoked = reasoningInvoked,
            ownershipLive = ownershipLive,
            notes = notes
        )
        record(result, fullNs)
        return result
    }

    /** Runs every typed scenario once. Clears first so stats stay bounded. */
    fun runAll(): List<Result> {
        clear()
        return Scenario.entries.map { run(it) }
    }

    private fun rejectIfDispatched(feedback: IsolatedCognitiveCycle.Feedback) {
        if (feedback.androidDispatched) {
            // Would mean the cycle lied; still count for the proof test.
            androidDispatchCount += 1
        }
    }

    @Synchronized
    private fun record(result: Result, fullNs: Long) {
        if (runCount < MAX_RUN_COUNT) runCount += 1
        if (result.verdict == Verdict.FAIL && errorCount < MAX_ERROR_COUNT) errorCount += 1
        val addMs = (fullNs / 1_000_000L).coerceAtLeast(0L)
        if (processingTimeMs < MAX_PROCESSING_MS_ACCUM) {
            processingTimeMs = (processingTimeMs + addMs).coerceAtMost(MAX_PROCESSING_MS_ACCUM)
        }
        history.addLast(result)
        while (history.size > MAX_HISTORY) history.removeFirst()
    }

    private fun reportedMemoryBytes(): Long {
        val runtime = Runtime.getRuntime()
        val used = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        return used.coerceAtMost(MAX_MEMORY_BYTES_REPORTED)
    }
}
