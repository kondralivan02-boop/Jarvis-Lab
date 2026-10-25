package io.jarvis.mobile.agent.runtime.cognitive

import android.app.KeyguardManager
import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.AndroidOperationAuthority

fun main() {
    var pass = 0
    fun checkIt(ok: Boolean, why: String) { check(ok) { why }; pass++ }
    val camera = CameraManager()
    val lock = KeyguardManager()
    val context = Context(null, camera, lock)
    fun epoch() = AgentCommandCancellation.snapshot()
    fun inspect(target: Boolean = true, taskId: Long = 17, cancelEpoch: Long = epoch()) =
        CognitiveAndroidTorchObservation.inspectReadOnly(context, taskId, cancelEpoch, target)
    checkIt(!CognitiveAndroidTorchObservation.LIVE_INTEGRATION_ENABLED, "must be OFF")
    checkIt(CognitiveAndroidTorchObservation.runtimeEntry() == CognitiveStepHandoff.Verdict.Disabled, "no live path")
    val preview = inspect().getOrThrow()
    checkIt(!preview.actualEnabled && preview.requestedEnabled, "native callback state")
    checkIt(preview.capturedAtMs == 1000L && preview.captureId > 0, "clock and monotonic capture")
    val verdict = preview.handoff as CognitiveStepHandoff.Verdict.RequiresNativeGate
    checkIt(verdict.capabilityId == "device.flashlight.set" && verdict.action == Action.SetFlashlight(true),
        "existing bound Action only")
    checkIt(!verdict.authorityGranted && !verdict.deviceEffectVerified &&
        !preview.actionExecuted && !preview.authorityGranted && !preview.effectVerified,
        "no native authority or execution")
    checkIt(camera.registerCalls == camera.unregisterCalls && camera.writeCalls == 0,
        "callback cleaned, no state mutation")
    val before = CognitiveAndroidTorchObservation.readback(context, preview).getOrThrow()
    checkIt(!before.targetCurrentlyObserved && !before.actionExecutionProven,
        "readback before external toggle cannot claim completion")
    camera.torchEnabled = true // external user/device change, NOT this observer
    SystemClock.clockMs = 1500
    val after = CognitiveAndroidTorchObservation.readback(context, preview).getOrThrow()
    checkIt(after.targetCurrentlyObserved && !after.actionExecutionProven && !after.authorizationGranted,
        "matching observed torch still not an execution receipt")
    checkIt(after.captureId > preview.captureId, "fresh sequence")
    checkIt(inspect().getOrThrow().handoff is CognitiveStepHandoff.Verdict.UnverifiedAlreadyObserved,
        "already active is unverified, not native success")
    camera.torchEnabled = false
    val alreadyOffPreview = inspect(target = false).getOrThrow()
    checkIt(alreadyOffPreview.handoff is CognitiveStepHandoff.Verdict.UnverifiedAlreadyObserved,
        "already disabled alone is only a symbolic hint")
    val offRechecked = CognitiveAndroidTorchObservation.readback(context, alreadyOffPreview).getOrThrow()
    checkIt(offRechecked.targetCurrentlyObserved && offRechecked.actualEnabled == false &&
        !offRechecked.actionExecutionProven && !offRechecked.authorizationGranted,
        "second independent callback confirms current goal, not action")
    camera.torchEnabled = true // actual state changed between samples
    val changedOff = CognitiveAndroidTorchObservation.readback(context, alreadyOffPreview).getOrThrow()
    checkIt(!changedOff.targetCurrentlyObserved, "already-observed goal must fail on changed Android state")
    camera.torchEnabled = false
    checkIt(inspect(taskId = 0).isFailure, "task id required")
    checkIt(inspect(cancelEpoch = epoch() + 1).isFailure, "stale/future cancel epoch")
    val savedApp = BuildConfig.APPLICATION_ID
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
    checkIt(inspect().isFailure, "lab only")
    BuildConfig.APPLICATION_ID = savedApp
    // A different *.lab variant and a foreign Context are not this Lab's authority domain.
    val callbacksBeforeForeignDomain = camera.registerCalls
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.diagnostics.lab"
    checkIt(inspect().isFailure, "diagnosticsLab cannot inspect torch")
    checkIt(CognitiveAndroidTorchObservation.readback(context, preview).isFailure,
        "diagnosticsLab cannot read back torch")
    BuildConfig.APPLICATION_ID = savedApp
    context.packageName = "io.jarvis.mobile.diagnostics.lab"
    checkIt(inspect().isFailure, "foreign Context cannot inspect torch")
    checkIt(CognitiveAndroidTorchObservation.readback(context, preview).isFailure,
        "foreign Context cannot read back torch")
    context.packageName = savedApp
    checkIt(camera.registerCalls == callbacksBeforeForeignDomain,
        "rejected package domain must not register torch callback")
    AndroidOperationAuthority.authorized = false
    checkIt(inspect().isFailure, "denied owner")
    checkIt(CognitiveAndroidTorchObservation.readback(context, preview).isFailure, "denied readback")
    AndroidOperationAuthority.authorized = true
    val owner = AndroidOperationAuthority.principal
    AndroidOperationAuthority.principal = "different-owner"
    checkIt(CognitiveAndroidTorchObservation.readback(context, preview).isFailure, "owner changed")
    AndroidOperationAuthority.principal = owner
    context.camera = null
    checkIt(inspect().isFailure, "missing native camera")
    context.camera = camera
    camera.flashAvailable = false
    checkIt(inspect().isFailure, "no torch camera")
    camera.flashAvailable = true
    camera.callbackUnavailable = true
    checkIt(inspect().isFailure, "unavailable callback")
    camera.callbackUnavailable = false
    camera.suppressCallbacks = true
    checkIt(inspect().isFailure, "timed-out callback")
    camera.suppressCallbacks = false
    lock.isKeyguardLocked = true
    checkIt(inspect().isFailure, "keyguard locked")
    lock.isKeyguardLocked = false
    lock.isDeviceLocked = true
    checkIt(inspect().isFailure, "device locked")
    lock.isDeviceLocked = false
    context.keyguard = null
    checkIt(inspect().isFailure, "keyguard missing")
    context.keyguard = lock
    // A STOP while selecting a camera must not start an unnecessary callback subscription.
    val callbacksBeforeSelectionStop = camera.registerCalls
    camera.onRead = { AgentCommandCancellation.cancel() }
    val cancelledSelection = inspect()
    camera.onRead = null
    checkIt(cancelledSelection.exceptionOrNull() is java.util.concurrent.CancellationException,
        "STOP during camera characteristics read must cancel inspection")
    checkIt(camera.registerCalls == callbacksBeforeSelectionStop &&
        camera.unregisterCalls == callbacksBeforeSelectionStop,
        "STOP during camera selection must not register a callback")
    checkIt(inspect().isSuccess && camera.registerCalls == callbacksBeforeSelectionStop + 1 &&
        camera.registerCalls == camera.unregisterCalls,
        "new epoch after STOP can still sample and clean up")
    camera.onRegister = { AgentCommandCancellation.cancel() }
    checkIt(inspect().isFailure, "STOP during callback registration")
    camera.onRegister = null
    // CameraManager may reject callback registration. This must fail closed,
    // release the temporary subscription and leave the next sample usable.
    val callbacksBeforeRegistrationError = camera.registerCalls
    camera.onRegister = { throw SecurityException("TEST_TORCH_CALLBACK_DENIED") }
    val deniedRegistration = inspect()
    camera.onRegister = null
    checkIt(deniedRegistration.exceptionOrNull() is SecurityException,
        "callback registration denial must propagate as failure")
    checkIt(camera.registerCalls == callbacksBeforeRegistrationError + 1 &&
        camera.unregisterCalls == camera.registerCalls && camera.writeCalls == 0,
        "registration failure must clean up without torch writes")
    checkIt(inspect().isSuccess && camera.registerCalls == camera.unregisterCalls,
        "registration failure must not poison the next read-only sample")
    // The final owner check may synchronously advance STOP after the earlier epoch check.
    val stopAtFinalOwner = AndroidOperationAuthority.ownerChecks
    AndroidOperationAuthority.onCheck = {
        if (AndroidOperationAuthority.ownerChecks == stopAtFinalOwner + 3)
            AgentCommandCancellation.cancel()
    }
    val cancelledPreview = inspect()
    AndroidOperationAuthority.onCheck = null
    checkIt(cancelledPreview.exceptionOrNull() is java.util.concurrent.CancellationException,
        "STOP during final owner recheck must reject torch preview")
    checkIt(camera.registerCalls == camera.unregisterCalls && camera.writeCalls == 0,
        "STOP cleanup must not leak callback or toggle torch")
    val expiredEpoch = epoch() - 1
    checkIt(inspect(cancelEpoch = expiredEpoch).isFailure, "old task cancelled")
    val ownerChecksAt = AndroidOperationAuthority.ownerChecks
    AndroidOperationAuthority.onCheck = {
        if (AndroidOperationAuthority.ownerChecks == ownerChecksAt + 2) AndroidOperationAuthority.authorized = false
    }
    checkIt(inspect().isFailure, "owner revoked after native sample")
    AndroidOperationAuthority.onCheck = null
    AndroidOperationAuthority.authorized = true
    val sameCameraPreview = inspect().getOrThrow()
    camera.cameraIdList = arrayOf("new-rear")
    checkIt(CognitiveAndroidTorchObservation.readback(context, sameCameraPreview).isFailure,
        "camera identity changed")
    camera.cameraIdList = arrayOf("rear")
    SystemClock.clockMs = 7501
    checkIt(CognitiveAndroidTorchObservation.readback(context, sameCameraPreview).isFailure,
        "readback expired")
    SystemClock.clockMs = 1500
    checkIt(!sameCameraPreview.toString().contains(owner), "owner id not in diagnostic")
    checkIt(camera.writeCalls == 0, "read-only code did not execute setTorchMode")
    checkIt(camera.registerCalls == camera.unregisterCalls, "no callback leaks")
    println("COGNITIVE CG-03 NATIVE TORCH HOST: PASS; assertions=$pass; dispatches=0; android=NOT_RUN")
}
