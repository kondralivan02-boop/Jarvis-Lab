package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Host contract: a shadow callback must honor the real STOP epoch, even if its caller predicate is faulty. */
fun main() {
    var checks = 0
    fun verify(condition: Boolean, message: String) {
        check(condition) { message }
        checks++
    }

    data class Delivery(val task: TaskContext.Task, val active: () -> Boolean)
    val deliveries = mutableListOf<Delivery>()
    LocalBrainShadowObserver.install { _, task, active -> deliveries += Delivery(task, active) }

    val initialEpoch = AgentCommandCancellation.snapshot()
    LocalBrainShadowObserver.observe("shadow-only", initialEpoch) { true }
    verify(deliveries.size == 1, "Fresh shadow request should be admitted")
    val first = deliveries.single()
    verify(first.active(), "Fresh shadow callback should be active")
    verify(!first.task.authorityGranted && !TaskContext.authorityFor(first.task.taskId),
        "Shadow task must not confer Android authority")

    AgentCommandCancellation.cancel()
    verify(!first.active(), "STOP must invalidate callback even if caller active() incorrectly returns true")
    verify(TaskContext.publish(first.task.copy(stage = TaskContext.Stage.INSPECTING), initialEpoch) == null,
        "STOP must not publish stale shadow data")

    LocalBrainShadowObserver.observe("replayed", initialEpoch) { true }
    verify(deliveries.size == 1, "Captured STOP epoch must not enqueue a new shadow task")

    val freshEpoch = AgentCommandCancellation.snapshot()
    LocalBrainShadowObserver.observe("fresh-after-stop", freshEpoch) { true }
    verify(deliveries.size == 2, "New epoch should allow a new read-only shadow task")
    val fresh = deliveries.last()
    verify(fresh.active(), "New epoch callback should be active")
    verify(!first.active(), "Old callback must remain invalid after next epoch")

    val entered = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val worker = FutureTask {
        entered.countDown()
        check(resume.await(5, TimeUnit.SECONDS))
        fresh.active()
    }
    val thread = Thread(worker, "shadow-stop-callback")
    thread.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "Worker did not enter")
        AgentCommandCancellation.cancel()
        resume.countDown()
        verify(!worker.get(5, TimeUnit.SECONDS), "STOP before callback must reject it")
    } finally {
        resume.countDown()
        thread.join(5000)
        verify(!thread.isAlive, "Callback worker leaked")
    }

    // A caller can block inside its own active predicate. STOP while it is
    // blocked must prevent enqueue even when that predicate later says true.
    val beforeAdmission = deliveries.size
    val inPredicate = CountDownLatch(1)
    val releasePredicate = CountDownLatch(1)
    val epochDuringAdmission = AgentCommandCancellation.snapshot()
    val admission = FutureTask {
        LocalBrainShadowObserver.observe("late-admission", epochDuringAdmission) {
            inPredicate.countDown()
            check(releasePredicate.await(5, TimeUnit.SECONDS))
            true
        }
    }
    val admissionThread = Thread(admission, "shadow-stop-admission")
    admissionThread.start()
    try {
        verify(inPredicate.await(5, TimeUnit.SECONDS), "Admission predicate did not enter")
        AgentCommandCancellation.cancel()
        releasePredicate.countDown()
        admission.get(5, TimeUnit.SECONDS)
        verify(deliveries.size == beforeAdmission,
            "STOP during caller predicate must prevent stale enqueue")
    } finally {
        releasePredicate.countDown()
        admissionThread.join(5000)
        verify(!admissionThread.isAlive, "Admission worker leaked")
    }

    LocalBrainShadowObserver.install(null)
    verify(!fresh.active(), "Observer removal must invalidate its previous callback")
    verify(TaskContext.current() == null, "Observer removal must drop shadow task")
    println("LOCALBRAIN SHADOW STOP JVM: $checks/$checks PASS; Android=NOT_RUN")
}
