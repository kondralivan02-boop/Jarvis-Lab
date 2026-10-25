package io.jarvis.mobile.agent.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Host-only planner boundary: Lab expanded-policy opt-out must invalidate the
 * coordinator AND subsequent presentation, not only the orchestrator callback.
 * No Android operation, cloud request, CELL write or model execution occurs.
 */
private enum class PlannerPause { PREFLIGHT, DISPATCH, VERIFY }
private enum class PlannerChange { OPT_OUT, OFF_ON, STOP }

fun main() {
    val flow = TaskFlowCoordinator
    var checks = 0
    fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }

    fun scenario(expanded: Boolean, pause: PlannerPause, change: PlannerChange) {
        val cancellationEpoch = AtomicLong(7L)
        val optedIn = AtomicBoolean(true)
        val generation = AtomicLong(3L)
        val capturedGeneration = generation.get()
        val shouldContinue = AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val dispatches = AtomicInteger()
        val verifications = AtomicInteger()
        val receipt = Any()
        // Mirrors the policy-scoped taskActive predicate used by AgentRuntime.plan.
        val taskActive = {
            shouldContinue.get() && (!expanded ||
                (optedIn.get() && generation.get() == capturedGeneration))
        }
        val worker = FutureTask {
            flow.run(
                request = TaskFlowCoordinator.Request(TaskFlowCoordinator.Route.PLANNER, 7L),
                currentEpoch = cancellationEpoch::get,
                isActive = taskActive,
                preflight = {
                    if (pause == PlannerPause.PREFLIGHT) {
                        entered.countDown()
                        check(resume.await(5, TimeUnit.SECONDS)) { "Preflight timed out" }
                    }
                    TaskFlowCoordinator.Preflight.ALLOW
                },
                dispatch = {
                    dispatches.incrementAndGet()
                    if (pause == PlannerPause.DISPATCH) {
                        entered.countDown()
                        check(resume.await(5, TimeUnit.SECONDS)) { "Dispatch timed out" }
                    }
                    receipt
                },
                verify = { value ->
                    verify(value === receipt, "Wrong planner receipt")
                    verifications.incrementAndGet()
                    if (pause == PlannerPause.VERIFY) {
                        entered.countDown()
                        check(resume.await(5, TimeUnit.SECONDS)) { "Verification timed out" }
                    }
                    TaskFlowCoordinator.Evidence.UNVERIFIED
                }
            )
        }
        val thread = Thread(worker, "planner-$expanded-$pause-$change")
        thread.start()
        try {
            verify(entered.await(5, TimeUnit.SECONDS), "Planner never reached $pause")
            when (change) {
                PlannerChange.OPT_OUT -> {
                    optedIn.set(false)
                    generation.incrementAndGet()
                }
                PlannerChange.OFF_ON -> {
                    optedIn.set(false)
                    generation.incrementAndGet()
                    optedIn.set(true)
                    generation.incrementAndGet()
                }
                PlannerChange.STOP -> cancellationEpoch.incrementAndGet()
            }
            resume.countDown()
            val result = worker.get(5, TimeUnit.SECONDS)
            val cancelled = expanded || change == PlannerChange.STOP
            val expectedStages = when (pause) {
                PlannerPause.PREFLIGHT -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT)
                PlannerPause.DISPATCH -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT,
                    TaskFlowCoordinator.Stage.DISPATCH)
                PlannerPause.VERIFY -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT,
                    TaskFlowCoordinator.Stage.DISPATCH, TaskFlowCoordinator.Stage.EVIDENCE)
            }
            if (cancelled) {
                val stopped = result as? TaskFlowCoordinator.Outcome.Stopped
                verify(stopped?.reason == TaskFlowCoordinator.Stop.CANCELLED, "Invalidated planner was delivered")
                verify(stopped?.stages == expectedStages, "Invalidated planner crossed a stage")
                verify(stopped?.dispatchMayHaveHappened == (pause != PlannerPause.PREFLIGHT),
                    "Dispatch uncertainty lost")
            } else {
                val delivered = result as? TaskFlowCoordinator.Outcome.Delivered
                verify(delivered?.value === receipt, "Ordinary planner affected by Lab switch")
                verify(delivered?.evidence == TaskFlowCoordinator.Evidence.UNVERIFIED,
                    "Unverified planner result was promoted")
                verify(delivered?.stages?.last() == TaskFlowCoordinator.Stage.RESPONSE,
                    "Ordinary planner did not finish")
            }
            verify(dispatches.get() == if (cancelled && pause == PlannerPause.PREFLIGHT) 0 else 1,
                "Dispatch count changed")
            verify(verifications.get() == if (pause == PlannerPause.VERIFY || !cancelled) 1 else 0,
                "Verification count changed")
            // AgentRuntime's final publication guard must use the same predicate.
            val mayPublish = taskActive() && cancellationEpoch.get() == 7L
            verify(mayPublish == !cancelled, "Invalidated result would reach presentation")
        } finally {
            resume.countDown()
            thread.join(5000)
            verify(!thread.isAlive, "Planner worker leaked")
        }
    }

    repeat(3) {
        for (expanded in listOf(false, true)) {
            for (pause in PlannerPause.entries) {
                for (change in PlannerChange.entries) scenario(expanded, pause, change)
            }
        }
    }
    // An already-disabled expanded task must never even reach preflight.
    val old = flow.run(
        TaskFlowCoordinator.Request(TaskFlowCoordinator.Route.PLANNER, 8L),
        currentEpoch = { 8L }, isActive = { false },
        preflight = { error("Stale planner entered preflight") },
        dispatch = { error("Stale planner dispatched") },
        verify = { error("Stale planner verified") }
    )
    verify(old is TaskFlowCoordinator.Outcome.Stopped && !old.dispatchMayHaveHappened,
        "Disabled expanded task was not rejected before preflight")
    println("TASK FLOW PLANNER GENERATION JVM: PASS; assertions=$checks; Android=NOT_RUN")
}
