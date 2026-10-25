package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Deterministic host schedule: STOP/new task between stale preflight and task CAS. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, reason: String) { check(ok) { reason }; checks++ }

    data class Delivery(val text: String, val task: TaskContext.Task, val active: () -> Boolean)
    val deliveries = CopyOnWriteArrayList<Delivery>()
    LocalBrainShadowObserver.install { text, task, active -> deliveries += Delivery(text, task, active) }
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val oldEpoch = AgentCommandCancellation.snapshot()
    AgentCommandCancellation.pauseOneCheck("stale-preflight", entered, release)
    val worker = Thread({
        LocalBrainShadowObserver.observe("obsolete", oldEpoch) { true }
    }, "stale-preflight")
    worker.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "Stale preflight did not pause")
        AgentCommandCancellation.cancel()
        val freshEpoch = AgentCommandCancellation.snapshot()
        LocalBrainShadowObserver.observe("current", freshEpoch) { true }
        verify(deliveries.size == 1 && deliveries.single().text == "current", "Fresh task was not admitted")
        val fresh = deliveries.single()
        val meaning = TaskContext.beginMeaning(fresh.task,
            TaskContext.Meaning(conditions = listOf("user confirmation")),
            TaskContext.Turn("fresh-user", TaskContext.Origin.USER_TURN), freshEpoch)
        verify(meaning != null, "Fresh task did not preserve meaning")
        release.countDown()
        worker.join(5000)
        verify(!worker.isAlive, "Stale worker leaked")
        verify(deliveries.size == 1, "Stale request was delivered")
        verify(TaskContext.current()?.taskId == fresh.task.taskId, "Stale preflight replaced the newer task")
        verify(TaskContext.currentMeaningIfFresh(freshEpoch) == meaning, "Stale preflight erased fresh meaning")
        verify(fresh.active(), "Fresh callback was invalidated")
        verify(!fresh.task.authorityGranted && !TaskContext.authorityFor(fresh.task.taskId),
            "Shadow task granted Android authority")
    } finally {
        release.countDown()
        worker.join(5000)
        LocalBrainShadowObserver.install(null)
    }
    verify(TaskContext.current() == null, "Observer cleanup left a task")
    println("LOCALBRAIN SHADOW PRECHECK RACE JVM: $checks/$checks PASS; Android=NOT_RUN")
}
