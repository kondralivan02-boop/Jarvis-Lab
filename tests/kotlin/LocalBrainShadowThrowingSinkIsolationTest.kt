package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A failing optional sink must cancel only its own task, never nested or newer shadow work. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }
    data class Delivery(val task: TaskContext.Task, val active: () -> Boolean)
    fun reset() = LocalBrainShadowObserver.install(null)

    // A synchronous nested observation survives the older sink throwing.
    var outer: Delivery? = null
    var inner: Delivery? = null
    reset()
    LocalBrainShadowObserver.install { text, task, active ->
        if (text == "outer") {
            outer = Delivery(task, active)
            LocalBrainShadowObserver.observe("inner", AgentCommandCancellation.snapshot()) { true }
            error("outer sink failed after nested observation")
        } else inner = Delivery(task, active)
    }
    LocalBrainShadowObserver.observe("outer", AgentCommandCancellation.snapshot()) { true }
    verify(outer != null && inner != null, "Nested delivery was lost after sink failure")
    verify(!outer!!.active(), "Throwing outer callback remained active")
    verify(inner!!.active(), "Throwing outer sink cancelled nested task")
    verify(TaskContext.isFresh(inner!!.task), "Nested task lost freshness")
    verify(TaskContext.current()?.taskId == inner!!.task.taskId, "Nested task was replaced")
    reset()
    verify(!inner!!.active(), "Nested callback survived uninstall")

    // Reinstalling the same sink from a throwing callback must not retire its successor.
    var old: Delivery? = null
    var replacement: Delivery? = null
    lateinit var sink: LocalBrainShadowObserver.Sink
    sink = LocalBrainShadowObserver.Sink { text, task, active ->
        if (text == "old") {
            old = Delivery(task, active)
            LocalBrainShadowObserver.install(sink)
            LocalBrainShadowObserver.observe("replacement", AgentCommandCancellation.snapshot()) { true }
            error("old sink failed after replacement")
        } else replacement = Delivery(task, active)
    }
    LocalBrainShadowObserver.install(sink)
    LocalBrainShadowObserver.observe("old", AgentCommandCancellation.snapshot()) { true }
    verify(old != null && replacement != null, "Same-sink replacement was not delivered")
    verify(!old!!.active(), "Old registration callback survived replacement")
    verify(replacement!!.active(), "Old sink failure cancelled new registration")
    verify(TaskContext.isFresh(replacement!!.task), "Replacement task was cancelled")
    reset()

    // STOP inside a failing sink must not invalidate the subsequent epoch's task.
    var stopped: Delivery? = null
    var afterStop: Delivery? = null
    LocalBrainShadowObserver.install { text, task, active ->
        if (text == "before-stop") {
            stopped = Delivery(task, active)
            AgentCommandCancellation.cancel()
            LocalBrainShadowObserver.observe("after-stop", AgentCommandCancellation.snapshot()) { true }
            error("stopped sink failed")
        } else afterStop = Delivery(task, active)
    }
    LocalBrainShadowObserver.observe("before-stop", AgentCommandCancellation.snapshot()) { true }
    verify(stopped != null && afterStop != null, "New STOP epoch task was not delivered")
    verify(!stopped!!.active(), "Pre-STOP callback remained active")
    verify(afterStop!!.active(), "Pre-STOP sink failure cancelled post-STOP task")
    verify(TaskContext.isFresh(afterStop!!.task), "Post-STOP task lost freshness")
    reset()

    // A concurrently admitted task must survive the older sink failing on another thread.
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>(null)
    var concurrent: Delivery? = null
    LocalBrainShadowObserver.install { text, task, active ->
        if (text == "slow") {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "SINK_RELEASE_TIMEOUT" }
            error("old sink failed after newer admission")
        } else concurrent = Delivery(task, active)
    }
    val worker = Thread({
        try { LocalBrainShadowObserver.observe("slow", AgentCommandCancellation.snapshot()) { true } }
        catch (t: Throwable) { failure.set(t) }
    }, "shadow-throwing-sink")
    worker.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "Slow sink did not enter")
        LocalBrainShadowObserver.observe("newer", AgentCommandCancellation.snapshot()) { true }
        verify(concurrent != null, "Concurrent newer task was not delivered")
        release.countDown()
        worker.join(5000)
        verify(!worker.isAlive, "Throwing sink worker leaked")
        verify(failure.get() == null, "Sink exception escaped observer: ${failure.get()}")
        verify(concurrent!!.active(), "Older throwing sink cancelled newer callback")
        verify(TaskContext.isFresh(concurrent!!.task), "Newer task was cancelled")
        verify(TaskContext.current()?.taskId == concurrent!!.task.taskId, "Newer task was replaced")
    } finally {
        release.countDown()
        worker.join(5000)
        reset()
    }

    // Without a successor, a throwing sink must cancel its own queued task.
    LocalBrainShadowObserver.install { _, _, _ -> error("isolated failure") }
    LocalBrainShadowObserver.observe("alone", AgentCommandCancellation.snapshot()) { true }
    verify(TaskContext.current()?.stage == TaskContext.Stage.CANCELLED,
        "Unreplaced throwing sink left an active task")
    reset()
    println("LOCALBRAIN SHADOW THROWING SINK ISOLATION JVM: $checks/$checks PASS; Android=NOT_RUN")
}
