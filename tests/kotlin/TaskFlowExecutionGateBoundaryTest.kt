package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentExecutionGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Host-only caller contract for the existing global execution gate and task flow.
 * The gate must be held until a paused dispatch/verification actually unwinds,
 * even after STOP or Lab opt-out. No Android authority or device is exercised.
 */
private enum class GatePause { DISPATCH, VERIFY }
private enum class GateInvalidation { STOP, OPT_OUT }

fun main() {
    var assertions = 0
    fun verify(ok: Boolean, message: String) {
        check(ok) { message }
        assertions++
    }
    val fullStages = listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT, TaskFlowCoordinator.Stage.DISPATCH,
        TaskFlowCoordinator.Stage.EVIDENCE, TaskFlowCoordinator.Stage.RESPONSE)

    fun cancellation(route: TaskFlowCoordinator.Route, pause: GatePause,
                     invalidation: GateInvalidation) {
        val epoch = AtomicLong(11L)
        val optedIn = AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val dispatches = AtomicInteger()
        val verifications = AtomicInteger()
        val receipt = Any()
        val task = FutureTask {
            check(AgentExecutionGate.tryAcquire()) { "Gate unavailable before worker" }
            try {
                TaskFlowCoordinator.run(
                    request = TaskFlowCoordinator.Request(route, 11L),
                    currentEpoch = epoch::get,
                    isActive = optedIn::get,
                    preflight = { TaskFlowCoordinator.Preflight.ALLOW },
                    dispatch = {
                        dispatches.incrementAndGet()
                        if (pause == GatePause.DISPATCH) {
                            entered.countDown()
                            check(resume.await(5, TimeUnit.SECONDS)) { "Dispatch timeout" }
                        }
                        receipt
                    },
                    verify = { value ->
                        check(value === receipt) { "Wrong receipt" }
                        verifications.incrementAndGet()
                        if (pause == GatePause.VERIFY) {
                            entered.countDown()
                            check(resume.await(5, TimeUnit.SECONDS)) { "Verify timeout" }
                        }
                        TaskFlowCoordinator.Evidence.UNVERIFIED
                    }
                )
            } finally {
                AgentExecutionGate.release()
            }
        }
        verify(!AgentExecutionGate.isBusy(), "Gate leaked from preceding scenario")
        val worker = Thread(task, "gate-$route-$pause-$invalidation")
        worker.start()
        try {
            verify(entered.await(5, TimeUnit.SECONDS), "Worker did not enter $pause")
            verify(AgentExecutionGate.isBusy(), "Gate released inside $pause")
            verify(!AgentExecutionGate.tryAcquire(), "Concurrent task acquired gate during $pause")
            when (invalidation) {
                GateInvalidation.STOP -> epoch.incrementAndGet()
                GateInvalidation.OPT_OUT -> optedIn.set(false)
            }
            verify(AgentExecutionGate.isBusy(), "Cancellation released gate before callback returned")
            verify(!AgentExecutionGate.tryAcquire(), "STOP/opt-out admitted overlapping work")
            resume.countDown()
            val stopped = task.get(5, TimeUnit.SECONDS) as? TaskFlowCoordinator.Outcome.Stopped
            verify(stopped?.reason == TaskFlowCoordinator.Stop.CANCELLED, "Stale task not cancelled")
            verify(stopped?.dispatchMayHaveHappened == true, "Lost dispatch uncertainty")
            val expected = if (pause == GatePause.DISPATCH)
                listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT, TaskFlowCoordinator.Stage.DISPATCH)
            else listOf(TaskFlowCoordinator.Stage.ROUTED, TaskFlowCoordinator.Stage.PREFLIGHT, TaskFlowCoordinator.Stage.DISPATCH, TaskFlowCoordinator.Stage.EVIDENCE)
            verify(stopped?.stages == expected, "Wrong cancellation stage")
            verify(dispatches.get() == 1, "Dispatch retried")
            verify(verifications.get() == if (pause == GatePause.VERIFY) 1 else 0,
                "Verifier retried or ran after cancellation")
        } finally {
            resume.countDown()
            worker.join(5000)
            verify(!worker.isAlive, "Worker leaked")
        }
        verify(!AgentExecutionGate.isBusy(), "Gate not released after cancelled task")
        verify(AgentExecutionGate.tryAcquire(), "Next task could not acquire gate")
        try {
            val delivered = TaskFlowCoordinator.run(
                request = TaskFlowCoordinator.Request(route, 12L),
                currentEpoch = { 12L },
                isActive = { true },
                preflight = { TaskFlowCoordinator.Preflight.ALLOW },
                dispatch = { receipt },
                verify = { TaskFlowCoordinator.Evidence.UNVERIFIED }
            ) as? TaskFlowCoordinator.Outcome.Delivered
            verify(delivered?.value === receipt, "Next task lost its receipt")
            verify(delivered?.stages == fullStages, "Next task inherited stale stages")
        } finally {
            AgentExecutionGate.release()
        }
        verify(!AgentExecutionGate.isBusy(), "Gate leaked after next task")
    }

    fun callbackFailure(route: TaskFlowCoordinator.Route, pause: GatePause) {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val dispatches = AtomicInteger()
        val verifications = AtomicInteger()
        val task = FutureTask {
            check(AgentExecutionGate.tryAcquire()) { "Gate unavailable before failure worker" }
            try {
                TaskFlowCoordinator.run(
                    request = TaskFlowCoordinator.Request(route, 21L),
                    currentEpoch = { 21L },
                    isActive = { true },
                    preflight = { TaskFlowCoordinator.Preflight.ALLOW },
                    dispatch = {
                        dispatches.incrementAndGet()
                        if (pause == GatePause.DISPATCH) {
                            entered.countDown()
                            check(resume.await(5, TimeUnit.SECONDS)) { "Failure dispatch timeout" }
                            error("expected-dispatch-failure")
                        }
                        "receipt"
                    },
                    verify = {
                        verifications.incrementAndGet()
                        entered.countDown()
                        check(resume.await(5, TimeUnit.SECONDS)) { "Failure verify timeout" }
                        error("expected-verify-failure")
                    }
                )
            } finally {
                AgentExecutionGate.release()
            }
        }
        verify(!AgentExecutionGate.isBusy(), "Gate leaked before failure test")
        val worker = Thread(task, "gate-failure-$route-$pause")
        worker.start()
        try {
            verify(entered.await(5, TimeUnit.SECONDS), "Failure callback did not start")
            verify(AgentExecutionGate.isBusy(), "Gate released during failing callback")
            verify(!AgentExecutionGate.tryAcquire(), "Concurrent task entered failing callback")
            resume.countDown()
            val cause = try {
                task.get(5, TimeUnit.SECONDS)
                null
            } catch (failure: ExecutionException) {
                failure.cause
            }
            val expected = if (pause == GatePause.DISPATCH)
                "expected-dispatch-failure" else "expected-verify-failure"
            verify(cause is IllegalStateException && cause.message == expected,
                "Failure swallowed or changed: $cause")
            verify(dispatches.get() == 1, "Failure retried dispatch")
            verify(verifications.get() == if (pause == GatePause.VERIFY) 1 else 0,
                "Failure retried verification")
        } finally {
            resume.countDown()
            worker.join(5000)
            verify(!worker.isAlive, "Failure worker leaked")
        }
        verify(!AgentExecutionGate.isBusy(), "Gate leaked after exception")
        verify(AgentExecutionGate.tryAcquire(), "Next task blocked after exception")
        AgentExecutionGate.release()
    }

    repeat(4) {
        for (route in TaskFlowCoordinator.Route.entries) {
            for (pause in GatePause.entries) {
                for (invalidation in GateInvalidation.entries) cancellation(route, pause, invalidation)
                callbackFailure(route, pause)
            }
        }
    }
    println("TASK FLOW EXECUTION GATE JVM: PASS; assertions=$assertions; Android=NOT_RUN")
}
