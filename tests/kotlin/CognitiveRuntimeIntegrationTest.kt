package io.jarvis.mobile.agent.runtime

import android.content.Context
import android.media.AudioManager
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.*
import io.jarvis.mobile.openai.*
import io.jarvis.mobile.storage.ConversationStore

fun main() {
    var checks = 0
    fun verify(ok: Boolean, reason: String) { check(ok) { reason }; checks++ }
    fun setup(): Triple<ActionEngine, OpenAiClient, AgentOrchestrator> {
        AgentCommandCancellation.cancel()
        BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
        BuildConfig.COGNITIVE_RUNTIME_ENABLED = true
        AndroidOperationAuthority.authorized = true
        AndroidOperationAuthority.onCheck = null
        val context = Context(AudioManager(0, 100))
        CognitiveRuntimeFeature.initialize(context)
        CognitiveRuntimeFeature.setEnabled(true)
        val engine = ActionEngine(context); val client = OpenAiClient()
        return Triple(engine, client, AgentOrchestrator(engine, client))
    }
    check(AgentExecutionGate.tryAcquire())
    try {
        // The observer may see the target before STOP. Only the owning runtime
        // may finalize the ledger, and STOP wins before that finalization.
        run {
            val (_, _, orchestrator) = setup()
            val epoch = AgentCommandCancellation.snapshot()
            val source = object : CognitivePlanSource {
                override val taskId = 730_001L
                override fun active() = CognitiveRuntimeFeature.enabled() && AgentCommandCancellation.isActive(epoch)
                override fun next() = CognitivePlanSource.Decision.GoalObserved
                override fun stillCurrent(action: Action) = false
            }
            val outcome = orchestrator.run(session = null, model = "", userText = "",
                stepSource = source, executionPolicy = CognitiveRuntimeFeature.policy())
            verify(outcome.results.lastOrNull() == "GOAL_OBSERVED_UNATTRIBUTED", "goal candidate returned")
            verify(TaskEvidenceLedger.get(source.taskId)?.status == TaskEvidenceLedger.Status.RUNNING,
                "orchestrator must not finalize ledger before owner")
            AgentCommandCancellation.cancel()
            CognitiveRuntimeFeature.finish(source, outcome)
            verify(TaskEvidenceLedger.get(source.taskId)?.status == TaskEvidenceLedger.Status.CANCELLED,
                "STOP between observation and finalization must remain cancelled")
        }
        run {
            val (_, _, orchestrator) = setup()
            val epoch = AgentCommandCancellation.snapshot()
            val source = object : CognitivePlanSource {
                override val taskId = 730_002L
                override fun active() = CognitiveRuntimeFeature.enabled() && AgentCommandCancellation.isActive(epoch)
                override fun next() = CognitivePlanSource.Decision.GoalObserved
                override fun stillCurrent(action: Action) = false
            }
            val outcome = orchestrator.run(session = null, model = "", userText = "",
                stepSource = source, executionPolicy = CognitiveRuntimeFeature.policy())
            CognitiveRuntimeFeature.finish(source, outcome)
            verify(TaskEvidenceLedger.get(source.taskId)?.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED,
                "uncancelled observation is unattributed, never STATE_CONFIRMED")
        }
        run {
            val (_, _, orchestrator) = setup()
            val epoch = AgentCommandCancellation.snapshot()
            val sampled = java.util.concurrent.CountDownLatch(1)
            val resume = java.util.concurrent.CountDownLatch(1)
            var pauseOnActive = false
            val source = object : CognitivePlanSource {
                override val taskId = 730_003L
                override fun active(): Boolean {
                    val active = AgentCommandCancellation.isActive(epoch)
                    if (pauseOnActive) {
                        sampled.countDown()
                        check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    return active
                }
                override fun next() = CognitivePlanSource.Decision.GoalObserved
                override fun stillCurrent(action: Action) = false
            }
            val outcome = orchestrator.run(session = null, model = "", userText = "",
                stepSource = source, executionPolicy = CognitiveRuntimeFeature.policy())
            pauseOnActive = true
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
            val finalizer = Thread {
                try { CognitiveRuntimeFeature.finish(source, outcome) }
                catch (error: Throwable) { failure.set(error) }
            }
            finalizer.start()
            try {
                check(sampled.await(5, java.util.concurrent.TimeUnit.SECONDS))
                AgentCommandCancellation.cancel()
            } finally { resume.countDown(); finalizer.join(5_000) }
            verify(!finalizer.isAlive && failure.get() == null,
                "concurrent finalizer terminates without worker failures: ${failure.get()}")
            verify(TaskEvidenceLedger.get(source.taskId)?.status == TaskEvidenceLedger.Status.CANCELLED,
                "STOP after active sample and before ledger commit must win")
        }
        for (reenable in listOf(false, true)) {
            val (engine, _, orchestrator) = setup()
            val command = "громкость 20 процентов"
            val matched = checkNotNull(AgentRuntime.matchLocal(command, observeShadow = false))
            CognitiveRuntimeFeature.setEnabled(false)
            if (reenable) CognitiveRuntimeFeature.setEnabled(true)
            val stale = AgentRuntime.executeLocal(orchestrator, ConversationStore(), command, matched, true) { true }
            verify(stale.result.isFailure && engine.executed.isEmpty(),
                "OFF/re-enable after routing must never fall back to direct full-target execution")
        }
        setup()
        CognitiveRuntimeFeature.setEnabled(false)
        verify(AgentRuntime.matchLocal("громкость 20 процентов", observeShadow = false) == null, "OFF preserves routing")
        run {
            val (engine, client, orchestrator) = setup()
            CognitiveRuntimeFeature.setEnabled(false)
            client.stepCount = 2
            client.onAttempt = { engine.fail = client.calls == 1 }
            val taskId = 740_001L
            TaskEvidenceLedger.begin(taskId)
            TaskEvidenceLedger.route(taskId, TaskEvidenceLedger.Route.CLOUD)
            val outcome = AgentRuntime.plan(orchestrator, ConversationStore(), OpenAiSession(),
                "test", "тестовая последовательность", true, diagnosticVoiceTaskId = taskId) { true }
            verify(client.calls == 3 && engine.executed.size == 1,
                "failure then success must reach the final model reply: ${outcome.results}")
            verify(outcome.results.size == 2 && outcome.results.first().startsWith("ERROR:") &&
                outcome.results.last().endsWith("confirmed"), "both action outcomes must survive")
            verify(outcome.reply == "Не удалось выполнить одно из действий",
                "later success and model Готово must not erase an earlier failure: ${outcome.reply}")
            val receipts = checkNotNull(TaskEvidenceLedger.get(taskId)).actionReceipts
            verify(receipts.total == 2 && receipts.failed == 1 && receipts.stateConfirmed == 1,
                "ledger must retain failure and success independently: $receipts")
        }
        for (length in listOf(8, 12, 20)) {
            val (engine, client, orchestrator) = setup()
            engine.visionWanted = true
            val command = "громкость $length процентов"
            val match = checkNotNull(AgentRuntime.matchLocal(command, observeShadow = false))
            val voiceId = 500_000L + length
            val outcome = AgentRuntime.executeLocal(orchestrator, ConversationStore(), command, match, true,
                diagnosticVoiceTaskId = voiceId) { true }
            verify(outcome.result.isSuccess, "local goal must finish: ${outcome.result}")
            verify(engine.executed.size == length && engine.context.audio!!.index == length, "real Core path length=$length")
            verify(client.calls == 0, "local reasoning never calls cloud")
            verify(engine.captures == 0, "native volume path never captures screen/vision")
            val ledger = TaskEvidenceLedger.recent(1).single()
            verify(ledger.id == voiceId && ledger.actionReceipts.total == length && ledger.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED,
                "actual ledger preserves each action without confirming whole-goal causality")
            verify(outcome.evidence != io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence.STATE_CONFIRMED,
                "do not infer whole-goal causality from a returned string")
        }
        for (kind in listOf("permission", "owner", "stop", "disable", "executor", "confirmation", "no_progress")) {
            val (engine, _, orchestrator) = setup()
            when (kind) {
                "permission" -> engine.permission = false
                "owner" -> AndroidOperationAuthority.authorized = false
                "stop" -> engine.onPreflight = { AgentCommandCancellation.cancel() }
                "disable" -> engine.onPreflight = { CognitiveRuntimeFeature.setEnabled(false) }
                "executor" -> engine.fail = true
                "confirmation" -> engine.requireConfirmation = true
                "no_progress" -> engine.mutate = false
            }
            val command = "громкость 20 процентов"
            val match = checkNotNull(AgentRuntime.matchLocal(command, observeShadow = false))
            val outcome = runCatching {
                AgentRuntime.executeLocal(orchestrator, ConversationStore(), command, match, true) { true }
            }
            verify(outcome.isFailure || outcome.getOrThrow().result.isFailure, "must stop: $kind")
            verify(engine.executed.size <= if (kind == "no_progress") 1 else 0, "no extra dispatch: $kind")
        }
        run {
            val (engine, _, orchestrator) = setup()
            engine.onPreflight = { engine.context.audio!!.index = 1; engine.onPreflight = null }
            val command = "громкость 20 процентов"
            val result = AgentRuntime.executeLocal(orchestrator, ConversationStore(), command,
                checkNotNull(AgentRuntime.matchLocal(command, observeShadow = false)), true) { true }
            verify(result.result.isSuccess && engine.executed.size == 19 && engine.executed.first() == Action.SetVolume(2),
                "stale proposal discarded; native state recaptured and remaining goal replanned")
        }
        for (length in listOf(8, 12, 20)) {
            val (engine, client, orchestrator) = setup(); client.stepCount = length
            val result = AgentRuntime.plan(orchestrator, ConversationStore(), OpenAiSession(), "test", "тестовая последовательность", true) { true }
            verify(engine.executed.size == length && client.calls == length + 1, "cloud sequence $length: ${result.results}")
            verify(result.reply != "Готово", "cloud text must not attest a whole goal")
        }
        run {
            val (engine, client, orchestrator) = setup(); client.stepCount = 20
            CognitiveRuntimeFeature.setEnabled(false)
            AgentRuntime.plan(orchestrator, ConversationStore(), OpenAiSession(), "test", "test", true) { true }
            verify(engine.executed.size == 4, "OFF keeps stable four-action budget")
        }
        run {
            val (engine, client, orchestrator) = setup(); client.stepCount = 20; client.repeatSame = true
            val result = AgentRuntime.plan(orchestrator, ConversationStore(), OpenAiSession(), "test", "test", true) { true }
            verify(engine.executed.size <= 2 && result.results.last().startsWith("STOPPED"), "cloud repeated/no-progress must stop")
        }
        run {
            val (engine, client, orchestrator) = setup(); client.stepCount = 20
            val result = orchestrator.run(OpenAiSession(), "test", "test",
                executionPolicy = AgentExecutionPolicy.forLab(BuildConfig.APPLICATION_ID, true, maxCloudRequests = 2))
            verify(client.calls == 2 && engine.executed.size == 2 && result.results.last() == "STOPPED: CLOUD_BUDGET", "HTTP attempts bounded separately")
        }
        for (kind in listOf("stop", "disable", "permission", "executor", "deadline")) {
            val (engine, client, orchestrator) = setup(); client.stepCount = 20
            when (kind) {
                "stop" -> client.onAttempt = { AgentCommandCancellation.cancel() }
                "disable" -> client.onAttempt = { CognitiveRuntimeFeature.setEnabled(false) }
                "permission" -> engine.permission = false
                "executor" -> engine.fail = true
                "deadline" -> client.onAttempt = { Thread.sleep(1100) }
            }
            val result = if (kind == "deadline") orchestrator.run(OpenAiSession(), "test", "test",
                executionPolicy = AgentExecutionPolicy.forLab(BuildConfig.APPLICATION_ID, true, maxDurationMs = 1000))
            else AgentRuntime.plan(orchestrator, ConversationStore(), OpenAiSession(), "test", "test", true) { true }
            verify(engine.executed.isEmpty(), "cloud $kind cannot dispatch")
            verify(result.results.none { it == "GOAL_OBSERVED_UNATTRIBUTED" }, "cloud $kind cannot confirm goal")
        }
    } finally { CognitiveRuntimeFeature.setEnabled(false); AgentExecutionGate.release() }
    println("CG05 REAL RUNTIME/ORCHESTRATOR HOST: PASS checks=$checks; Android engine/client=FIXTURES; device=NOT_RUN")
}
