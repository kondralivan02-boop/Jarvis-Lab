package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A caller's admission predicate is external code and may reenter or block. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, why: String) { check(ok) { why }; checks++ }
    data class Delivery(val text: String, val task: TaskContext.Task, val active: () -> Boolean)
    val deliveries = CopyOnWriteArrayList<Delivery>()
    val sink = LocalBrainShadowObserver.Sink { text, task, active ->
        deliveries += Delivery(text, task, active)
    }
    fun reset() {
        LocalBrainShadowObserver.install(null)
        deliveries.clear()
    }

    // The outer task has already been opened when its predicate creates a newer one.
    reset()
    LocalBrainShadowObserver.install(sink)
    val epoch = AgentCommandCancellation.snapshot()
    LocalBrainShadowObserver.observe("outer", epoch) {
        LocalBrainShadowObserver.observe("inner", epoch) { true }
        true
    }
    verify(deliveries.map { it.text } == listOf("inner"), "Superseded outer task was delivered")
    val inner = deliveries.single()
    verify(TaskContext.current()?.taskId == inner.task.taskId, "Outer task replaced nested task")
    verify(inner.active(), "Nested callback was rejected")
    reset()
    verify(!inner.active(), "Nested callback survived uninstall")

    // Reinstalling even the same sink from the predicate retires the outer registration.
    LocalBrainShadowObserver.install(sink)
    LocalBrainShadowObserver.observe("old-registration", AgentCommandCancellation.snapshot()) {
        LocalBrainShadowObserver.install(sink)
        LocalBrainShadowObserver.observe("new-registration", AgentCommandCancellation.snapshot()) { true }
        true
    }
    verify(deliveries.map { it.text } == listOf("new-registration"),
        "Old registration enqueued after reentrant reinstall")
    val replacement = deliveries.single()
    verify(TaskContext.isFresh(replacement.task), "Old task cancelled new registration task")
    verify(replacement.active(), "Replacement callback is inactive")
    reset()
    verify(!replacement.active(), "Replacement callback survived uninstall")

    // A STOP inside external code must not let the earlier epoch cancel the new one.
    LocalBrainShadowObserver.install(sink)
    val stoppedEpoch = AgentCommandCancellation.snapshot()
    LocalBrainShadowObserver.observe("pre-stop", stoppedEpoch) {
        AgentCommandCancellation.cancel()
        LocalBrainShadowObserver.observe("post-stop", AgentCommandCancellation.snapshot()) { true }
        true
    }
    verify(deliveries.map { it.text } == listOf("post-stop"),
        "Old STOP epoch was delivered or new epoch was lost")
    val afterStop = deliveries.single()
    verify(TaskContext.isFresh(afterStop.task), "Old epoch cancelled new epoch task")
    verify(afterStop.active(), "New epoch callback was rejected")
    LocalBrainShadowObserver.observe("replay", stoppedEpoch) { true }
    verify(deliveries.size == 1, "Replayed epoch delivered after STOP")
    reset()

    // A failing predicate must not roll back a newer nested task.
    LocalBrainShadowObserver.install(sink)
    LocalBrainShadowObserver.observe("throwing-outer", AgentCommandCancellation.snapshot()) {
        LocalBrainShadowObserver.observe("survivor", AgentCommandCancellation.snapshot()) { true }
        error("predicate failed after nested admission")
    }
    verify(deliveries.map { it.text } == listOf("survivor"),
        "Exception cancelled nested work or delivered stale outer work")
    val survivor = deliveries.single()
    verify(TaskContext.isFresh(survivor.task), "Exception invalidated newer task")
    verify(survivor.active(), "Nested callback is inactive after outer exception")
    reset()

    // A concurrent newer observation can progress while the old predicate is blocked.
    LocalBrainShadowObserver.install(sink)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>(null)
    val worker = Thread({
        try {
            LocalBrainShadowObserver.observe("slow-outer", AgentCommandCancellation.snapshot()) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "PREDICATE_RELEASE_TIMEOUT" }
                true
            }
        } catch (t: Throwable) { failure.set(t) }
    }, "shadow-admission-reentrancy")
    worker.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "Slow predicate was not entered")
        LocalBrainShadowObserver.observe("fast-inner", AgentCommandCancellation.snapshot()) { true }
        verify(deliveries.map { it.text } == listOf("fast-inner"),
            "New observation was blocked by external predicate")
        release.countDown()
        worker.join(5000)
        verify(!worker.isAlive, "Slow observer worker leaked")
        verify(failure.get() == null, "Slow observer worker failed: ${failure.get()}")
        verify(deliveries.map { it.text } == listOf("fast-inner"),
            "Old observation delivered after newer task")
        val fast = deliveries.single()
        verify(TaskContext.isFresh(fast.task), "Old observer cancelled concurrent newer task")
        verify(fast.active(), "Concurrent newer callback was rejected")
    } finally {
        release.countDown()
        worker.join(5000)
        reset()
    }

    println("LOCALBRAIN SHADOW ADMISSION REENTRANCY JVM: $checks/$checks PASS; Android=NOT_RUN")
}
