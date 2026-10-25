package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation

/** Reentrant sink code cannot resurrect an old shadow task or gain authority. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }
    fun reset() { LocalBrainShadowObserver.install(null) }

    // The sink may synchronously uninstall itself while receiving an enqueue.
    var retired: (() -> Boolean)? = null
    var retiredTask: TaskContext.Task? = null
    LocalBrainShadowObserver.install { _, task, active ->
        retiredTask = task
        retired = active
        LocalBrainShadowObserver.install(null)
    }
    LocalBrainShadowObserver.observe("uninstall", AgentCommandCancellation.snapshot()) { true }
    verify(retired != null, "Uninstall sink did not run")
    verify(!retired!!.invoke(), "Uninstalled sink callback was resurrected")
    verify(TaskContext.current() == null, "Uninstall retained a shadow task")
    verify(retiredTask?.stage == TaskContext.Stage.QUEUED, "Expected queued receipt before uninstall")

    // Reinstalling the exact same Sink object must still invalidate its old callback.
    var sameOld: (() -> Boolean)? = null
    var sameNew: (() -> Boolean)? = null
    var calls = 0
    lateinit var same: LocalBrainShadowObserver.Sink
    same = LocalBrainShadowObserver.Sink { _, _, active ->
        if (++calls == 1) {
            sameOld = active
            LocalBrainShadowObserver.install(same)
        } else sameNew = active
    }
    LocalBrainShadowObserver.install(same)
    val epoch = AgentCommandCancellation.snapshot()
    LocalBrainShadowObserver.observe("old", epoch) { true }
    verify(sameOld != null, "Old same-sink callback missing")
    verify(!sameOld!!.invoke(), "Same-sink reinstall retained previous generation")
    LocalBrainShadowObserver.observe("new", epoch) { true }
    verify(sameNew != null, "New same-sink callback missing")
    verify(sameNew!!.invoke(), "New same-sink callback incorrectly rejected")
    verify(calls == 2, "Unexpected reentrant delivery count")
    reset()
    verify(!sameNew!!.invoke(), "Uninstall did not retire new callback")

    // A nested observation supersedes the outer task, without executing a second route.
    var outer: (() -> Boolean)? = null
    var inner: (() -> Boolean)? = null
    var outerTask: TaskContext.Task? = null
    var innerTask: TaskContext.Task? = null
    LocalBrainShadowObserver.install { text, task, active ->
        if (text == "outer") {
            outerTask = task
            outer = active
            LocalBrainShadowObserver.observe("inner", AgentCommandCancellation.snapshot()) { true }
        } else {
            innerTask = task
            inner = active
        }
    }
    LocalBrainShadowObserver.observe("outer", AgentCommandCancellation.snapshot()) { true }
    verify(outer != null && inner != null, "Nested observation was not delivered")
    verify(!outer!!.invoke(), "Superseded outer callback remained active")
    verify(inner!!.invoke(), "Latest nested callback was incorrectly rejected")
    verify(outerTask!!.taskId != innerTask!!.taskId, "Nested observation reused task identity")
    verify(TaskContext.current()?.taskId == innerTask!!.taskId, "Nested observation lost current task")
    reset()
    verify(!inner!!.invoke(), "Nested callback survived uninstall")

    // An exception in a third-party sink is isolated; the task is cancelled.
    LocalBrainShadowObserver.install { _, _, _ -> error("sink failure") }
    LocalBrainShadowObserver.observe("failing", AgentCommandCancellation.snapshot()) { true }
    verify(TaskContext.current()?.stage == TaskContext.Stage.CANCELLED,
        "Throwing sink left a queued live task")
    var recovered: (() -> Boolean)? = null
    LocalBrainShadowObserver.install { _, _, active -> recovered = active }
    LocalBrainShadowObserver.observe("recovered", AgentCommandCancellation.snapshot()) { true }
    verify(recovered?.invoke() == true, "A throwing sink poisoned subsequent registration")
    reset()
    verify(recovered?.invoke() == false, "Recovery callback survived uninstall")

    println("LOCALBRAIN SHADOW REENTRANT SINK JVM: $checks/$checks PASS; Android=NOT_RUN")
}
