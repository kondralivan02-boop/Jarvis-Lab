package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--process-restart") {
        val remembered = args.getOrNull(1)?.toLongOrNull()
        check(remembered != null && remembered > 0L) { "remembered task id required" }
        check(TaskContext.current() == null) { "a new process has no live shadow task" }
        check(!TaskContext.authorityFor(remembered)) { "old task id restored authority" }
        val revived = TaskContext.Task(remembered, 0L, 1L, TaskContext.Stage.PUBLISHED)
        check(TaskContext.publish(revived, 0L) == null) { "revived task published a result" }
        check(!revived.authorityGranted) { "revived task granted authority" }
        val fresh = TaskContext.begin(0L)
        check(fresh.taskId > 0L && !fresh.authorityGranted && !TaskContext.authorityFor(fresh.taskId))
        check(!TaskContext.authorityFor(remembered)) { "fresh process restored the old id" }
        println("PROCESS_RESTART_NO_AUTHORITY")
        return
    }

    var checks = 0
    fun verify(condition: Boolean, description: String) {
        check(condition) { description }
        checks++
    }

    val first = TaskContext.begin(4)
    val second = TaskContext.begin(4)
    verify(first.taskId > 0L && second.taskId > 0L && first.taskId != second.taskId,
        "two requests get different task ids")
    verify(first.cancellationEpoch == 4L && second.cancellationEpoch == 4L &&
        first.taskId != first.cancellationEpoch && second.taskId != second.cancellationEpoch,
        "task id is allocated separately from the cancellation epoch")
    verify(first.requestGeneration != second.requestGeneration, "each request has its own generation")
    verify(!TaskContext.isFresh(first) && TaskContext.isFresh(second), "only the latest request stays fresh")
    verify(!first.authorityGranted && !TaskContext.authorityFor(first.taskId), "a task id is not a permission")

    val opened = TaskContext.begin(9)
    verify(TaskContext.advance(opened, TaskContext.Stage.INSPECTING) == null, "stages cannot be skipped")
    verify(TaskContext.current()?.taskId == opened.taskId &&
        TaskContext.current()?.stage == TaskContext.Stage.OPENED, "rejected advance keeps the same task")
    val queued = requireNotNull(TaskContext.advance(opened, TaskContext.Stage.QUEUED))
    val inspecting = requireNotNull(TaskContext.advance(queued, TaskContext.Stage.INSPECTING))
    val published = requireNotNull(TaskContext.publish(inspecting, 9))
    verify(opened.taskId == queued.taskId && queued.taskId == inspecting.taskId &&
        inspecting.taskId == published.taskId, "one request keeps its id across valid stages")
    verify(published.cancellationEpoch == opened.cancellationEpoch &&
        published.requestGeneration == opened.requestGeneration, "epoch and generation stay on the same task")
    verify(TaskContext.publish(published, 9) == null, "a second publish does not emit another result")
    verify(!published.authorityGranted && !TaskContext.authorityFor(published.taskId),
        "publishing a shadow result grants no Android authority")
    TaskContext.close(published)
    verify(TaskContext.current()?.stage == TaskContext.Stage.CLOSED && !TaskContext.isFresh(published),
        "close ends the task without leaving it publishable")

    val stale = TaskContext.begin(6)
    val staleInspecting = requireNotNull(
        TaskContext.advance(requireNotNull(TaskContext.advance(stale, TaskContext.Stage.QUEUED)), TaskContext.Stage.INSPECTING)
    )
    val replacement = TaskContext.begin(6)
    verify(TaskContext.publish(staleInspecting, 6) == null, "a stale callback does not publish")
    verify(TaskContext.current()?.taskId == replacement.taskId &&
        TaskContext.current()?.stage == TaskContext.Stage.OPENED, "a stale publish does not change the new task")
    verify(TaskContext.publish(staleInspecting.copy(stage = TaskContext.Stage.INSPECTING), 6) == null,
        "a copied stale inspection does not publish")

    val epochTask = TaskContext.begin(2)
    val epochInspecting = requireNotNull(
        TaskContext.advance(requireNotNull(TaskContext.advance(epochTask, TaskContext.Stage.QUEUED)), TaskContext.Stage.INSPECTING)
    )
    verify(TaskContext.publish(epochInspecting, 3) == null, "an epoch change does not publish")
    verify(TaskContext.current()?.stage == TaskContext.Stage.CANCELLED && !TaskContext.isFresh(epochInspecting),
        "an epoch change cancels the task")
    val stopTask = TaskContext.begin(11)
    val stopInspecting = requireNotNull(
        TaskContext.advance(requireNotNull(TaskContext.advance(stopTask, TaskContext.Stage.QUEUED)), TaskContext.Stage.INSPECTING)
    )
    TaskContext.cancel(stopTask)
    verify(TaskContext.publish(stopInspecting, 11) == null, "STOP cleanup rejects a late result")
    verify(!TaskContext.isFresh(stopInspecting) && !TaskContext.authorityFor(stopTask.taskId),
        "STOP cleanup stores no permission")

    data class Delivery(val task: TaskContext.Task, val active: () -> Boolean)
    val deliveries = mutableListOf<Delivery>()
    LocalBrainShadowObserver.install { _, task, active -> deliveries += Delivery(task, active) }
    LocalBrainShadowObserver.observe("первый", 5) { true }
    LocalBrainShadowObserver.observe("второй", 5) { true }
    verify(deliveries.size == 2 && deliveries[0].task.taskId != deliveries[1].task.taskId,
        "observer requests get different task ids for one epoch")
    verify(deliveries.all { it.task.cancellationEpoch == 5L && it.task.stage == TaskContext.Stage.QUEUED },
        "observer keeps the caller epoch and queues one stage")
    verify(!deliveries[0].active(), "an older observer callback is stale")
    verify(TaskContext.advance(deliveries[0].task, TaskContext.Stage.INSPECTING) == null,
        "a stale observer request cannot advance")
    verify(TaskContext.publish(deliveries[0].task.copy(stage = TaskContext.Stage.INSPECTING), 5) == null,
        "a stale observer callback does not publish")
    val live = deliveries[1].task
    val livePublished = requireNotNull(TaskContext.publish(
        requireNotNull(TaskContext.advance(live, TaskContext.Stage.INSPECTING)), 5
    ))
    verify(livePublished.taskId == live.taskId && !livePublished.authorityGranted,
        "the live observer request keeps its id and gains no authority")

    var reads = 0
    LocalBrainShadowObserver.install(null)
    LocalBrainShadowObserver.observe("домой", 5) { reads++; true }
    LocalBrainShadowObserver.observe("", 5) { reads++; true }
    LocalBrainShadowObserver.observe("а".repeat(129), 5) { reads++; true }
    verify(reads == 0 && TaskContext.current() == null, "shadow off opens no task and reads no command")

    val stopEpoch = AgentCommandCancellation.snapshot()
    var stopActive: (() -> Boolean)? = null
    var stopHeld: TaskContext.Task? = null
    LocalBrainShadowObserver.install { _, task, active ->
        stopHeld = task
        stopActive = active
    }
    LocalBrainShadowObserver.observe("остановись", stopEpoch) { AgentCommandCancellation.isActive(stopEpoch) }
    val held = requireNotNull(stopHeld)
    val heldInspecting = requireNotNull(TaskContext.advance(held, TaskContext.Stage.INSPECTING))
    AgentCommandCancellation.cancel()
    verify(stopActive?.invoke() == false, "STOP makes the in-flight shadow callback inactive")
    verify(!AgentCommandCancellation.isActive(stopEpoch), "STOP moves the real cancellation epoch")
    verify(TaskContext.publish(heldInspecting, AgentCommandCancellation.snapshot()) == null,
        "the new STOP epoch does not publish the old task")
    verify(!TaskContext.authorityFor(held.taskId), "STOP does not grant the neural path authority")

    val remembered = held.taskId
    TaskContext.invalidateAll()
    verify(TaskContext.current() == null, "in-process cleanup drops the live task")
    verify(!TaskContext.authorityFor(remembered), "cleanup does not keep a permission for the old id")
    val forged = TaskContext.Task(remembered, 0L, 1L, TaskContext.Stage.PUBLISHED)
    verify(TaskContext.publish(forged, 0L) == null && !forged.authorityGranted,
        "a forged task id cannot restore permission in this process")


    // Reproduce queue overflow with a real ThreadPoolExecutor, not a mocked
    // "rejection". The third pending shadow request must be cancelled.
    val enteredWorker = java.util.concurrent.CountDownLatch(1)
    val allowFinish = java.util.concurrent.CountDownLatch(1)
    val saturatedExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 10L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(1),
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    )
    try {
        val runningTask = requireNotNull(TaskContext.advance(TaskContext.begin(21L), TaskContext.Stage.QUEUED))
        verify(ShadowTaskQueue.submit(saturatedExecutor, runningTask) {
            enteredWorker.countDown()
            check(allowFinish.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }, "first task admitted")
        verify(enteredWorker.await(5, java.util.concurrent.TimeUnit.SECONDS), "worker entered")
        val waitingTask = requireNotNull(TaskContext.advance(TaskContext.begin(21L), TaskContext.Stage.QUEUED))
        verify(ShadowTaskQueue.submit(saturatedExecutor, waitingTask) { }, "second task occupies pending slot")
        val overflowTask = requireNotNull(TaskContext.advance(TaskContext.begin(21L), TaskContext.Stage.QUEUED))
        verify(!ShadowTaskQueue.submit(saturatedExecutor, overflowTask) {
            error("rejected work must not run")
        }, "third task rejected on full bounded queue")
        verify(TaskContext.current()?.stage == TaskContext.Stage.CANCELLED &&
            !TaskContext.isFresh(overflowTask),
            "rejected shadow task is explicitly cancelled")
        verify(!overflowTask.authorityGranted && !TaskContext.authorityFor(overflowTask.taskId),
            "queue overflow cannot issue Android authority")
    } finally {
        allowFinish.countDown()
        saturatedExecutor.shutdown()
        if (!saturatedExecutor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
            saturatedExecutor.shutdownNow()
            check(saturatedExecutor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    println("TaskContextV0: $checks/$checks PASS")
}
