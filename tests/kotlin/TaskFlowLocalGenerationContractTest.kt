package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.runtime.TaskFlowCoordinator as Flow
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Host-only local-route contract; no Android action or CELL write. */
fun main(args: Array<String>) {
    var checks = 0
    fun checkCase(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    val stages = listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH,
        Flow.Stage.EVIDENCE, Flow.Stage.RESPONSE)

    for (hasGeneration in listOf(false, true)) {
        for (stopAt in 0..3) {
            repeat(4) {
                val epoch = AtomicLong(11)
                val generation = AtomicLong(7)
                val enabled = AtomicBoolean(true)
                val continued = AtomicBoolean(true)
                val matchGeneration = if (hasGeneration) generation.get() else null
                val active = { continued.get() && (matchGeneration == null ||
                    enabled.get() && generation.get() == matchGeneration) }
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val dispatches = AtomicInteger()
                val verifies = AtomicInteger()
                val receipt = Any()
                val task = FutureTask {
                    Flow.run(
                        request = Flow.Request(Flow.Route.LOCAL, 11),
                        currentEpoch = epoch::get,
                        isActive = active,
                        preflight = {
                            if (stopAt == 0) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                            Flow.Preflight.ALLOW
                        },
                        dispatch = {
                            dispatches.incrementAndGet()
                            if (stopAt == 1) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                            receipt
                        },
                        verify = {
                            verifies.incrementAndGet()
                            checkCase(it === receipt, "Receipt identity lost")
                            if (stopAt == 2) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                            Flow.Evidence.UNVERIFIED
                        }
                    )
                }
                val worker = Thread(task, "local-gen-$hasGeneration-$stopAt")
                worker.start()
                try {
                    if (stopAt < 3) {
                        checkCase(entered.await(5, TimeUnit.SECONDS), "Worker failed to reach checkpoint")
                        enabled.set(false)
                        generation.incrementAndGet()
                        enabled.set(true)
                        generation.incrementAndGet()
                        release.countDown()
                    }
                    val outcome = task.get(5, TimeUnit.SECONDS)
                    if (stopAt == 3) {
                        enabled.set(false)
                        generation.incrementAndGet()
                        enabled.set(true)
                        generation.incrementAndGet()
                    }
                    val invalid = hasGeneration
                    if (invalid && stopAt < 3) {
                        val stopped = outcome as? Flow.Outcome.Stopped
                        checkCase(stopped?.reason == Flow.Stop.CANCELLED, "Stale local task delivered")
                        checkCase(stopped?.dispatchMayHaveHappened == (stopAt != 0), "Lost dispatch uncertainty")
                        checkCase(stopped?.stages == stages.take(stopAt + 2), "Stale local task crossed checkpoint")
                    } else {
                        val delivered = outcome as? Flow.Outcome.Delivered
                        checkCase(delivered?.value === receipt, "Ordinary local route suppressed")
                        checkCase(delivered?.evidence == Flow.Evidence.UNVERIFIED, "Evidence upgraded")
                        checkCase(delivered?.stages == stages, "Local stage sequence changed")
                    }
                    checkCase(dispatches.get() == if (invalid && stopAt == 0) 0 else 1,
                        "Unexpected local dispatch count")
                    checkCase(verifies.get() == if (invalid && stopAt < 2) 0 else 1,
                        "Unexpected local verifier count")
                    checkCase(active() == !hasGeneration, "Stale local publication not inhibited")
                } finally {
                    release.countDown()
                    worker.join(5000)
                    checkCase(!worker.isAlive, "Local worker leaked")
                }
            }
        }
    }
    // Source-wiring contract is evaluated when run from a repository checkout.
    if (args.isNotEmpty()) {
        require(args.size == 1)
        val source = File(args.single()).readText()
        val local = source.substringAfter("    fun executeLocal(", missingDelimiterValue = "")
            .substringBefore("\n    fun plan(")
        checkCase(local.isNotBlank(), "AgentRuntime.executeLocal source missing")
        checkCase(local.contains("val experimentGeneration = match.cognitiveGeneration"),
            "Local match lost generation provenance")
        checkCase(local.contains("val taskActive ="), "Local task active predicate missing")
        checkCase(local.contains("CognitiveRuntimeFeature.current(experimentGeneration)"),
            "Local generation no longer checked")
        checkCase(local.contains("isActive = taskActive"), "Coordinator ignores local opt-out")
        checkCase(local.contains("shouldContinue = taskActive"), "Orchestrator ignores local opt-out")
        checkCase(local.contains("RuntimePresentation.command(command, presentationEpoch, taskActive)"),
            "Local command presentation ignores generation")
        checkCase(local.contains("if (taskActive() && io.jarvis.mobile.agent.AgentCommandCancellation.isActive(presentationEpoch))"),
            "Local result publication ignores generation")
    }
    println("TASK FLOW LOCAL GENERATION JVM: PASS; assertions=$checks; Android=NOT_RUN")
}
