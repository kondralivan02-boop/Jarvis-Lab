package io.jarvis.mobile.agent.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Host-only, barrier-controlled races against the real TaskFlowCoordinator. */
private enum class Pause { PREFLIGHT, DISPATCH, VERIFY }
private enum class Invalidate { STOP, OPT_OUT_AND_IN }

fun main() {
    val flow = TaskFlowCoordinator
    var assertions = 0
    fun verify(ok: Boolean, message: String) {
        check(ok) { message }
        assertions++
    }

    fun scenario(route: TaskFlowCoordinator.Route, pauseAt: Pause, invalidate: Invalidate,
                 preflightDecision: TaskFlowCoordinator.Preflight = TaskFlowCoordinator.Preflight.ALLOW) {
        val epoch = AtomicLong(7L)
        val generation = AtomicLong(3L)
        val optedIn = AtomicBoolean(true)
        val capturedGeneration = generation.get()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val dispatches = AtomicInteger()
        val verifications = AtomicInteger()
        fun barrier(at: Pause) {
            if (at == pauseAt) {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS)) { "Timed out waiting at $at" }
            }
        }
        val task = FutureTask {
            flow.run(
                request = TaskFlowCoordinator.Request(route, 7L),
                currentEpoch = { epoch.get() },
                isActive = { optedIn.get() && generation.get() == capturedGeneration },
                preflight = { barrier(Pause.PREFLIGHT); preflightDecision },
                dispatch = { dispatches.incrementAndGet(); barrier(Pause.DISPATCH); "receipt" },
                verify = { verifications.incrementAndGet(); barrier(Pause.VERIFY)
                    TaskFlowCoordinator.Evidence.CONFIRMED_BY_EXISTING_VERIFIER }
            )
        }
        val worker = Thread(task, "task-flow-contract-$route-$pauseAt")
        worker.start()
        try {
            verify(entered.await(5, TimeUnit.SECONDS), "Did not enter $pauseAt")
            when (invalidate) {
                Invalidate.STOP -> epoch.incrementAndGet()
                Invalidate.OPT_OUT_AND_IN -> {
                    optedIn.set(false)
                    generation.incrementAndGet()
                    optedIn.set(true)
                    generation.incrementAndGet()
                }
            }
            val result = try {
                resume.countDown()
                task.get(5, TimeUnit.SECONDS)
            } finally {
                resume.countDown()
            }
            val stopped = result as? TaskFlowCoordinator.Outcome.Stopped
            verify(stopped?.reason == TaskFlowCoordinator.Stop.CANCELLED,
                "$route/$pauseAt/$invalidate must cancel")
            val dispatched = pauseAt != Pause.PREFLIGHT
            verify(stopped?.dispatchMayHaveHappened == dispatched,
                "$route/$pauseAt/$invalidate dispatch receipt misclassified")
            val expectedStages = when (pauseAt) {
                Pause.PREFLIGHT -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT)
                Pause.DISPATCH -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT,
                    TaskFlowCoordinator.Stage.DISPATCH)
                Pause.VERIFY -> listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT,
                    TaskFlowCoordinator.Stage.DISPATCH, TaskFlowCoordinator.Stage.EVIDENCE)
            }
            verify(stopped?.stages == expectedStages,
                "$route/$pauseAt/$invalidate must not reach RESPONSE")
            verify(dispatches.get() == if (dispatched) 1 else 0,
                "$route/$pauseAt/$invalidate dispatched unexpectedly or retried")
            verify(verifications.get() == if (pauseAt == Pause.VERIFY) 1 else 0,
                "$route/$pauseAt/$invalidate verifier ran unexpectedly or retried")
        } finally {
            resume.countDown()
            worker.join(5000)
            verify(!worker.isAlive, "Leaked worker for $route/$pauseAt")
        }
    }

    repeat(5) {
        scenario(TaskFlowCoordinator.Route.CONFIRMED_ACTION, Pause.PREFLIGHT, Invalidate.STOP)
        scenario(TaskFlowCoordinator.Route.PLANNER, Pause.DISPATCH, Invalidate.STOP)
        scenario(TaskFlowCoordinator.Route.LOCAL, Pause.DISPATCH, Invalidate.OPT_OUT_AND_IN)
        scenario(TaskFlowCoordinator.Route.LOCAL, Pause.VERIFY, Invalidate.OPT_OUT_AND_IN)
        scenario(TaskFlowCoordinator.Route.PLANNER, Pause.VERIFY, Invalidate.STOP)
        // STOP/opt-out during a denied or confirmation-required preflight must
        // not return a stale BLOCKED/WAITING_CONFIRMATION status to the caller.
        scenario(TaskFlowCoordinator.Route.LOCAL, Pause.PREFLIGHT, Invalidate.STOP,
            TaskFlowCoordinator.Preflight.BLOCK)
        scenario(TaskFlowCoordinator.Route.CONFIRMED_ACTION, Pause.PREFLIGHT, Invalidate.OPT_OUT_AND_IN,
            TaskFlowCoordinator.Preflight.AWAIT_CONFIRMATION)
    }
    println("TASK FLOW CONCURRENT CANCELLATION JVM: PASS; assertions=$assertions; Android=NOT_RUN")
}
