package io.jarvis.mobile.agent.runtime.cognitive

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.AndroidOperationAuthority

fun main() {
    var assertions = 0
    fun verify(value: Boolean, message: String) { check(value) { message }; assertions++ }
    val audio = AudioManager(index = 4, maximum = 10)
    val context = Context(audio)
    fun epoch() = AgentCommandCancellation.snapshot()
    fun inspect(target: Int = 80, taskId: Long = 17) =
        CognitiveAndroidVolumeObservation.inspectReadOnly(context, taskId, epoch(), target)

    verify(!CognitiveAndroidVolumeObservation.LIVE_INTEGRATION_ENABLED, "Native observer must be OFF")
    verify(CognitiveAndroidVolumeObservation.runtimeEntry() == CognitiveStepHandoff.Verdict.Disabled,
        "Runtime access must stay disabled")
    val preview = inspect().getOrThrow()
    verify(preview.actualIndex == 4 && preview.maximum == 10 && preview.targetIndex == 8,
        "Native AudioManager readings must drive preview")
    verify(preview.capturedAtMs == 1000L && preview.captureId > 0, "Native clock and capture ID required")
    verify(preview.handoff is CognitiveStepHandoff.Verdict.RequiresNativeGate, "Existing typed handoff required")
    val candidate = preview.handoff as CognitiveStepHandoff.Verdict.RequiresNativeGate
    verify(candidate.action == Action.SetVolume(80) && candidate.capabilityId == "audio.media.set_volume",
        "Existing Action.SetVolume only; no second executor")
    verify(!preview.authorityGranted && !preview.actionExecuted && !preview.effectVerified &&
        !candidate.authorityGranted && !candidate.deviceEffectVerified,
        "Neither the preview nor its typed action must be authority")
    verify(AndroidOperationAuthority.ownerChecks >= 3, "Owner must be checked before/after native sampling and planning")
    val beforeRead = CognitiveAndroidVolumeObservation.readback(context, preview).getOrThrow()
    verify(!beforeRead.targetCurrentlyObserved && !beforeRead.actionExecutionProven &&
        !beforeRead.authorizationGranted, "Unmodified volume cannot claim target")
    verify(beforeRead.captureId > preview.captureId, "Independent read must be a later capture")

    val cycle = CognitiveAndroidVolumeObservation.diagnosticCycleReadOnly(context, 81, epoch(), 80).getOrThrow()
    verify(cycle.taskId == 81L && cycle.finalCaptureId > cycle.initialCaptureId,
        "CG-04 diagnostic must inspect then independently sample")
    verify(cycle.proposedAction == Action.SetVolume(80) &&
        cycle.evidence == CognitiveAndroidVolumeObservation.EvidenceVerdict.TargetNotObserved,
        "CG-04 must expose a candidate without pretending target was reached")
    verify(!cycle.actionExecuted && !cycle.effectAttributedToAction && !cycle.authorityGranted &&
        audio.index == 4, "CG-04 diagnostic must never dispatch an Android action")
    verify(CognitiveAndroidVolumeObservation.diagnosticCycleReadOnly(context, 0, epoch(), 80).isFailure,
        "CG-04 invalid task ID must fail closed")

    audio.index = 8 // host simulation of a change OUTSIDE this read-only module
    SystemClock.clockMs = 1200
    val after = CognitiveAndroidVolumeObservation.readback(context, preview).getOrThrow()
    verify(after.targetCurrentlyObserved && after.actualIndex == 8 && after.maximum == 10,
        "Fresh native readback should see target state")
    verify(!after.actionExecutionProven && !after.authorizationGranted,
        "Readback alone cannot claim this module caused the effect")
    verify(CognitiveAndroidVolumeObservation.evidenceRuntimeEntry() ==
        CognitiveAndroidVolumeObservation.EvidenceVerdict.Disabled,
        "CG-04 production evidence entry must remain disabled")
    verify(CognitiveAndroidVolumeObservation.observeEvidenceReadOnly(context, preview).getOrThrow() ==
        CognitiveAndroidVolumeObservation.EvidenceVerdict.TargetObservedUnattributed,
        "Native observation of matching target must not claim action causality")
    audio.index = 4
    verify(CognitiveAndroidVolumeObservation.observeEvidenceReadOnly(context, preview).getOrThrow() ==
        CognitiveAndroidVolumeObservation.EvidenceVerdict.TargetNotObserved,
        "Native observation of unchanged state must reject target")
    audio.index = 8
    context.packageName = "io.jarvis.mobile.diagnostics.lab"
    verify(CognitiveAndroidVolumeObservation.observeEvidenceReadOnly(context, preview).isFailure,
        "Foreign context cannot create CG-04 evidence")
    context.packageName = BuildConfig.APPLICATION_ID
    AndroidOperationAuthority.authorized = false
    verify(CognitiveAndroidVolumeObservation.observeEvidenceReadOnly(context, preview).isFailure,
        "Owner denial blocks CG-04 evidence")
    AndroidOperationAuthority.authorized = true
    SystemClock.clockMs = preview.capturedAtMs + 5_001L
    verify(CognitiveAndroidVolumeObservation.observeEvidenceReadOnly(context, preview).isFailure,
        "Expired readback cannot create CG-04 evidence")
    SystemClock.clockMs = 1200

    SystemClock.clockMs = 8000
    verify(CognitiveAndroidVolumeObservation.readback(context, preview).isFailure,
        "Late matching state must not count as timely readback")
    SystemClock.clockMs = 1200
    val already = inspect().getOrThrow()
    verify(already.handoff == CognitiveStepHandoff.Verdict.UnverifiedAlreadyObserved(already.captureId),
        "Already-observed target is not Android action success")
    audio.maximum = 20
    val resized = CognitiveAndroidVolumeObservation.readback(context, preview).getOrThrow()
    verify(!resized.targetCurrentlyObserved, "Changed volume range cannot prove original target")

    audio.index = 4; audio.maximum = 10
    verify(inspect(target = -1).isFailure && inspect(target = 101).isFailure,
        "Out-of-range volume goals must be rejected")
    verify(inspect(taskId = 0).isFailure, "Zero task ID is invalid")
    verify(CognitiveAndroidVolumeObservation.inspectReadOnly(context, 17, epoch() + 1, 50).isFailure,
        "Future/stale cancellation epoch must be rejected")
    val savedAppId = BuildConfig.APPLICATION_ID
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
    verify(inspect().isFailure, "Native observer cannot run outside Lab")
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.diagnostics.lab"
    verify(inspect().isFailure, "Diagnostics Lab must not inherit main Lab observation authority")
    BuildConfig.APPLICATION_ID = savedAppId
    context.packageName = "io.jarvis.mobile.diagnostics.lab"
    verify(inspect().isFailure, "Foreign-package Context must not supply native device observations")
    verify(CognitiveAndroidVolumeObservation.readback(context, preview).isFailure,
        "Foreign-package Context must not satisfy native readback")
    context.packageName = savedAppId

    AndroidOperationAuthority.authorized = false
    verify(inspect().isFailure, "Owner denial must block native observation")
    verify(CognitiveAndroidVolumeObservation.readback(context, preview).isFailure,
        "Owner denial must also block independent readback")
    AndroidOperationAuthority.authorized = true
    val savedPrincipal = AndroidOperationAuthority.principal
    AndroidOperationAuthority.principal = "another-owner"
    verify(CognitiveAndroidVolumeObservation.readback(context, preview).isFailure,
        "Changed owner cannot use the old preview")
    AndroidOperationAuthority.principal = savedPrincipal

    context.audio = null
    verify(inspect().isFailure, "Missing AudioManager must fail closed")
    context.audio = audio
    audio.maximum = 0
    verify(inspect().isFailure, "Unavailable volume range must fail closed")
    audio.maximum = 10
    audio.reads = 0
    audio.onRead = { if (it == 2) audio.index += 1 }
    verify(inspect().isFailure, "Torn sampling must fail closed")
    audio.onRead = null; audio.index = 4
    // A stable index is insufficient if the device changes its volume range mid-sample.
    audio.maxReads = 0
    audio.onMaxRead = { if (it == 2) audio.maximum = 20 }
    verify(inspect().isFailure, "Torn maximum sampling must fail closed")
    audio.onMaxRead = null; audio.maximum = 10

    // A STOP during the device read rejects the observed result.
    var once = true
    audio.onRead = {
        if (once) { once = false; AgentCommandCancellation.cancel() }
    }
    verify(inspect().isFailure, "Cancelled task during AudioManager read must fail")
    audio.onRead = null
    verify(CognitiveAndroidVolumeObservation.readback(context, preview).isFailure,
        "STOP prevents readback from previous task epoch")

    // Authorization revoked on second owner check must fail closed.
    AndroidOperationAuthority.ownerChecks = 0
    AndroidOperationAuthority.onCheck = {
        if (AndroidOperationAuthority.ownerChecks == 2) AndroidOperationAuthority.authorized = false
    }
    verify(inspect().isFailure, "Owner revocation after sampling must deny result")
    AndroidOperationAuthority.onCheck = null
    AndroidOperationAuthority.authorized = true

    val a = inspect(50).getOrThrow()
    val b = inspect(70).getOrThrow()
    verify(b.captureId > a.captureId, "Capture sequence must be monotonic")
    verify(a.actualIndex == b.actualIndex && a.targetIndex != b.targetIndex,
        "Different goals can be inspected without changing device volume")
    verify(audio.index == 4, "Observation code must never mutate device volume")
    verify(!a.toString().contains(savedPrincipal), "Do not leak owner digest in diagnostic text")
    // CG-04 diagnostics must never turn already-observed state into execution evidence.
    audio.index = 8
    val alreadyCycle = CognitiveAndroidVolumeObservation.diagnosticCycleReadOnly(context, 83, epoch(), 80).getOrThrow()
    verify(alreadyCycle.proposedAction == null &&
        alreadyCycle.evidence == CognitiveAndroidVolumeObservation.EvidenceVerdict.TargetObservedUnattributed &&
        !alreadyCycle.actionExecuted && !alreadyCycle.effectAttributedToAction,
        "Already-observed target must not become a synthetic Android action success")
    audio.index = 4

    // Independent sampling may change between the first and second reads.
    audio.reads = 0
    audio.onRead = { if (it == 3) audio.index = 8 }
    val externallyChanged = CognitiveAndroidVolumeObservation.diagnosticCycleReadOnly(context, 84, epoch(), 80).getOrThrow()
    verify(externallyChanged.proposedAction == Action.SetVolume(80) &&
        externallyChanged.evidence == CognitiveAndroidVolumeObservation.EvidenceVerdict.TargetObservedUnattributed &&
        !externallyChanged.actionExecuted && !externallyChanged.effectAttributedToAction,
        "Externally changed volume must never be attributed to the diagnostic")
    audio.onRead = null; audio.index = 4

    // The final owner check must compare the principal captured at the start.
    AndroidOperationAuthority.ownerChecks = 0
    val initialOwner = AndroidOperationAuthority.principal
    AndroidOperationAuthority.onCheck = {
        if (AndroidOperationAuthority.ownerChecks == 6) AndroidOperationAuthority.principal = "replacement-owner"
    }
    verify(CognitiveAndroidVolumeObservation.diagnosticCycleReadOnly(context, 85, epoch(), 80).isFailure,
        "Owner replacement at final verification must reject CG-04")
    AndroidOperationAuthority.onCheck = null
    AndroidOperationAuthority.principal = initialOwner

    // An inspection-only candidate must not survive STOP in its last owner callback.
    AndroidOperationAuthority.ownerChecks = 0
    AndroidOperationAuthority.onCheck = {
        if (AndroidOperationAuthority.ownerChecks == 3) AgentCommandCancellation.cancel()
    }
    verify(inspect().isFailure, "STOP in final inspection owner callback must reject candidate")
    AndroidOperationAuthority.onCheck = null

    // STOP fired by the final owner callback must reject the entire diagnostic.
    AndroidOperationAuthority.ownerChecks = 0
    AndroidOperationAuthority.onCheck = {
        if (AndroidOperationAuthority.ownerChecks == 6) AgentCommandCancellation.cancel()
    }
    verify(CognitiveAndroidVolumeObservation.diagnosticCycleReadOnly(context, 82, epoch(), 80).isFailure,
        "STOP during final owner check must reject the completed diagnostic")
    AndroidOperationAuthority.onCheck = null

    println("COGNITIVE CG-03 NATIVE VOLUME HOST: PASS; assertions=$assertions; dispatches=0; android=NOT_RUN")
}
