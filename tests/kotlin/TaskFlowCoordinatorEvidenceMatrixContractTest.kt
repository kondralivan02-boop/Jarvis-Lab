package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.runtime.TaskFlowCoordinator as Flow

/**
 * Host-only contract for the existing task-flow boundary. Route selection does
 * not manufacture Android evidence, and deny-only preflight never dispatches.
 * The verifier in this test is a fixture, NOT a real device-state verifier.
 */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, message: String) {
        check(ok) { message }
        checks++
    }
    val fullStages = listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT,
        Flow.Stage.DISPATCH, Flow.Stage.EVIDENCE, Flow.Stage.RESPONSE)
    val stoppedStages = listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT)

    for (route in Flow.Route.entries) {
        for (evidence in Flow.Evidence.entries) {
            var preflights = 0
            var dispatches = 0
            var verifications = 0
            var activeChecks = 0
            var epochChecks = 0
            val receipt = Any()
            val outcome = Flow.run(
                request = Flow.Request(route, 73L),
                currentEpoch = { epochChecks++; 73L },
                isActive = { activeChecks++; true },
                preflight = { preflights++; Flow.Preflight.ALLOW },
                dispatch = { dispatches++; receipt },
                verify = { observed ->
                    verifications++
                    verify(observed === receipt, "$route/$evidence changed the dispatch receipt")
                    evidence
                }
            )
            val delivered = outcome as? Flow.Outcome.Delivered
            verify(delivered != null, "$route/$evidence did not deliver")
            verify(delivered?.value === receipt, "$route/$evidence changed the value")
            verify(delivered?.evidence == evidence, "$route/$evidence rewrote evidence")
            verify(delivered?.stages == fullStages, "$route/$evidence lost a checkpoint")
            verify(preflights == 1 && dispatches == 1 && verifications == 1,
                "$route/$evidence retried or skipped a callback")
            verify(activeChecks == 4 && epochChecks == 8,
                "$route/$evidence missed a liveness checkpoint")
        }

        for (decision in listOf(Flow.Preflight.BLOCK, Flow.Preflight.AWAIT_CONFIRMATION)) {
            var dispatches = 0
            var verifications = 0
            var preflights = 0
            var activeChecks = 0
            val outcome = Flow.run(
                request = Flow.Request(route, 73L),
                currentEpoch = { 73L },
                isActive = { activeChecks++; true },
                preflight = { preflights++; decision },
                dispatch = { dispatches++; "should-not-dispatch" },
                verify = { verifications++; Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER }
            )
            val stopped = outcome as? Flow.Outcome.Stopped
            val expected = if (decision == Flow.Preflight.BLOCK)
                Flow.Stop.BLOCKED else Flow.Stop.WAITING_CONFIRMATION
            verify(stopped?.reason == expected, "$route/$decision wrong denial result")
            verify(stopped?.dispatchMayHaveHappened == false,
                "$route/$decision falsely reports dispatch uncertainty")
            verify(stopped?.stages == stoppedStages, "$route/$decision advanced past preflight")
            verify(preflights == 1 && dispatches == 0 && verifications == 0,
                "$route/$decision bypassed the deny-only preflight")
            verify(activeChecks == 2, "$route/$decision missed post-preflight liveness check")
        }
    }
    println("TASK FLOW EVIDENCE MATRIX JVM: PASS; checks=$checks; Android=NOT_RUN")
}
