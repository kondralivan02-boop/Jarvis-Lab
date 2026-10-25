package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.AgentCommandCancellation

/** Real AgentRuntime/TaskContext, stub Android dependencies. No native dispatch. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean) { check(ok); checks++ }
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    AgentCommandCancellation.epoch = 7
    val turn = TaskContext.Turn("first", TaskContext.Origin.USER_TURN)
    val second = TaskContext.Turn("second", TaskContext.Origin.USER_TURN)
    val opened = TaskContext.begin(7)
    verify(AgentRuntime.beginShadowMeaning(opened, TaskContext.Meaning(), turn) == null)
    LocalBrainShadowObserver.install(LocalBrainShadowObserver.Sink { _, _, _ -> })
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
    val commercial = TaskContext.begin(7)
    verify(AgentRuntime.beginShadowMeaning(commercial, TaskContext.Meaning(), turn) == null)
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    val task = TaskContext.begin(7)
    val first = requireNotNull(AgentRuntime.beginShadowMeaning(task, TaskContext.Meaning(), turn))
    val filled = requireNotNull(AgentRuntime.clarifyShadowMeaning(first.token, 2, second))
    verify(filled.meaning.downSteps == 2 && filled.token.taskId == task.taskId)
    verify(AgentRuntime.clarifyShadowMeaning(first.token, 3, second) == null)
    val cancelledTask = TaskContext.begin(7)
    val cancelled = requireNotNull(AgentRuntime.beginShadowMeaning(cancelledTask, TaskContext.Meaning(), turn))
    AgentCommandCancellation.epoch++ // Equivalent STOP epoch; stub does not dispatch Android.
    verify(AgentRuntime.clarifyShadowMeaning(cancelled.token, 2, second) == null)
    AgentCommandCancellation.epoch = 7
    LocalBrainShadowObserver.install(null)
    verify(AgentRuntime.clarifyShadowMeaning(cancelled.token, 2, second) == null)
    verify(TaskContext.current() == null && !TaskContext.authorityFor(task.taskId))
    println("RUNTIME_MEANING_PASS $checks")
}
