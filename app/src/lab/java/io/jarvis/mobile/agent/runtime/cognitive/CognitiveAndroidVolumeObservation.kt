package io.jarvis.mobile.agent.runtime.cognitive

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.AndroidOperationAuthority
import java.util.concurrent.atomic.AtomicLong

/**
 * CG-03/2, Lab-only: a narrow, native READ-ONLY observation of current media
 * volume. This is intentionally NOT called by AgentRuntime or ActionEngine.
 *
 * Only Android AudioManager supplies facts; user speech, CELL, and model output
 * cannot set observation contents through this API. OwnerGate is checked using
 * the pre-existing AndroidOperationAuthority. No action execution or ticket
 * consumption exists in this component.
 *
 * Capture IDs are monotonically increasing READ SEQUENCES, not state revisions
 * or an event log. Native Android/device behavior is not host-test-verified.
 */
object CognitiveAndroidVolumeObservation {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false
    private const val INDEX = "audio.media.volume.index"
    private const val MAXIMUM = "audio.media.volume.max"
    private val captureSequence = AtomicLong()

    class Preview internal constructor(
        val taskId: Long,
        val expectedCancellationEpoch: Long,
        val capturedAtMs: Long,
        val captureId: Long,
        val actualIndex: Int,
        val maximum: Int,
        val targetIndex: Int,
        val handoff: CognitiveStepHandoff.Verdict,
        private val ownerDigest: String
    ) {
        internal fun sameOwner(digest: String) = ownerDigest == digest
        val actionExecuted: Boolean = false
        val authorityGranted: Boolean = false
        val effectVerified: Boolean = false
        override fun toString(): String = "VolumePreview(capture=$captureId, authority=false, executed=false)"
    }

    data class Readback(
        val capturedAtMs: Long,
        val captureId: Long,
        val actualIndex: Int,
        val maximum: Int,
        val targetCurrentlyObserved: Boolean
    ) {
        /** This readback does not prove that a planned action caused the state. */
        val actionExecutionProven: Boolean = false
        val authorizationGranted: Boolean = false
    }

    /**
     * CG-04: classify independently sampled state without claiming causality.
     * A readback can corroborate the observed target, but cannot attest that
     * this module (or any particular Android action) produced that state.
     * No caller may convert this verdict into authorization or a task success.
     */
    sealed interface EvidenceVerdict {
        data object Disabled : EvidenceVerdict
        data object TargetNotObserved : EvidenceVerdict
        data object TargetObservedUnattributed : EvidenceVerdict
    }

    /** Always OFF for production; no dispatch or native permission is exposed. */
    fun evidenceRuntimeEntry(): EvidenceVerdict = EvidenceVerdict.Disabled

    /**
     * The only CG-04 evidence entry reads Android itself. It accepts neither a
     * caller-constructed Readback nor a claimed execution receipt. It reuses
     * nativeSample's owner, cancellation, package and torn-read checks.
     */
    fun observeEvidenceReadOnly(context: Context, preview: Preview): Result<EvidenceVerdict> =
        readback(context, preview).map { readback ->
            if (readback.targetCurrentlyObserved) EvidenceVerdict.TargetObservedUnattributed
            else EvidenceVerdict.TargetNotObserved
        }

    /**
     * CG-04 offline diagnostic: execute a complete, read-only cognitive cycle.
     * It can propose an action and independently inspect current Android state,
     * but deliberately NEVER calls ActionEngine or grants a confirmation ticket.
     * The second sample is not evidence that any action was executed.
     */
    data class DiagnosticCycle(
        val taskId: Long,
        val initialCaptureId: Long,
        val finalCaptureId: Long,
        val proposedAction: Action?,
        val evidence: EvidenceVerdict,
        val actionExecuted: Boolean = false,
        val effectAttributedToAction: Boolean = false,
        val authorityGranted: Boolean = false
    )

    fun diagnosticCycleReadOnly(
        context: Context,
        taskId: Long,
        expectedEpoch: Long,
        targetPercent: Int
    ): Result<DiagnosticCycle> = runCatching {
        val preview = inspectReadOnly(context, taskId, expectedEpoch, targetPercent).getOrThrow()
        val proposal = (preview.handoff as? CognitiveStepHandoff.Verdict.RequiresNativeGate)?.action
        val observed = readback(context, preview).getOrThrow()
        checkActive(expectedEpoch)
        check(preview.sameOwner(AndroidOperationAuthority.requireOwner(context))) { "COGNITIVE_OWNER_CHANGED" }
        checkActive(expectedEpoch)
        DiagnosticCycle(
            taskId = taskId,
            initialCaptureId = preview.captureId,
            finalCaptureId = observed.captureId,
            proposedAction = proposal,
            evidence = if (observed.targetCurrentlyObserved)
                EvidenceVerdict.TargetObservedUnattributed else EvidenceVerdict.TargetNotObserved
        )
    }

    private data class Sample(val index: Int, val max: Int, val timeMs: Long, val captureId: Long, val ownerDigest: String) {
        fun world(): GoalReasoningCore.World {
            fun observed(key: String, value: Int) = GoalReasoningCore.Observation(
                GoalReasoningCore.Fact(key, value.toString()), timeMs,
                GoalReasoningCore.Source.DEVICE_ADAPTER
            )
            return GoalReasoningCore.World(captureId, listOf(observed(INDEX, index), observed(MAXIMUM, max)))
        }
    }

