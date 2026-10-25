package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

/**
 * Stage C read-only continuity record.
 *
 * Passes an already-issued shadow identity, the existing CG-06 cognitive
 * identity, a cancellation comparison, and an existing ledger snapshot.
 * It does not allocate a task, plan a goal, or dispatch. The field mapping
 * against the shadow meaning slot and the read-only model adapter is recorded
 * in the stage-C handoff. Those types are not referenced or copied here.
 */
object TaskContinuityBridge {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false
    private const val MAX_ACTION_RECEIPTS = 4

    /** Meaning provenance from the shadow contract. Not authentication. */
    enum class MeaningOrigin { USER_TURN, MODEL, CELL }

    data class ShadowRef(
        val taskId: Long,
        val requestGeneration: Long,
        val cancellationEpoch: Long,
        val meaningRevision: Long,
        val meaningOrigin: MeaningOrigin
    ) {
        init {
            require(taskId > 0L) { "INVALID_SHADOW_TASK" }
            require(requestGeneration > 0L) { "INVALID_REQUEST_GENERATION" }
            require(cancellationEpoch >= 0L) { "INVALID_CANCELLATION_EPOCH" }
            require(meaningRevision > 0L) { "INVALID_MEANING_REVISION" }
        }
    }

    data class CognitiveRef(
        val cognitiveTaskId: Long,
        val ledgerTaskId: Long,
        val sessionGeneration: Long,
        val cancellationEpoch: Long,
        val worldEpoch: Long
    ) {
        init {
            require(cognitiveTaskId > 0L && ledgerTaskId > 0L && cognitiveTaskId != ledgerTaskId) {
                "DISTINCT_TASK_IDS"
            }
            require(sessionGeneration >= 0L && cancellationEpoch >= 0L && worldEpoch > 0L) {
                "INVALID_COGNITIVE_IDENTITY"
            }
        }
    }

    data class ResultRef(
        val ledger: TaskEvidenceLedger.Snapshot?,
        val typedEvidence: VoiceTaskTrace.Evidence?,
        /** Caller claim. This bridge never accepts it. */
        val claimedConfirmed: Boolean
    )

    data class Input(
        val shadow: ShadowRef,
        val cognitive: CognitiveRef,
        val currentCancellationEpoch: Long,
        val currentSessionGeneration: Long,
        val currentRequestGeneration: Long,
        /** Caller-rechecked MeaningToken revision, separate from world epoch and generation. */
        val currentMeaningRevision: Long,
        val result: ResultRef,
        val active: Boolean
    )

    enum class Rejection {
        INACTIVE, CANCELLED, STALE_SESSION, STALE_REQUEST, STALE_MEANING, EPOCH_MISMATCH,
        ID_ALIAS, CONTRADICTED_RESULT, FALSE_CONFIRMATION, CLOUD_ROUTE
    }

    sealed interface Verdict {
        data object Disabled : Verdict
        data class Rejected(val reason: Rejection) : Verdict
        class Continuity internal constructor(
            val shadow: ShadowRef,
            val cognitive: CognitiveRef,
            val ledger: TaskEvidenceLedger.Snapshot?,
            val typedEvidence: VoiceTaskTrace.Evidence?
        ) : Verdict {
            /** Always the shadow token's origin. Not independently mutable. */
            val meaningOrigin: MeaningOrigin get() = shadow.meaningOrigin
            val authorityGranted: Boolean = false
            val deviceEffectVerified: Boolean = false
            val androidDispatched: Boolean = false
            val taskCompleted: Boolean = false
            /** A passed snapshot is not a device confirmation. */
            val resultConfirmed: Boolean = false

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (other !is Continuity) return false
                return shadow == other.shadow && cognitive == other.cognitive &&
                    ledger == other.ledger && typedEvidence == other.typedEvidence
            }

            override fun hashCode(): Int =
                arrayOf(shadow, cognitive, ledger, typedEvidence).contentHashCode()

            fun cycleIdentity(): IsolatedCognitiveCycle.Identity = IsolatedCognitiveCycle.Identity(
                cognitive.cognitiveTaskId,
                cognitive.ledgerTaskId,
                cognitive.sessionGeneration,
                cognitive.cancellationEpoch,
                cognitive.worldEpoch
            )

