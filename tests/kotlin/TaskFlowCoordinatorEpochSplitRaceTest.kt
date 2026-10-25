package io.jarvis.mobile.agent.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Host-only: STOP between the epoch read and the active predicate must be observed. */
fun main() {
    val flow = TaskFlowCoordinator
    var assertions = 0
    fun assertCase(value: Boolean, reason: String) {
        check(value) { reason }
        assertions++
    }

    fun scenario(route: TaskFlowCoordinator.Route, pauseAtCheck: Int) {
        val epoch = AtomicLong(7L)
        val checks = AtomicInteger()
        val preflights = AtomicInteger()
        val dispatches = AtomicInteger()
        val verifications = AtomicInteger()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val worker = FutureTask {
            flow.run(
                request = TaskFlowCoordinator.Request(route, 7L),
                currentEpoch = { epoch.get() },
                isActive = {
                    if (checks.incrementAndGet() == pauseAtCheck) {
                        entered.countDown()
                        check(resume.await(5, TimeUnit.SECONDS)) { "Timed out at check $pauseAtCheck" }
                    }
                    true
                },
                preflight = { preflights.incrementAndGet(); TaskFlowCoordinator.Preflight.ALLOW },
                dispatch = { dispatches.incrementAndGet(); "receipt" },
                verify = {
                    verifications.incrementAndGet()
                    TaskFlowCoordinator.Evidence.CONFIRMED_BY_EXISTING_VERIFIER
                }
            )
        }
        val thread = Thread(worker, "epoch-split-$route-$pauseAtCheck")
        thread.start()
        try {
            assertCase(entered.await(5, TimeUnit.SECONDS), "Did not reach check $pauseAtCheck")
            epoch.incrementAndGet() // STOP after the first epoch read, before isActive returns.
            resume.countDown()
            val outcome = worker.get(5, TimeUnit.SECONDS)
            val stopped = outcome as? TaskFlowCoordinator.Outcome.Stopped
            assertCase(stopped?.reason == TaskFlowCoordinator.Stop.CANCELLED,
                "STOP during liveness check $pauseAtCheck was ignored: $outcome")
            val dispatched = pauseAtCheck >= 3
            assertCase(stopped?.dispatchMayHaveHappened == dispatched,
                "Incorrect dispatch uncertainty at check $pauseAtCheck: $outcome")
            assertCase(preflights.get() == if (pauseAtCheck == 1) 0 else 1,
                "Preflight ran after STOP at check $pauseAtCheck")
            assertCase(dispatches.get() == if (dispatched) 1 else 0,
                "Dispatch ran after STOP at check $pauseAtCheck")
            assertCase(verifications.get() == if (pauseAtCheck == 4) 1 else 0,
                "Verification ran after STOP at check $pauseAtCheck")
            val expectedStages = when (pauseAtCheck) {
                1 -> listOf(TaskFlowCoordinator.Stage.ROUTED)
                2 -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT)
                3 -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT,
                    TaskFlowCoordinator.Stage.DISPATCH)
                else -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT,
                    TaskFlowCoordinator.Stage.DISPATCH, TaskFlowCoordinator.Stage.EVIDENCE)
            }
            assertCase(stopped?.stages == expectedStages,
                "Stale stage advanced after STOP at check $pauseAtCheck: $outcome")
        } finally {
            resume.countDown()
            thread.join(5000)
            assertCase(!thread.isAlive, "Leaked worker at check $pauseAtCheck")
        }
    }

    repeat(10) {
        for (check in 1..4) {
            scenario(TaskFlowCoordinator.Route.LOCAL, check)
            scenario(TaskFlowCoordinator.Route.CONFIRMED_ACTION, check)
        }
    }
    println("TASK FLOW EPOCH SPLIT RACE JVM: PASS; assertions=$assertions; Android=NOT_RUN")
}
