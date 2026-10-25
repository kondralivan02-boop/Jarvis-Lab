package io.jarvis.mobile.agent.runtime.cognitive

import android.app.KeyguardManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.AndroidOperationAuthority
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Lab-only, opt-in, READ-ONLY CameraManager observation. Mirrors the camera
 * selection in the existing ActionEngine but never toggles a torch, dispatches
 * an Action or changes runtime routing. Nothing here grants execution authority.
 *
 * CameraManager has no synchronous readTorchState API. A bounded temporary
 * callback supplies the observed state; timeout/unavailable/permission denial
 * fail closed. Only use from the existing background shadow worker.
 */
object CognitiveAndroidTorchObservation {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false
    private const val STATE = "device.flashlight.enabled"
    private const val CALLBACK_WAIT_MS = 450L
    private const val READBACK_LIMIT_MS = 5_000L
    private val captures = AtomicLong()

    class Preview internal constructor(
        val taskId: Long,
        val expectedCancellationEpoch: Long,
        val capturedAtMs: Long,
        val captureId: Long,
        val actualEnabled: Boolean,
        val requestedEnabled: Boolean,
        val handoff: CognitiveStepHandoff.Verdict,
        private val selectedCameraId: String,
        private val ownerDigest: String
    ) {
        internal fun sameIdentity(cameraId: String, digest: String) =
            selectedCameraId == cameraId && ownerDigest == digest
        val actionExecuted = false
        val authorityGranted = false
        val effectVerified = false
        override fun toString(): String = "TorchPreview(capture=$captureId, authority=false, executed=false)"
    }

    data class Readback(
        val capturedAtMs: Long,
        val captureId: Long,
        val actualEnabled: Boolean,
        val targetCurrentlyObserved: Boolean
    ) {
        // Equality of two reads never proves an Android action caused either.
        val actionExecutionProven = false
        val authorizationGranted = false
    }

    private data class Sample(
        val cameraId: String,
        val enabled: Boolean,
        val timeMs: Long,
        val captureId: Long,
        val ownerDigest: String
    ) {
        fun world() = GoalReasoningCore.World(captureId, listOf(
            GoalReasoningCore.Observation(
                GoalReasoningCore.Fact(STATE, enabled.toString()), timeMs,
                GoalReasoningCore.Source.DEVICE_ADAPTER
            )
        ))
    }

    fun runtimeEntry(): CognitiveStepHandoff.Verdict = CognitiveStepHandoff.Verdict.Disabled

    fun inspectReadOnly(
        context: Context,
        taskId: Long,
        expectedEpoch: Long,
        targetEnabled: Boolean
    ): Result<Preview> = runCatching {
        require(taskId > 0) { "COGNITIVE_INVALID_TORCH_GOAL" }
        val sample = nativeSample(context, expectedEpoch)
        val desired = GoalReasoningCore.Fact(STATE, targetEnabled.toString())
        val world = sample.world()
        val capability = GoalReasoningCore.Capability(
            id = "device.flashlight.set",
            requires = setOf(GoalReasoningCore.Fact(STATE, sample.enabled.toString())),
            predicts = setOf(desired), mutatesKeys = setOf(STATE)
        )
        val verdict = CognitiveStepHandoff.inspectReadOnly(CognitiveStepHandoff.Inspection(
            taskId = taskId,
            expectedCancellationEpoch = expectedEpoch,
            observedCancellationEpoch = AgentCommandCancellation.snapshot(),
            goal = GoalReasoningCore.Goal(setOf(desired)),
            planningWorld = world,
            handoffWorld = world,
            bindings = listOf(CognitiveStepHandoff.Binding(capability, Action.SetFlashlight(targetEnabled))),
            nowMs = SystemClock.elapsedRealtime()
        ))
        checkActive(expectedEpoch)
        check(AndroidOperationAuthority.requireOwner(context) == sample.ownerDigest) { "COGNITIVE_OWNER_CHANGED" }
        // The final owner recheck can itself race with STOP; do not return a stale preview.
        checkActive(expectedEpoch)
        require(verdict !is CognitiveStepHandoff.Verdict.Rejected) { "COGNITIVE_TORCH_HANDOFF_REJECTED" }
        Preview(taskId, expectedEpoch, sample.timeMs, sample.captureId,
            sample.enabled, targetEnabled, verdict, sample.cameraId, sample.ownerDigest)
    }