    /** Production-facing entry always fails closed. No runtime caller is wired. */
    fun runtimeEntry(): CognitiveStepHandoff.Verdict = CognitiveStepHandoff.Verdict.Disabled

    /**
     * Inspect ONLY. Caller supplies an intended percent, never a claimed device
     * observation or a purported approval. Returns a typed candidate for the
     * existing native gate, not a permission to dispatch Action.SetVolume.
     */
    fun inspectReadOnly(context: Context, taskId: Long, expectedEpoch: Long, targetPercent: Int): Result<Preview> = runCatching {
        require(taskId > 0 && targetPercent in 0..100) { "COGNITIVE_INVALID_VOLUME_GOAL" }
        val sample = nativeSample(context, expectedEpoch)
        val target = ((sample.max.toDouble() * targetPercent) / 100.0).toInt().coerceIn(0, sample.max)
        val current = sample.world()
        val desired = GoalReasoningCore.Fact(INDEX, target.toString())
        val capability = GoalReasoningCore.Capability(
            id = "audio.media.set_volume",
            requires = setOf(GoalReasoningCore.Fact(MAXIMUM, sample.max.toString())),
            predicts = setOf(desired),
            mutatesKeys = setOf(INDEX)
        )
        val verdict = CognitiveStepHandoff.inspectReadOnly(CognitiveStepHandoff.Inspection(
            taskId = taskId,
            expectedCancellationEpoch = expectedEpoch,
            observedCancellationEpoch = AgentCommandCancellation.snapshot(),
            goal = GoalReasoningCore.Goal(setOf(desired)),
            planningWorld = current,
            handoffWorld = current,
            bindings = listOf(CognitiveStepHandoff.Binding(capability, Action.SetVolume(targetPercent))),
            nowMs = SystemClock.elapsedRealtime()
        ))
        // A STOP or owner change while planning must not return an apparently
        // usable candidate. Even a successful inspection has no native permit.
        checkActive(expectedEpoch)
        check(AndroidOperationAuthority.requireOwner(context) == sample.ownerDigest) { "COGNITIVE_OWNER_CHANGED" }
        // The owner callback can synchronously trigger STOP; reject that epoch too.
        checkActive(expectedEpoch)
        if (verdict is CognitiveStepHandoff.Verdict.Rejected) {
            throw SecurityException("COGNITIVE_OBSERVATION_REJECTED_${verdict.reason}")
        }
        Preview(taskId, expectedEpoch, sample.timeMs, sample.captureId,
            sample.index, sample.max, target, verdict, sample.ownerDigest)
    }

    /**
     * Independent native read, useful AFTER a separately authorized Android
     * action. Merely observing the target does NOT prove an action took place,
     * and NEVER issues TaskEvidenceLedger.STATE_CONFIRMED.
     */
    fun readback(context: Context, preview: Preview): Result<Readback> = runCatching {
        require(preview.taskId > 0) { "COGNITIVE_INVALID_READBACK" }
        val fresh = nativeSample(context, preview.expectedCancellationEpoch)
        check(fresh.captureId > preview.captureId && fresh.timeMs >= preview.capturedAtMs) {
            "COGNITIVE_REPLAYED_READBACK"
        }
        // Bound the correlation window. A matching setting hours later is
        // neither a timely readback nor proof of this task's side effect.
        check(fresh.timeMs - preview.capturedAtMs <= 5_000L) { "COGNITIVE_READBACK_EXPIRED" }
        check(preview.sameOwner(fresh.ownerDigest)) { "COGNITIVE_OWNER_CHANGED" }
        checkActive(preview.expectedCancellationEpoch)
        Readback(fresh.timeMs, fresh.captureId, fresh.index, fresh.max,
            fresh.max == preview.maximum && fresh.index == preview.targetIndex)
    }

    private fun checkActive(epoch: Long) {
        if (epoch < 0 || !AgentCommandCancellation.isActive(epoch)) {
            throw java.util.concurrent.CancellationException("COGNITIVE_TASK_CANCELLED")
        }
    }

    private fun nativeSample(context: Context, epoch: Long): Sample {
        // The diagnosticsLab package also ends with .lab; it is not the main Lab authority domain.
        check(BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab") { "COGNITIVE_LAB_ONLY" }
        // Do not accept a foreign package Context as the source of native state.
        check(context.packageName == BuildConfig.APPLICATION_ID) { "COGNITIVE_CONTEXT_PACKAGE_MISMATCH" }
        checkActive(epoch)
        val principal = AndroidOperationAuthority.requireOwner(context)
        checkActive(epoch)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: error("COGNITIVE_AUDIO_UNAVAILABLE")
        // Reject torn reads. A change in the middle of sampling should be
        // handled by a new inspection rather than a fabricated consistent fact.
        val first = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val second = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maximumAgain = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        check(maximum > 0 && maximum == maximumAgain && first == second && first in 0..maximum) { "COGNITIVE_UNSTABLE_VOLUME_READ" }
        val now = SystemClock.elapsedRealtime()
        check(now >= 0) { "COGNITIVE_INVALID_CLOCK" }
        checkActive(epoch)
        check(AndroidOperationAuthority.requireOwner(context) == principal) { "COGNITIVE_OWNER_CHANGED" }
        checkActive(epoch)
        // A strictly increasing capture sequence does NOT imply state changed.
        return Sample(first, maximum, now, captureSequence.incrementAndGet(), principal)
    }
}
