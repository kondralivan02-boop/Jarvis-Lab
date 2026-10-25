package io.jarvis.mobile.agent

/** Resource limits for the EXISTING orchestrator, never Android authorization. */
class AgentExecutionPolicy private constructor(
    val expanded: Boolean,
    val maxActions: Int,
    val maxRounds: Int,
    val maxCloudRequests: Int,
    val maxDurationMs: Long
) {
    init {
        require(!expanded || (maxActions in 1..256 && maxRounds in 1..513 &&
            maxCloudRequests in 1..64 && maxDurationMs in 1000..300_000))
    }
    class Exhausted(val reason: String) : RuntimeException(reason)
    companion object {
        fun stable() = AgentExecutionPolicy(false, 4, 5, Int.MAX_VALUE, Long.MAX_VALUE)
        fun forLab(packageId: String, optedIn: Boolean, maxActions: Int = 64,
                   maxCloudRequests: Int = 24, maxDurationMs: Long = 120_000): AgentExecutionPolicy {
            if (packageId != "io.jarvis.mobile.lab" || !optedIn) return stable()
            require(maxActions in 1..256 && maxCloudRequests in 1..64 && maxDurationMs in 1000..300_000)
            return AgentExecutionPolicy(true, maxActions, maxActions * 2 + 1, maxCloudRequests, maxDurationMs)
        }
    }
    fun budget(clock: () -> Long = { System.nanoTime() / 1_000_000 }) = Budget(this, clock)
    class Budget internal constructor(private val policy: AgentExecutionPolicy, private val clock: () -> Long) {
        private val started = clock()
        private val seen = hashSetOf<Pair<Action, String>>()
        private var previousObservation: String? = null
        private var unchanged = 0
        fun check(): String? = if (policy.expanded && clock() - started >= policy.maxDurationMs) "DEADLINE" else null
        fun beforeCloud(attempts: Int): String? = check() ?: if (attempts >= policy.maxCloudRequests) "CLOUD_BUDGET" else null
        fun beforeAction(action: Action, observation: String, executed: Int): String? {
            check()?.let { return it }
            if (executed >= policy.maxActions) return "ACTION_BUDGET"
            if (!policy.expanded) return null
            val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
                .digest(observation.toByteArray()).joinToString("") { "%02x".format(it) }
            if (!seen.add(action to fingerprint)) return "REPEATED_STEP"
            unchanged = if (previousObservation == fingerprint) unchanged + 1 else 0
            previousObservation = fingerprint
            return if (unchanged >= 3) "NO_PROGRESS" else null
        }
    }
}