    fun readback(context: Context, preview: Preview): Result<Readback> = runCatching {
        require(preview.taskId > 0) { "COGNITIVE_INVALID_TORCH_READBACK" }
        val fresh = nativeSample(context, preview.expectedCancellationEpoch)
        check(fresh.captureId > preview.captureId && fresh.timeMs >= preview.capturedAtMs) {
            "COGNITIVE_TORCH_REPLAYED_READBACK"
        }
        check(fresh.timeMs - preview.capturedAtMs <= READBACK_LIMIT_MS) {
            "COGNITIVE_TORCH_READBACK_EXPIRED"
        }
        check(preview.sameIdentity(fresh.cameraId, fresh.ownerDigest)) { "COGNITIVE_TORCH_IDENTITY_CHANGED" }
        checkActive(preview.expectedCancellationEpoch)
        Readback(fresh.timeMs, fresh.captureId, fresh.enabled, fresh.enabled == preview.requestedEnabled)
    }

    private fun checkActive(epoch: Long) {
        if (epoch < 0 || !AgentCommandCancellation.isActive(epoch))
            throw java.util.concurrent.CancellationException("COGNITIVE_TASK_CANCELLED")
    }

    private fun nativeSample(context: Context, epoch: Long): Sample {
        // DiagnosticsLab also ends in .lab but is a different authority domain.
        check(BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab") { "COGNITIVE_LAB_ONLY" }
        check(context.packageName == BuildConfig.APPLICATION_ID) { "COGNITIVE_CONTEXT_PACKAGE_MISMATCH" }
        check(Looper.myLooper() != Looper.getMainLooper()) { "COGNITIVE_TORCH_MAIN_THREAD" }
        checkActive(epoch)
        val principal = AndroidOperationAuthority.requireOwner(context)
        val lock = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: error("COGNITIVE_KEYGUARD_UNAVAILABLE")
        check(!lock.isDeviceLocked && !lock.isKeyguardLocked) { "COGNITIVE_DEVICE_LOCKED" }
        checkActive(epoch)
        val camera = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: error("COGNITIVE_CAMERA_UNAVAILABLE")
        // Match the single-camera policy in ActionEngine.setFlashlight().
        val id = camera.cameraIdList.firstOrNull { cameraId ->
            camera.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: error("COGNITIVE_NO_TORCH_CAMERA")
        // Camera metadata reads may race with STOP; do not register a callback for a cancelled task.
        checkActive(epoch)
        val callbackThread = HandlerThread("JarvisTorchRead").apply { start() }
        val received = CountDownLatch(1)
        val state = AtomicReference<Boolean?>(null)
        val unavailable = AtomicReference(false)
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId == id) {
                    state.set(enabled)
                    received.countDown()
                }
            }
            override fun onTorchModeUnavailable(cameraId: String) {
                if (cameraId == id) {
                    unavailable.set(true)
                    received.countDown()
                }
            }
        }
        try {
            camera.registerTorchCallback(callback, Handler(callbackThread.looper))
            check(received.await(CALLBACK_WAIT_MS, TimeUnit.MILLISECONDS)) { "COGNITIVE_TORCH_NO_OBSERVATION" }
            check(!unavailable.get()) { "COGNITIVE_TORCH_UNAVAILABLE" }
            val sampled = state.get() ?: error("COGNITIVE_TORCH_UNKNOWN")
            val now = SystemClock.elapsedRealtime()
            check(now >= 0) { "COGNITIVE_INVALID_CLOCK" }
            checkActive(epoch)
            check(!lock.isDeviceLocked && !lock.isKeyguardLocked) { "COGNITIVE_DEVICE_LOCKED" }
            check(AndroidOperationAuthority.requireOwner(context) == principal) { "COGNITIVE_OWNER_CHANGED" }
            checkActive(epoch)
            return Sample(id, sampled, now, captures.incrementAndGet(), principal)
        } finally {
            runCatching { camera.unregisterTorchCallback(callback) }
            callbackThread.quitSafely()
        }
    }
}
