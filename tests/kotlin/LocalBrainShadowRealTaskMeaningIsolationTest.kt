package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Integration contract using production TaskContext, not the simplified shadow-install fixture.
 * A failed or cancelled shadow delivery must not erase a successor's structured meaning.
 * No Android authority, routing, CELL writes, or model execution is involved.
 */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, reason: String) { check(ok) { reason }; checks++ }
    data class Delivery(val task: TaskContext.Task, val active: () -> Boolean)
    fun meaning(task: TaskContext.Task, epoch: Long, id: String): TaskContext.MeaningSnapshot =
        requireNotNull(TaskContext.beginMeaning(task,
            TaskContext.Meaning(conditions = listOf("screen must remain unlocked"),
                negations = setOf("never execute")),
            TaskContext.Turn(id, TaskContext.Origin.USER_TURN), epoch))
    fun assertCurrent(delivery: Delivery, snapshot: TaskContext.MeaningSnapshot, epoch: Long) {
        verify(TaskContext.current()?.taskId == delivery.task.taskId,
            "Newer task was replaced by stale cleanup")
        verify(TaskContext.isFresh(delivery.task) && delivery.active(),
            "Newer callback lost freshness")
        verify(TaskContext.currentMeaningIfFresh(epoch)?.token == snapshot.token,
            "Newer meaning was erased by stale cleanup")
        verify(TaskContext.meaning(snapshot.token, epoch)?.meaning?.negations == setOf("never execute"),
            "Newer meaning constraints changed")
        verify(!delivery.task.authorityGranted && !TaskContext.authorityFor(delivery.task.taskId),
            "Shadow task acquired Android authority")
    }

    // A reentrant sink creates and annotates a newer task before the outer sink throws.
    val firstEpoch = AgentCommandCancellation.snapshot()
    var outer: Delivery? = null
    var inner: Delivery? = null
    var innerMeaning: TaskContext.MeaningSnapshot? = null
    LocalBrainShadowObserver.install { text, task, active ->
        if (text == "outer") {
            outer = Delivery(task, active)
            LocalBrainShadowObserver.observe("inner", firstEpoch) { true }
            error("outer sink failed after successor admission")
        } else {
            inner = Delivery(task, active)
            innerMeaning = meaning(task, firstEpoch, "nested-user")
        }
    }
    LocalBrainShadowObserver.observe("outer", firstEpoch) { true }
    verify(outer != null && inner != null && innerMeaning != null, "Nested delivery failed")
    verify(!outer!!.active() && !TaskContext.isFresh(outer!!.task),
        "Superseded outer callback remained active")
    assertCurrent(inner!!, innerMeaning!!, firstEpoch)
    verify(TaskContext.beginMeaning(outer!!.task, TaskContext.Meaning(),
        TaskContext.Turn("stale", TaskContext.Origin.USER_TURN), firstEpoch) == null,
        "Superseded outer task accepted new meaning")

    // STOP and a throwing old sink run concurrently; the new epoch's meaning must survive.
    LocalBrainShadowObserver.install(null)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>(null)
    val old = AtomicReference<Delivery?>(null)
    val newer = AtomicReference<Delivery?>(null)
    val newerMeaning = AtomicReference<TaskContext.MeaningSnapshot?>(null)
    val staleEpoch = AgentCommandCancellation.snapshot()
    LocalBrainShadowObserver.install { text, task, active ->
        if (text == "slow") {
            old.set(Delivery(task, active))
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "OLD_SINK_RELEASE_TIMEOUT" }
            error("old sink failed after STOP")
        } else {
            newer.set(Delivery(task, active))
            newerMeaning.set(meaning(task, AgentCommandCancellation.snapshot(), "new-epoch-user"))
        }
    }
    val worker = Thread({
        try { LocalBrainShadowObserver.observe("slow", staleEpoch) { true } }
        catch (t: Throwable) { failure.set(t) }
    }, "shadow-real-task-stale-sink")
    worker.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "Old sink did not enter")
        val stoppedEpoch = AgentCommandCancellation.cancel()
        verify(stoppedEpoch != staleEpoch, "STOP did not advance epoch")
        LocalBrainShadowObserver.observe("fresh", stoppedEpoch) { true }
        verify(newer.get() != null && newerMeaning.get() != null,
            "New epoch's task and meaning were not delivered")
        release.countDown()
        worker.join(5000)
        verify(!worker.isAlive && failure.get() == null,
            "Old sink thread leaked or exception escaped: ${failure.get()}")
        verify(old.get() != null && !old.get()!!.active(),
            "Pre-STOP callback remained active")
        assertCurrent(newer.get()!!, newerMeaning.get()!!, stoppedEpoch)
        verify(TaskContext.meaning(newerMeaning.get()!!.token, staleEpoch) == null,
            "New epoch meaning was readable under a stale STOP epoch")
        TaskContext.cancel(old.get()!!.task)
        assertCurrent(newer.get()!!, newerMeaning.get()!!, stoppedEpoch)
    } finally {
        release.countDown()
        worker.join(5000)
        LocalBrainShadowObserver.install(null)
    }
    verify(TaskContext.current() == null &&
        TaskContext.currentMeaningIfFresh(AgentCommandCancellation.snapshot()) == null,
        "Uninstall retained task or meaning")
    verify(newer.get() != null && !newer.get()!!.active(),
        "Uninstall retained a live callback")
    println("LOCALBRAIN SHADOW REAL TASK MEANING ISOLATION JVM: $checks/$checks PASS; Android=NOT_RUN")
}
