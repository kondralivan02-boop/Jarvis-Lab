package io.jarvis.mobile.ui

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Host-only presenter + source-wiring contract. No Android, model, or cloud. */
fun main(args: Array<String>) {
    require(args.size == 1) { "AgentRuntime.kt path required for source-wiring check" }
    var checks = 0
    fun expect(ok: Boolean, label: String) { check(ok) { label }; checks++ }

    val source = File(args.single()).readText()
    val plan = source.substringAfter("\n    fun plan(", "")
        .substringBefore("\n    private fun publish(")
    expect(plan.isNotBlank(), "AgentRuntime.plan source not found")
    val activeAt = plan.indexOf("val taskActive =")
    val commandAt = plan.indexOf("RuntimePresentation.command(command, presentationEpoch, taskActive)")
    expect(activeAt >= 0 && commandAt > activeAt,
        "Planner command is not guarded by its captured Cognitive generation")
    expect(!plan.contains("RuntimePresentation.command(command, presentationEpoch, shouldContinue)"),
        "Planner command bypasses the generation guard")
    expect(plan.contains("CognitiveRuntimeFeature.current(experimentStamp)") &&
        plan.contains("!experimentalPolicy.expanded"), "Planner lost scoped opt-out predicate")
    expect(plan.contains("isActive = taskActive") &&
        plan.contains("if (taskActive() && io.jarvis.mobile.agent.AgentCommandCancellation.isActive(presentationEpoch))"),
        "Planner checkpoints use a different task predicate")

    val generation = AtomicLong(10L)
    val enabled = AtomicBoolean(true)
    val continued = AtomicBoolean(true)
    fun predicate(expanded: Boolean, captured: Long): () -> Boolean = {
        continued.get() && (!expanded || enabled.get() && generation.get() == captured)
    }

    RuntimePresentation.reset()
    val old = predicate(true, generation.get())
    enabled.set(false)
    generation.incrementAndGet()
    RuntimePresentation.command("stale-off", 11L, old)
    expect(RuntimePresentation.snapshot().phase == RuntimePresentation.Phase.IDLE,
        "Opted-out task opened presenter")
    enabled.set(true)
    generation.incrementAndGet()
    RuntimePresentation.command("stale-off-on", 11L, old)
    expect(RuntimePresentation.snapshot().phase == RuntimePresentation.Phase.IDLE,
        "OFF-to-ON revived an older planner command")
    RuntimePresentation.response("stale response", 11L)
    expect(RuntimePresentation.snapshot().command.isEmpty() &&
        RuntimePresentation.snapshot().result.isEmpty(), "Rejected command left publishable state")

    RuntimePresentation.command("ordinary", 12L, predicate(false, 10L))
    expect(RuntimePresentation.snapshot().command == "ordinary" &&
        RuntimePresentation.snapshot().phase == RuntimePresentation.Phase.THINKING,
        "Non-expanded planner was incorrectly disabled")
    RuntimePresentation.reset()
    RuntimePresentation.command("fresh-expanded", 13L, predicate(true, generation.get()))
    expect(RuntimePresentation.snapshot().command == "fresh-expanded", "Fresh generation was blocked")
    RuntimePresentation.reset()
    continued.set(false)
    RuntimePresentation.command("stopped", 14L, predicate(true, generation.get()))
    expect(RuntimePresentation.snapshot().phase == RuntimePresentation.Phase.IDLE,
        "STOP-inactive planner entered presenter")
    continued.set(true)

    repeat(24) { iteration ->
        RuntimePresentation.reset()
        val captured = generation.get()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val task = FutureTask {
            RuntimePresentation.command("racing-$iteration", 15L) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                predicate(true, captured)()
            }
        }
        val worker = Thread(task, "planner-presenter-$iteration")
        worker.start()
        try {
            expect(entered.await(5, TimeUnit.SECONDS), "Presenter did not reach activity predicate")
            enabled.set(false)
            generation.incrementAndGet()
            enabled.set(true)
            generation.incrementAndGet()
            release.countDown()
            task.get(5, TimeUnit.SECONDS)
            expect(RuntimePresentation.snapshot().phase == RuntimePresentation.Phase.IDLE,
                "Planner presentation survived opt-out during predicate")
        } finally {
            release.countDown()
            worker.join(5000)
            expect(!worker.isAlive, "Presenter worker leaked")
        }
    }
    RuntimePresentation.reset()
    println("PLANNER PRESENTATION OPT-OUT JVM: PASS; assertions=$checks; Android=NOT_RUN")
}
