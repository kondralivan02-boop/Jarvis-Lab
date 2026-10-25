package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation

/** A replayed STOP epoch must not evict a newer shadow task or its meaning. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, message: String) {
        check(ok) { message }
        checks++
    }

    data class Delivery(val task: TaskContext.Task, val active: () -> Boolean)
    val deliveries = mutableListOf<Delivery>()
    LocalBrainShadowObserver.install { _, task, active -> deliveries += Delivery(task, active) }
    try {
        val obsoleteEpoch = AgentCommandCancellation.snapshot()
        LocalBrainShadowObserver.observe("old", obsoleteEpoch) { true }
        verify(deliveries.size == 1, "Initial observer delivery missing")
        AgentCommandCancellation.cancel()
        val currentEpoch = AgentCommandCancellation.snapshot()
        LocalBrainShadowObserver.observe("new", currentEpoch) { true }
        verify(deliveries.size == 2, "Fresh observer delivery missing")
        val fresh = deliveries.last()
        verify(fresh.active(), "New callback must be active before replay")
        val meaning = TaskContext.beginMeaning(
            fresh.task,
            TaskContext.Meaning(conditions = listOf("requires confirmation")),
            TaskContext.Turn("user-new", TaskContext.Origin.USER_TURN),
            currentEpoch
        )
        verify(meaning != null, "Fresh meaning should be accepted")
        val before = TaskContext.current()
        verify(before?.taskId == fresh.task.taskId, "Fresh task is not current")

        var stalePredicateCalls = 0
        LocalBrainShadowObserver.observe("replayed-old", obsoleteEpoch) {
            stalePredicateCalls++
            true
        }
        verify(stalePredicateCalls == 0, "Stale request must not call user predicate")
        verify(deliveries.size == 2, "Stale request must not reach the sink")
        verify(TaskContext.current() == before, "Stale epoch evicted the newer shadow task")
        verify(fresh.active(), "Stale epoch invalidated the newer callback")
        verify(TaskContext.currentMeaningIfFresh(currentEpoch) == meaning,
            "Stale epoch discarded the newer task's meaning")
        verify(!fresh.task.authorityGranted && !TaskContext.authorityFor(fresh.task.taskId),
            "Shadow must not grant Android authority")
    } finally {
        LocalBrainShadowObserver.install(null)
    }
    verify(TaskContext.current() == null, "Shadow cleanup must invalidate current task")
    println("LOCALBRAIN SHADOW STALE EPOCH JVM: $checks/$checks PASS; Android=NOT_RUN")
}
