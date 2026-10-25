package io.jarvis.mobile.agent

fun main() {
    var checks = 0
    fun verify(ok: Boolean) { check(ok); checks++ }
    val stable = AgentExecutionPolicy.forLab("io.jarvis.mobile", true)
    verify(!stable.expanded && stable.maxActions == 4 && stable.maxRounds == 5)
    verify(!AgentExecutionPolicy.forLab("io.jarvis.mobile.lab", false).expanded)
    verify(!AgentExecutionPolicy.forLab("io.jarvis.mobile.diagnostics.lab", true).expanded)
    for (length in listOf(8, 12, 20)) {
        var now = 100L
        val policy = AgentExecutionPolicy.forLab("io.jarvis.mobile.lab", true)
        val budget = policy.budget { now }
        repeat(length) { n ->
            verify(budget.check() == null)
            verify(budget.beforeAction(Action.SetVolume(n), "state-$n", n) == null)
            now++
        }
        verify(length < policy.maxActions)
    }
    var now = 0L
    val p = AgentExecutionPolicy.forLab("io.jarvis.mobile.lab", true,
        maxActions = 30, maxCloudRequests = 2, maxDurationMs = 1000)
    val b = p.budget { now }
    verify(b.beforeAction(Action.Home, "same", 0) == null)
    verify(b.beforeAction(Action.Home, "same", 1) == "REPEATED_STEP")
    verify(b.beforeAction(Action.Back, "changed", 30) == "ACTION_BUDGET")
    verify(b.beforeCloud(0) == null && b.beforeCloud(1) == null)
    verify(b.beforeCloud(2) == "CLOUD_BUDGET")
    now = 1000
    verify(b.check() == "DEADLINE")
    verify(runCatching { AgentExecutionPolicy.forLab("io.jarvis.mobile.lab", true, maxActions = Int.MAX_VALUE) }.isFailure)
    println("AGENT EXECUTION POLICY: PASS checks=$checks")
}
