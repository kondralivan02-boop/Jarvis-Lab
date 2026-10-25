package io.jarvis.mobile.agent.runtime.cognitive

/** Regression probes for the ownership defects found on 854d3969. */
fun main() {
    var failures = 0
    fun probe(name: String, block: () -> Unit) {
        TaskOwnershipContract.restart()
        try {
            block()
            println("AUDIT_PASS $name")
        } catch (error: Throwable) {
            failures++
            println("AUDIT_FAIL $name: ${error.message}")
        }
    }

    probe("authority is never granted") {
        val binding = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        check(!binding.authorityGranted && !binding.deviceEffectVerified && !binding.taskCompleted)
        check(!TaskOwnershipContract.LIVE_INTEGRATION_ENABLED)
    }

    probe("only one active owner after re-bind") {
        val first = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        val second = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 2, 10)
        check(first.current(true, 4, 11, 7, 1, 9).not()) {
            "two concurrent live owners: first.gen=${first.identity.ownerGeneration} " +
                "second.gen=${second.identity.ownerGeneration}"
        }
        check(second.current(true, 4, 11, 7, 2, 10))
    }

    probe("request generation change invalidates ownership") {
        val binding = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        check(binding.identity.requestGeneration == 11L)
        check(!binding.current(true, 4, 12, 7, 1, 9)) {
            "stale requestGeneration must invalidate ownership"
        }
        check(binding.current(true, 4, 11, 7, 1, 9))
    }

    probe("cancel drops the live owner") {
        val binding = TaskOwnershipContract.issue(111, 222, 333, 1, 5, 2, 1, 5)
        TaskOwnershipContract.cancel(binding)
        check(TaskOwnershipContract.liveOwner() == null)
        check(!binding.current(true, 1, 5, 2, 1, 5))
    }

    check(failures == 0) { "ownership audit failures=$failures" }
    println("TASK_OWNERSHIP_AUDIT_PASS")
}
