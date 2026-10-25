package io.jarvis.mobile.agent.runtime.cognitive

fun main() {
    var checks = 0
    fun checkThat(value: Boolean, message: String) { check(value) { message }; checks++ }
    TaskOwnershipContract.restart()

    checkThat(!TaskOwnershipContract.LIVE_INTEGRATION_ENABLED, "owner contract stays Lab-only")
    val first = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
    checkThat(TaskOwnershipContract.liveOwner()?.identity?.ownerGeneration ==
        first.identity.ownerGeneration, "first binding is the live owner")
    checkThat(first.current(true, 4, 11, 7, 1, 9), "current binding accepted")
    checkThat(!first.current(true, 4, 12, 7, 1, 9), "request generation invalidates binding")
    checkThat(!first.current(true, 4, 11, 8, 1, 9), "cancellation invalidates binding")
    checkThat(!first.current(true, 4, 11, 7, 2, 9), "clarification invalidates binding")
    checkThat(!first.current(true, 4, 11, 7, 1, 10), "world replacement invalidates binding")
    checkThat(!first.current(false, 4, 11, 7, 1, 9), "inactive task invalidates binding")

    val second = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 2, 10)
    checkThat(first.identity.ownerGeneration < second.identity.ownerGeneration,
        "owner generations are monotonic")
    checkThat(!first.current(true, 4, 11, 7, 1, 9),
        "re-bind drops the previous live owner")
    checkThat(second.current(true, 4, 11, 7, 2, 10) &&
        TaskOwnershipContract.liveOwner()?.identity?.ownerGeneration ==
        second.identity.ownerGeneration, "only the newest owner is live")

    TaskOwnershipContract.cancel(second)
    checkThat(TaskOwnershipContract.liveOwner() == null &&
        !second.current(true, 4, 11, 7, 2, 10), "cancel drops the live owner")
    checkThat(!first.authorityGranted && !first.deviceEffectVerified && !first.taskCompleted &&
        !first.androidDispatched, "binding grants no execution or completion claim")
    checkThat(first.identity.shadowTaskId != first.identity.cognitiveTaskId &&
        first.identity.cognitiveTaskId != first.identity.ledgerTaskId &&
        first.identity.requestGeneration != first.identity.sessionGeneration,
        "task identifiers and generations remain distinct")

    val beforeRestart = TaskOwnershipContract.issue(401, 402, 403, 1, 2, 3, 1, 5)
    val beforeGen = beforeRestart.identity.ownerGeneration
    TaskOwnershipContract.restart()
    checkThat(TaskOwnershipContract.liveOwner() == null, "restart restores no owner")
    val afterRestart = TaskOwnershipContract.issue(401, 402, 403, 1, 2, 3, 1, 5)
    checkThat(afterRestart.identity.ownerGeneration > beforeGen &&
        !beforeRestart.current(true, 1, 2, 3, 1, 5),
        "restart does not reuse ownerGeneration")
    println("TASK_OWNERSHIP_CONTRACT_PASS checks=$checks android=NOT_RUN")
}
