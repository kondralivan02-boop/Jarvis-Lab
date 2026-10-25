package io.jarvis.mobile.agent.runtime

import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor

/** Fail-closed admission for the optional bounded LocalBrain shadow worker. */
object ShadowTaskQueue {
    /**
     * Uses AbortPolicy: DiscardPolicy would silently drop the Runnable while
     * leaving a queued TaskContext that was never actually admitted.
     * Rejection must not propagate into AgentRuntime's regular command route.
     */
    fun submit(executor: ThreadPoolExecutor, task: TaskContext.Task, work: () -> Unit): Boolean {
        require(executor.rejectedExecutionHandler is ThreadPoolExecutor.AbortPolicy) {
            "SHADOW_QUEUE_MUST_REJECT_EXPLICITLY"
        }
        return try {
            executor.execute(work)
            true
        } catch (_: RejectedExecutionException) {
            TaskContext.cancel(task)
            false
        }
    }
}
