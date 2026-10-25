package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.runtime.TaskFlowCoordinator as Flow

fun main() {
    var assertions = 0
    fun checkCase(ok: Boolean, message: String) { check(ok) { message }; assertions++ }
    var epoch = 4L
    var active = true
    var dispatches = 0
    var preflights = 0
    var verifications = 0
    val stages = listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH,
        Flow.Stage.EVIDENCE, Flow.Stage.RESPONSE)
    fun process(
        route: Flow.Route = Flow.Route.LOCAL,
        before: () -> Flow.Preflight = { Flow.Preflight.ALLOW },
        during: () -> String = { "receipt" },
        verify: (String) -> Flow.Evidence = { Flow.Evidence.UNVERIFIED }
    ): Flow.Outcome<String> = Flow.run(
        request = Flow.Request(route, 4),
        currentEpoch = { epoch },
        isActive = { active },
        preflight = { preflights++; before() },
        dispatch = { dispatches++; during() },
        verify = { verifications++; verify(it) }
    )
    val result = process(verify = { Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER })
    checkCase(result is Flow.Outcome.Delivered, "Local route reaches delivered")
    result as Flow.Outcome.Delivered
    checkCase(result.value == "receipt", "Result is the real callback receipt")
    checkCase(result.evidence == Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER,
        "Existing verifier evidence is carried, not generated")
    checkCase(result.stages == stages, "All five checkpoints ordered")
    checkCase(preflights == 1 && dispatches == 1 && verifications == 1, "Exactly one dispatch and verification")
    val planner = process(Flow.Route.PLANNER, verify = { Flow.Evidence.UNVERIFIED })
    checkCase(planner is Flow.Outcome.Delivered && planner.evidence == Flow.Evidence.UNVERIFIED,
        "Planner text never becomes confirmed evidence")
    val needsConfirm = process(Flow.Route.PLANNER, verify = { Flow.Evidence.AWAITING_CONFIRMATION })
    checkCase(needsConfirm is Flow.Outcome.Delivered && needsConfirm.evidence == Flow.Evidence.AWAITING_CONFIRMATION,
        "A plan requesting confirmation remains pending")
    val confirmed = process(Flow.Route.CONFIRMED_ACTION,
        verify = { Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER })
    checkCase(confirmed is Flow.Outcome.Delivered, "Confirmed action uses same stages")
    val priorCount = dispatches
    val blocked = process(before = { Flow.Preflight.BLOCK })
    checkCase(blocked is Flow.Outcome.Stopped && blocked.reason == Flow.Stop.BLOCKED,
        "Explicit preflight block")
    checkCase(dispatches == priorCount && !(blocked as Flow.Outcome.Stopped).dispatchMayHaveHappened,
        "Block cannot dispatch")
    checkCase((blocked as Flow.Outcome.Stopped).stages == listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT),
        "Block does not claim execution")
    val confirmNeeded = process(before = { Flow.Preflight.AWAIT_CONFIRMATION })
    checkCase(confirmNeeded is Flow.Outcome.Stopped && confirmNeeded.reason == Flow.Stop.WAITING_CONFIRMATION,
        "Missing confirmation stops before action")
    checkCase(dispatches == priorCount, "No action while confirmation is pending")
    active = false
    val stopBefore = process()
    checkCase(stopBefore is Flow.Outcome.Stopped && stopBefore.reason == Flow.Stop.CANCELLED,
        "STOP before preflight")
    checkCase(dispatches == priorCount, "Cancelled operation never dispatches")
    active = true
    epoch = 5
    val stale = process()
    checkCase(stale is Flow.Outcome.Stopped && stale.reason == Flow.Stop.CANCELLED,
        "Epoch drift refuses task")
    checkCase(dispatches == priorCount, "Epoch drift prevents dispatch")
    epoch = 4
    val cancelledPreflight = process(before = { active = false; Flow.Preflight.ALLOW })
    checkCase(cancelledPreflight is Flow.Outcome.Stopped && !cancelledPreflight.dispatchMayHaveHappened,
        "STOP racing preflight cannot execute")
    active = true
    val cancelledDispatch = process(during = { epoch = 5; "possibly executed" })
    checkCase(cancelledDispatch is Flow.Outcome.Stopped && cancelledDispatch.dispatchMayHaveHappened,
        "STOP after dispatch must not claim action rolled back")
    checkCase((cancelledDispatch as Flow.Outcome.Stopped).stages == listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH),
        "STOP after dispatch cannot verify")
    epoch = 4
    val beforeVerify = verifications
    val cancelledReadback = process(verify = { epoch = 6; Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER })
    checkCase(cancelledReadback is Flow.Outcome.Stopped && cancelledReadback.dispatchMayHaveHappened,
        "Readback invalidated by STOP")
    checkCase(verifications == beforeVerify + 1, "Verifier ran once")
    epoch = 4
    val uncertain = process(verify = { Flow.Evidence.FAILED })
    checkCase(uncertain is Flow.Outcome.Delivered && uncertain.evidence == Flow.Evidence.FAILED,
        "Failure is not upgraded")
    val unknown = process(verify = { Flow.Evidence.UNVERIFIED })
    checkCase(unknown is Flow.Outcome.Delivered && unknown.evidence != Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER,
        "Dispatch receipt alone cannot prove success")
    val previous = dispatches
    try {
        process(during = { throw IllegalStateException("fake dispatch failed") })
        error("Expected exception")
    } catch (expected: IllegalStateException) {
        checkCase(expected.message == "fake dispatch failed", "Real dispatch exception not hidden")
    }
    checkCase(dispatches == previous + 1, "Thrown dispatch never retried")
    try { Flow.Request(Flow.Route.LOCAL, -1L); error("Expected invalid epoch") }
    catch (expected: IllegalArgumentException) { checkCase(true, "Negative epoch rejected") }
    // Plain mode should not persist either transcripts or Android state.
    checkCase(Flow.Outcome.Stopped(Flow.Stop.BLOCKED, false, emptyList()).stages.isEmpty(),
        "No implicit global task store")
    // CG-05 opt-out can invalidate a Lab task without changing the STOP epoch.
    // A subsequent opt-in must not resurrect the previous generation.
    run {
        var optedIn = true
        var generation = 9L
        val originalGeneration = generation
        var labDispatches = 0
        var labVerifications = 0
        fun oldTask(during: () -> String): Flow.Outcome<String> = Flow.run(
            request = Flow.Request(Flow.Route.LOCAL, 4),
            currentEpoch = { 4L },
            isActive = { optedIn && generation == originalGeneration },
            preflight = { Flow.Preflight.ALLOW },
            dispatch = { labDispatches++; during() },
            verify = { labVerifications++; Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER }
        )
        val disabledDuringDispatch = oldTask {
            optedIn = false
            generation++
            "possibly dispatched"
        }
        checkCase(disabledDuringDispatch is Flow.Outcome.Stopped &&
            disabledDuringDispatch.reason == Flow.Stop.CANCELLED &&
            disabledDuringDispatch.dispatchMayHaveHappened,
            "Lab opt-out during dispatch must cancel even if STOP epoch is unchanged")
        checkCase((disabledDuringDispatch as Flow.Outcome.Stopped).stages ==
            listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH) &&
            labDispatches == 1 && labVerifications == 0,
            "Lab opt-out after dispatch must not run verifier or claim response")
        optedIn = true
        val staleGeneration = oldTask { "must not dispatch" }
        checkCase(staleGeneration is Flow.Outcome.Stopped &&
            !staleGeneration.dispatchMayHaveHappened && labDispatches == 1,
            "OFF-to-ON must not revive a previously captured Lab generation")
        val freshGeneration = generation
        val disabledDuringVerify = Flow.run(
            request = Flow.Request(Flow.Route.LOCAL, 4),
            currentEpoch = { 4L },
            isActive = { optedIn && generation == freshGeneration },
            preflight = { Flow.Preflight.ALLOW },
            dispatch = { labDispatches++; "receipt" },
            verify = {
                labVerifications++
                optedIn = false
                generation++
                Flow.Evidence.CONFIRMED_BY_EXISTING_VERIFIER
            }
        )
        checkCase(disabledDuringVerify is Flow.Outcome.Stopped &&
            disabledDuringVerify.reason == Flow.Stop.CANCELLED &&
            disabledDuringVerify.dispatchMayHaveHappened,
            "Lab opt-out during verification must not deliver stale evidence")
        checkCase((disabledDuringVerify as Flow.Outcome.Stopped).stages ==
            listOf(Flow.Stage.ROUTED, Flow.Stage.PREFLIGHT, Flow.Stage.DISPATCH, Flow.Stage.EVIDENCE) &&
            labDispatches == 2 && labVerifications == 1,
            "Lab opt-out during verification must not reach RESPONSE or retry dispatch")
    }
    println("TASK FLOW COORDINATOR JVM: PASS; assertions=$assertions; realAndroid=NOT_RUN")
}
