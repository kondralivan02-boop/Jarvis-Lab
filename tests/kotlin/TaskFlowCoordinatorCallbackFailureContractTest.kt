package io.jarvis.mobile.agent.runtime

/**
 * Host-only: failures in a gate, policy, dispatch, or evidence callback must
 * propagate without a fallback dispatch, retry, or invented success receipt.
 * This tests the actual TaskFlowCoordinator source, not Android execution.
 * Run with kotlinc TaskFlowCoordinator.kt this-file.kt -include-runtime -d test.jar.
 */
private enum class FailurePoint { EPOCH, ACTIVE, PREFLIGHT, DISPATCH, VERIFY }

fun main() {
    data class Calls(var epoch: Int = 0, var active: Int = 0,
                     var preflight: Int = 0, var dispatch: Int = 0, var verify: Int = 0)
    var assertions = 0
    fun assertCase(condition: Boolean, message: String) {
        check(condition) { message }
        assertions++
    }

    for (route in TaskFlowCoordinator.Route.entries) {
        for (failure in FailurePoint.entries) {
            val calls = Calls()
            val sentinel = IllegalStateException("callback-$route-$failure")
            var observed: Throwable? = null
            try {
                TaskFlowCoordinator.run(
                    request = TaskFlowCoordinator.Request(route, 11L),
                    currentEpoch = {
                        calls.epoch++
                        if (failure == FailurePoint.EPOCH) throw sentinel
                        11L
                    },
                    isActive = {
                        calls.active++
                        if (failure == FailurePoint.ACTIVE) throw sentinel
                        true
                    },
                    preflight = {
                        calls.preflight++
                        if (failure == FailurePoint.PREFLIGHT) throw sentinel
                        TaskFlowCoordinator.Preflight.ALLOW
                    },
                    dispatch = {
                        calls.dispatch++
                        if (failure == FailurePoint.DISPATCH) throw sentinel
                        "opaque receipt"
                    },
                    verify = {
                        calls.verify++
                        if (failure == FailurePoint.VERIFY) throw sentinel
                        TaskFlowCoordinator.Evidence.CONFIRMED_BY_EXISTING_VERIFIER
                    }
                )
            } catch (error: IllegalStateException) {
                observed = error
            }
            val expected = when (failure) {
                FailurePoint.EPOCH -> Calls(1, 0, 0, 0, 0)
                FailurePoint.ACTIVE -> Calls(1, 1, 0, 0, 0)
                FailurePoint.PREFLIGHT -> Calls(2, 1, 1, 0, 0)
                FailurePoint.DISPATCH -> Calls(4, 2, 1, 1, 0)
                FailurePoint.VERIFY -> Calls(6, 3, 1, 1, 1)
            }
            assertCase(observed === sentinel, "$route/$failure must propagate the original failure")
            assertCase(calls == expected,
                "$route/$failure must not retry or advance after failure: actual=$calls expected=$expected")
            assertCase(calls.dispatch <= 1, "$route/$failure dispatched more than once")
            assertCase(calls.verify <= calls.dispatch, "$route/$failure verified without dispatch")
        }
    }
    println("TASK FLOW CALLBACK FAILURE JVM: PASS; assertions=$assertions; Android=NOT_RUN")
}
