package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation

/** Optional bounded asynchronous observer; never supplies a routing or execution result. */
object LocalBrainShadowObserver {
    fun interface Sink {
        fun enqueue(text: String, task: TaskContext.Task, active: () -> Boolean)
    }

    private class Registration(val sink: Sink?)
    @Volatile private var registration = Registration(null)
    private val installLock = Any()

    internal fun enabled(): Boolean = registration.sink != null

    fun install(observer: Sink?) = synchronized(installLock) {
        TaskContext.invalidateAll()
        registration = Registration(observer)
    }

    fun observe(text: String, epoch: Long, active: () -> Boolean) {
        val captured = registration
        val observer = captured.sink ?: return
        if (text.isBlank() || text.length > 128 || epoch < 0L) return
        // A replayed STOP epoch must not evict the newer task before rejection.
        if (!AgentCommandCancellation.isActive(epoch)) return
        // A broken optional model must never change the existing command route.
        runCatching {
            // Admission and replacement share one lock; a stale observe cannot
            // evict a task created after a new observer registration.
            val opened = synchronized(installLock) {
                if (registration !== captured) null else TaskContext.beginIfActive(epoch)
            } ?: return@runCatching
            val callerActive = runCatching { active() }.getOrDefault(false)
            if (registration !== captured || !callerActive || !AgentCommandCancellation.isActive(epoch)) {
                TaskContext.cancel(opened)
                return@runCatching
            }
            val queued = TaskContext.advance(opened, TaskContext.Stage.QUEUED) ?: return@runCatching
            if (registration !== captured || !AgentCommandCancellation.isActive(epoch)) {
                TaskContext.cancel(queued)
                return@runCatching
            }
            val delivered = runCatching {
                observer.enqueue(text, queued) {
                    registration === captured && AgentCommandCancellation.isActive(epoch) &&
                        TaskContext.isFresh(queued) && runCatching { active() }.getOrDefault(false) &&
                        registration === captured && AgentCommandCancellation.isActive(epoch) &&
                        TaskContext.isFresh(queued)
                }
            }
            if (delivered.isFailure) TaskContext.cancel(queued)
        }
    }
}
