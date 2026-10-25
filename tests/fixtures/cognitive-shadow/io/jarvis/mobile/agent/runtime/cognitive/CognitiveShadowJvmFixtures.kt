package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.TaskContext

/**
 * JVM-harness helpers only (A2.1 R4). Intentionally mutate process [TaskContext].
 * Kept out of src/lab so Lab runtime / [LabCognitiveShadowRunner.runAuto] cannot
 * call [TaskContext.begin]/[TaskContext.cancel] via these helpers.
 */
object CognitiveShadowJvmFixtures {
    fun prepareExistingVolumeMeaning(downSteps: Int = 2): Pair<TaskContext.Task, TaskContext.MeaningSnapshot> {
        val epoch = AgentCommandCancellation.snapshot()
        val task = TaskContext.begin(epoch)
        val snap = TaskContext.beginMeaning(
            task,
            TaskContext.Meaning(downSteps = downSteps),
            TaskContext.Turn(id = "e21-diag-" + task.taskId, origin = TaskContext.Origin.USER_TURN),
            epoch
        ) ?: error("MEANING_BEGIN_FAILED")
        return task to snap
    }

    fun cleanupPreparedTask(task: TaskContext.Task) {
        TaskContext.cancel(task)
    }
}
