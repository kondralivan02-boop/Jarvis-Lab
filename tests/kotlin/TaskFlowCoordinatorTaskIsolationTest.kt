package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.runtime.TaskFlowCoordinator as Flow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Host-only contract: independent invocations must not share stages, receipts,
 * or cancellation state. No Android action, device observation or authority is
 * exercised; the caller's real AgentExecutionGate is outside this fixture.
 */
fun main() {
    val full = listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH,
        Flow.Stage.EVIDENCE, Flow.Stage.RESPONSE)
    val interrupted = listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH)
    var checks = 0
    fun verify(ok: Boolean, why: String) { check(ok) { why }; checks++ }

    repeat(10) { iteration ->
        for (cancelledRoute in Flow.Route.entries) {
            for (healthyRoute in Flow.Route.entries) {
                val epochA = AtomicLong(41L)
                val epochB = AtomicLong(42L)
                val dispatchA = AtomicInteger()
                val dispatchB = AtomicInteger()
                val verifyA = AtomicInteger()
                val verifyB = AtomicInteger()
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val receiptA = Any()
                val receiptB = Any()
                val interruptedTask = FutureTask {
                    Flow.run(
                        request = Flow.Request(cancelledRoute, 41L),
                        currentEpoch = epochA::get,
                        isActive = { true },
                        preflight = { Flow.Preflight.ALLOW },
                        dispatch = {
                            dispatchA.incrementAndGet()
                            entered.countDown()
                            check(release.await(5, TimeUnit.SECONDS)) { "Cancelled task timed out" }
                            receiptA
                        },
                        verify = { verifyA.incrementAndGet(); Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER }
                    )
                }
                val thread = Thread(interruptedTask, "flow-isolation-${iteration}")
                thread.start()
                try {
                    verify(entered.await(5, TimeUnit.SECONDS), "Cancelled task did not dispatch")
                    epochA.incrementAndGet() // STOP only the paused invocation.
                    val healthy = Flow.run(
                        request = Flow.Request(healthyRoute, 42L),
                        currentEpoch = epochB::get,
                        isActive = { true },
                        preflight = { Flow.Preflight.ALLOW },
                        dispatch = { dispatchB.incrementAndGet(); receiptB },
                        verify = { value ->
                            verifyB.incrementAndGet()
                            verify(value === receiptB, "Healthy verifier received another task's receipt")
                            Flow.Evidence.UNVERIFIED
                        }
                    ) as? Flow.Outcome.Delivered
                    verify(healthy?.value === receiptB, "Healthy receipt changed")
                    verify(healthy?.evidence == Flow.Evidence.UNVERIFIED, "Healthy evidence changed")
                    verify(healthy?.stages == full, "Healthy stage history contaminated")
                    verify(dispatchB.get() == 1 && verifyB.get() == 1, "Healthy callbacks retried")
                    release.countDown()
                    val stopped = interruptedTask.get(5, TimeUnit.SECONDS) as? Flow.Outcome.Stopped
                    verify(stopped?.reason == Flow.Stop.CANCELLED, "STOP did not cancel paused task")
                    verify(stopped?.dispatchMayHaveHappened == true, "Lost dispatch uncertainty")
                    verify(stopped?.stages == interrupted, "Cancelled stages contaminated")
                    verify(dispatchA.get() == 1 && verifyA.get() == 0, "Cancelled callbacks retried")
                    verify(epochB.get() == 42L, "Healthy task's epoch was mutated")
                } finally {
                    release.countDown()
                    thread.join(5000)
                    verify(!thread.isAlive, "Worker leaked")
                }
            }
        }
    }
    println("TASK FLOW TASK ISOLATION JVM: PASS; checks=${checks}; Android=NOT_RUN")
}