            fun evidenceTaskRef(): CognitiveEvidenceReview.TaskRef = CognitiveEvidenceReview.TaskRef(
                cognitive.cognitiveTaskId,
                cognitive.ledgerTaskId,
                cognitive.cancellationEpoch
            )

            /** The step contract receives the cognitive id, never the shadow or ledger id. */
            val handoffTaskId: Long get() = cognitive.cognitiveTaskId
            val handoffExpectedCancellationEpoch: Long get() = cognitive.cancellationEpoch

            /**
             * A Continuity is a frozen snapshot. A handoff must explicitly
             * sample the current task state again, never reuse the captured
             * cancellation epoch as if it were the observed live value.
             * This is caller-supplied consistency, not authentication or a permit.
             */
            data class HandoffRef(
                val taskId: Long,
                val expectedCancellationEpoch: Long,
                val observedCancellationEpoch: Long
            ) {
                val authorityGranted: Boolean get() = false
                val deviceEffectVerified: Boolean get() = false
            }

            fun handoffIfCurrent(
                active: Boolean,
                currentCancellationEpoch: Long,
                currentSessionGeneration: Long,
                currentRequestGeneration: Long,
                currentMeaningRevision: Long
            ): HandoffRef? {
                if (!active ||
                    currentCancellationEpoch != cognitive.cancellationEpoch ||
                    currentCancellationEpoch != shadow.cancellationEpoch ||
                    currentSessionGeneration != cognitive.sessionGeneration ||
                    currentRequestGeneration != shadow.requestGeneration ||
                    currentMeaningRevision != shadow.meaningRevision) return null
                return HandoffRef(cognitive.cognitiveTaskId,
                    cognitive.cancellationEpoch, currentCancellationEpoch)
            }
        }
    }

    fun runtimeEntry(): Verdict = Verdict.Disabled

    fun inspect(input: Input): Verdict {
        if (LIVE_INTEGRATION_ENABLED) return Verdict.Disabled
        val shadow = input.shadow
        val cognitive = input.cognitive
        if (shadow.taskId == cognitive.cognitiveTaskId || shadow.taskId == cognitive.ledgerTaskId) {
            return Verdict.Rejected(Rejection.ID_ALIAS)
        }
        if (!input.active) return Verdict.Rejected(Rejection.INACTIVE)
        if (shadow.cancellationEpoch != cognitive.cancellationEpoch) {
            return Verdict.Rejected(Rejection.EPOCH_MISMATCH)
        }
        if (input.currentCancellationEpoch != shadow.cancellationEpoch) {
            return Verdict.Rejected(Rejection.CANCELLED)
        }
        if (input.currentSessionGeneration != cognitive.sessionGeneration) {
            return Verdict.Rejected(Rejection.STALE_SESSION)
        }
        if (input.currentRequestGeneration != shadow.requestGeneration) {
            return Verdict.Rejected(Rejection.STALE_REQUEST)
        }
        // A clarification can advance MeaningToken.revision without changing
        // the task ID, request generation or cancellation epoch.
        if (input.currentMeaningRevision != shadow.meaningRevision) {
            return Verdict.Rejected(Rejection.STALE_MEANING)
        }
        val ledger = input.result.ledger
        if (ledger != null && ledger.id != cognitive.ledgerTaskId) {
            return Verdict.Rejected(Rejection.ID_ALIAS)
        }
        // A cloud snapshot is never eligible for this local continuity handoff,
        // including FAILED/RETURNED_UNVERIFIED. Review it in the existing ledger path.
        if (ledger?.route == TaskEvidenceLedger.Route.CLOUD) {
            return Verdict.Rejected(Rejection.CLOUD_ROUTE)
        }
        // An inconsistent caller-supplied receipt summary must not cross the
        // read-only continuity boundary, even when the task is unverified.
        if (ledger != null) {
            // Preserve the monotonic ledger time contract across this read-only
            // boundary; caller-created snapshots have no constructor validation.
            if (ledger.startedAtMs < 0 || ledger.updatedAtMs < ledger.startedAtMs ||
                (ledger.durationMs != null &&
                    (ledger.durationMs < 0 || ledger.durationMs > ledger.updatedAtMs - ledger.startedAtMs))) {
                return Verdict.Rejected(Rejection.CONTRADICTED_RESULT)
            }
            val receipts = ledger.actionReceipts
            val counts = listOf(receipts.stateConfirmed, receipts.returnedUnverified,
                receipts.blocked, receipts.failed, receipts.cancelled)
            if (receipts.total !in 0..MAX_ACTION_RECEIPTS ||
                counts.any { it !in 0..MAX_ACTION_RECEIPTS } ||
                counts.sumOf { it.toLong() } != receipts.total.toLong()) {
                return Verdict.Rejected(Rejection.CONTRADICTED_RESULT)
            }
        }
        val typed = input.result.typedEvidence
        if (ledger != null && typed != null && ledger.evidence != typed) {
            return Verdict.Rejected(Rejection.CONTRADICTED_RESULT)
        }
        if (input.result.claimedConfirmed || falseConfirmation(shadow, ledger, typed)) {
            return Verdict.Rejected(Rejection.FALSE_CONFIRMATION)
        }
        // UNKNOWN is the ledger's pre-routing state, not proof of a local
        // outcome. Empty pending snapshots are safe to observe; terminal
        // outcomes and action receipts require an explicit LOCAL route.
        if (ledger?.route == TaskEvidenceLedger.Route.UNKNOWN &&
            (ledger.status != TaskEvidenceLedger.Status.RUNNING &&
                ledger.status != TaskEvidenceLedger.Status.WAITING_CONFIRMATION ||
                ledger.actionReceipts.total != 0)) {
            return Verdict.Rejected(Rejection.CONTRADICTED_RESULT)
        }
        // A typed terminal outcome without its task ledger cannot be linked to
        // this task. An absent ledger may carry only no evidence, never a
        // caller-supplied result. This is still read-only, not authentication.
        if (ledger == null && typed != null && typed != VoiceTaskTrace.Evidence.NONE) {
            return Verdict.Rejected(Rejection.CONTRADICTED_RESULT)
        }
        // Status and evidence are separately caller-constructible. A failed,
        // blocked or cancelled task must not carry another outcome across the
        // read-only boundary. Keep false-confirmation rejection higher priority.
        if (ledger != null) {
            val expectedEvidence = when (ledger.status) {
                TaskEvidenceLedger.Status.RUNNING, TaskEvidenceLedger.Status.WAITING_CONFIRMATION ->
                    VoiceTaskTrace.Evidence.NONE
                TaskEvidenceLedger.Status.STATE_CONFIRMED,
                TaskEvidenceLedger.Status.GOAL_OBSERVED -> VoiceTaskTrace.Evidence.STATE_CONFIRMED
                TaskEvidenceLedger.Status.RETURNED_UNVERIFIED -> VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED
                TaskEvidenceLedger.Status.BLOCKED -> VoiceTaskTrace.Evidence.BLOCKED
                TaskEvidenceLedger.Status.FAILED -> VoiceTaskTrace.Evidence.FAILED
                TaskEvidenceLedger.Status.CANCELLED -> VoiceTaskTrace.Evidence.CANCELLED
            }
            if (ledger.evidence != expectedEvidence) {
                return Verdict.Rejected(Rejection.CONTRADICTED_RESULT)
            }
        }
        return Verdict.Continuity(shadow, cognitive, ledger, typed)
    }

    private fun falseConfirmation(
        shadow: ShadowRef,
        ledger: TaskEvidenceLedger.Snapshot?,
        typed: VoiceTaskTrace.Evidence?
    ): Boolean {
        val ledgerClaims = ledger != null && (
            ledger.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED ||
                ledger.status == TaskEvidenceLedger.Status.STATE_CONFIRMED
            )
        val typedClaims = typed == VoiceTaskTrace.Evidence.STATE_CONFIRMED
        if (!ledgerClaims && !typedClaims) return false
        if (shadow.meaningOrigin != MeaningOrigin.USER_TURN) return true
        if (ledger == null || typed != VoiceTaskTrace.Evidence.STATE_CONFIRMED) return true
        val receipts = ledger.actionReceipts
        return ledger.route != TaskEvidenceLedger.Route.LOCAL ||
            ledger.status != TaskEvidenceLedger.Status.STATE_CONFIRMED ||
            ledger.evidence != VoiceTaskTrace.Evidence.STATE_CONFIRMED ||
            receipts.total <= 0 ||
            receipts.stateConfirmed != receipts.total ||
            receipts.returnedUnverified != 0 ||
            receipts.blocked != 0 ||
            receipts.failed != 0 ||
            receipts.cancelled != 0
    }
}
