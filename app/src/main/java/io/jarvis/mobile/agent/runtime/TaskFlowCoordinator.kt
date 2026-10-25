package io.jarvis.mobile.agent.runtime

/**
 * One bounded in-process task handoff. This is a SEQUENCER, not an Android
 * executor, permission store, model router or a source of verified facts.
 *
 * Actual native authorization stays in AndroidOperationAuthority / ActionEngine.
 * Its preflight is a *deny-only* extra check, never an execution permit.
 * The caller must already hold AgentExecutionGate for the whole operation.
 * This class stores neither commands nor observations and never retries dispatch.
 */
object TaskFlowCoordinator {
    enum class Route { LOCAL, PLANNER, CONFIRMED_ACTION }
    enum class Stage { ROUTED, PREFLIGHT, DISPATCH, EVIDENCE, RESPONSE }
    enum class Preflight { ALLOW, BLOCK, AWAIT_CONFIRMATION }
    enum class Evidence { CONFIRMED_BY_EXISTING_VERIFIER, UNVERIFIED, AWAITING_CONFIRMATION, BLOCKED, FAILED, CANCELLED }
    enum class Stop { CANCELLED, BLOCKED, WAITING_CONFIRMATION }

    data class Request(val route: Route, val cancellationEpoch: Long) {
        init { require(cancellationEpoch >= 0L) { "INVALID_CANCELLATION_EPOCH" } }
    }

    sealed interface Outcome<out T> {
        data class Delivered<T>(val value: T, val evidence: Evidence, val stages: List<Stage>) : Outcome<T>
        data class Stopped(
            val reason: Stop,
            val dispatchMayHaveHappened: Boolean,
            val stages: List<Stage>
        ) : Outcome<Nothing>
    }

    /**
     * Routes a SINGLE existing call through mandatory checkpoints. No dispatch
     * can occur after cancelled/blocked preflight. Never retries an action once
     * dispatch was entered, even if cancellation races with its return.
     *
     * A planner call is a single existing AgentOrchestrator.run invocation;
     * this cannot certify individual actions inside that planner's own loop.
     * Only a trusted existing verifier can provide CONFIRMED_BY_EXISTING_VERIFIER.
     */
    fun <T> run(
        request: Request,
        currentEpoch: () -> Long,
        isActive: () -> Boolean,
        preflight: () -> Preflight,
        dispatch: () -> T,
        verify: (T) -> Evidence
    ): Outcome<T> {
        val stages = arrayListOf(Stage.ROUTED)
        // Epoch and opt-in are sampled separately. Recheck the epoch after the
        // active predicate so STOP during that callback cannot pass this gate.
        // This does not reverse an already-started native dispatch.
        fun active(): Boolean = currentEpoch() == request.cancellationEpoch &&
            isActive() && currentEpoch() == request.cancellationEpoch
        fun stop(reason: Stop, dispatched: Boolean): Outcome.Stopped =
            Outcome.Stopped(reason, dispatched, stages.toList())

        if (!active()) return stop(Stop.CANCELLED, false)
        stages.add(Stage.PREFLIGHT)
        val preflightResult = preflight()
        // STOP or Lab opt-out may occur while preflight is checking policy.
        // Cancellation takes precedence even when preflight denies or waits.
        if (!active()) return stop(Stop.CANCELLED, false)
        when (preflightResult) {
            Preflight.BLOCK -> return stop(Stop.BLOCKED, false)
            Preflight.AWAIT_CONFIRMATION -> return stop(Stop.WAITING_CONFIRMATION, false)
            Preflight.ALLOW -> Unit
        }
        stages.add(Stage.DISPATCH)
        // Authorization is still enforced inside the real ActionEngine, not here.
        val result = dispatch()
        if (!active()) return stop(Stop.CANCELLED, true)
        stages.add(Stage.EVIDENCE)
        val evidence = verify(result)
        if (!active()) return stop(Stop.CANCELLED, true)
        stages.add(Stage.RESPONSE)
        return Outcome.Delivered(result, evidence, stages.toList())
    }
}
