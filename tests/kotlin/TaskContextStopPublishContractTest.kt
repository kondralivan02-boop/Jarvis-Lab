package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Host-only: actual TaskContext + cancellation epoch, no Android or CELL writes. */
fun main() {
    var assertions = 0
    fun expect(value: Boolean, label: String) { check(value) { label }; assertions++ }
    fun inspecting(epoch: Long): TaskContext.Task {
        val opened = TaskContext.begin(epoch)
        val queued = TaskContext.advance(opened, TaskContext.Stage.QUEUED)
            ?: error("Unable to queue fresh shadow task")
        return TaskContext.advance(queued, TaskContext.Stage.INSPECTING)
            ?: error("Unable to inspect fresh shadow task")
    }

    val freshEpoch = AgentCommandCancellation.snapshot()
    val fresh = inspecting(freshEpoch)
    val published = TaskContext.publish(fresh, freshEpoch)
    expect(published?.stage == TaskContext.Stage.PUBLISHED, "Fresh read-only result must publish")
    expect(published?.authorityGranted == false && !TaskContext.authorityFor(fresh.taskId),
        "Shadow publication must not grant Android authority")
    TaskContext.close(fresh)
    expect(!TaskContext.isFresh(fresh), "Closed task must not remain fresh")

    val staleEpoch = AgentCommandCancellation.snapshot()
    val stale = inspecting(staleEpoch)
    AgentCommandCancellation.cancel()
    expect(TaskContext.publish(stale, staleEpoch) == null,
        "Captured epoch replay must not publish after real STOP")
    expect(TaskContext.current()?.stage == TaskContext.Stage.CANCELLED,
        "Stale publish must cancel its own shadow task")
    expect(!TaskContext.isFresh(stale), "Cancelled task must not remain fresh")

    val currentEpoch = AgentCommandCancellation.snapshot()
    val old = inspecting(currentEpoch)
    val replacement = inspecting(currentEpoch)
    expect(TaskContext.publish(old, currentEpoch) == null,
        "Superseded task cannot publish")
    expect(TaskContext.publish(replacement, currentEpoch)?.stage == TaskContext.Stage.PUBLISHED,
        "Current replacement task may publish")
    TaskContext.close(replacement)

    repeat(64) { iteration ->
        val captured = AgentCommandCancellation.snapshot()
        val task = inspecting(captured)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = FutureTask {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            TaskContext.publish(task, captured)
        }
        val worker = Thread(result, "task-context-stale-$iteration")
        worker.start()
        try {
            expect(entered.await(5, TimeUnit.SECONDS), "Worker failed to enter")
            AgentCommandCancellation.cancel()
            release.countDown()
            expect(result.get(5, TimeUnit.SECONDS) == null,
                "STOP-before-callback published stale task $iteration")
            expect(TaskContext.current()?.stage == TaskContext.Stage.CANCELLED,
                "STOP-before-callback left a live shadow task $iteration")
        } finally {
            release.countDown()
            worker.join(5000)
            expect(!worker.isAlive, "Worker leaked $iteration")
        }
    }
    println("TASK CONTEXT STOP/PUBLISH JVM: PASS; assertions=$assertions; Android=NOT_RUN")
}
