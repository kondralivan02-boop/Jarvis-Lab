package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A stale observe admission must not evict a task created after sink replacement. */
fun main() {
    var checks = 0
    fun verify(condition: Boolean, message: String) { check(condition) { message }; checks++ }
    for (reuseSink in listOf(false, true)) {
        val epoch = AgentCommandCancellation.snapshot()
        val oldSink = LocalBrainShadowObserver.Sink { _, _, _ -> }
        val newSink = if (reuseSink) oldSink else LocalBrainShadowObserver.Sink { _, _, _ -> }
        LocalBrainShadowObserver.install(oldSink)

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val installerStarted = CountDownLatch(1)
        val installerDone = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val newTask = AtomicReference<TaskContext.Task?>(null)
        TaskContext.pauseNextBegin(entered, release)
        val observing = Thread({
            try { LocalBrainShadowObserver.observe("old shadow", epoch) { true } }
            catch (t: Throwable) { failure.compareAndSet(null, t) }
        }, "old-shadow-observe")
        val installing = Thread({
            installerStarted.countDown()
            try {
                LocalBrainShadowObserver.install(newSink)
                newTask.set(TaskContext.beginIfActive(epoch))
            } catch (t: Throwable) { failure.compareAndSet(null, t) }
            finally { installerDone.countDown() }
        }, "new-shadow-install")

        observing.start()
        try {
            verify(entered.await(5, TimeUnit.SECONDS), "Old observe did not pause at task admission")
            installing.start()
            verify(installerStarted.await(5, TimeUnit.SECONDS), "Replacement install did not start")
            // Without the admission lock, the replacement can finish before the old begin.
            val overtookAdmission = installerDone.await(300, TimeUnit.MILLISECONDS)
            release.countDown()
            observing.join(5000)
            installing.join(5000)
            verify(!observing.isAlive && !installing.isAlive, "Workers did not finish")
            verify(failure.get() == null, "Worker failed: ${failure.get()}")
            verify(!overtookAdmission, "Replacement overtook old admission (reuseSink=$reuseSink)")
            val newer = newTask.get()
            verify(newer != null, "Replacement install did not open a new task")
            verify(TaskContext.isFresh(newer!!), "Old observe superseded new task (reuseSink=$reuseSink)")
            verify(TaskContext.current()?.taskId == newer.taskId, "New task is not current")
        } finally {
            release.countDown()
            observing.join(5000)
            if (installing.state != Thread.State.NEW) installing.join(5000)
            LocalBrainShadowObserver.install(null)
        }
    }
    println("LOCALBRAIN SHADOW ADMISSION/INSTALL JVM: $checks/$checks PASS; Android=NOT_RUN")
}
