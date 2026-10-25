package io.jarvis.mobile.agent.runtime.cognitive

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * JVM-test-only ownership store. Issue hooks live here — never on Lab runtime
 * [TaskOwnershipContract.Store] / production. Used to force deterministic
 * interleaving of ownership critical sections in A2.2 probes.
 */
class InstrumentedOwnershipStore : TaskOwnershipContract.Store() {
    @Volatile var enteredIssueLatch: CountDownLatch? = null
    @Volatile var continueIssueLatch: CountDownLatch? = null
    @Volatile var issueHookAwaitMs: Long = 5_000L

    fun clearIssueHooks() {
        enteredIssueLatch = null
        continueIssueLatch = null
    }

    override fun issue(
        shadowTaskId: Long,
        cognitiveTaskId: Long,
        ledgerTaskId: Long,
        sessionGeneration: Long,
        requestGeneration: Long,
        cancellationEpoch: Long,
        meaningRevision: Long,
        worldEpoch: Long
    ): TaskOwnershipContract.Binding {
        val binding = super.issue(
            shadowTaskId, cognitiveTaskId, ledgerTaskId,
            sessionGeneration, requestGeneration, cancellationEpoch,
            meaningRevision, worldEpoch
        )
        // One-shot hooks outside the base store lock (super.issue already published live).
        val entered = enteredIssueLatch
        val cont = continueIssueLatch
        enteredIssueLatch = null
        continueIssueLatch = null
        entered?.countDown()
        cont?.await(issueHookAwaitMs, TimeUnit.MILLISECONDS)
        return binding
    }
}
