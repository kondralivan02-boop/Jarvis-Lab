package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger

/** Lab-only clock-domain read-only preflight. All samples are caller claims, not attestation. */
object CognitiveClockDomainBridge {
    const val LIVE_INTEGRATION_ENABLED = false
    private const val MAX_SKEW_CHANGE_MS = 50L
    private const val MAX_WINDOW_MS = 60_000L

    data class PairSample(val nanoTimeMs: Long, val elapsedRealtimeMs: Long)
    enum class Rejection { INVALID_SAMPLE, CLOCK_DRIFT_OR_SUSPEND, LEDGER_OUTSIDE_WINDOW, OVERFLOW }
    sealed interface Verdict {
        data object Disabled : Verdict
        data class Rejected(val reason: Rejection) : Verdict
        class Reviewed internal constructor(val advisory: CognitiveEvidenceReview.Advisory) : Verdict {
            val authorityGranted = false
            val deviceEffectVerified = false
            val taskCompleted = false
        }
    }
    fun runtimeEntry(): Verdict = Verdict.Disabled

    /** Bracket a real ledger task with paired nanoTime and elapsedRealtime readings.
     * Reject clock drift (including Android suspend) rather than accepting a false
     * ledger-to-world time correlation. No execution, permission or native evidence.
     */
    fun inspectReadOnly(
        input: CognitiveEvidenceReview.Input,
        before: PairSample,
        after: PairSample,
        active: () -> Boolean
    ): Verdict {
        fun reject(reason: Rejection) = Verdict.Rejected(reason)
        if (!active()) return reject(Rejection.INVALID_SAMPLE)
        val ledger = input.ledger ?: return reject(Rejection.LEDGER_OUTSIDE_WINDOW)
        if (before.nanoTimeMs < 0 || before.elapsedRealtimeMs < 0 ||
            after.nanoTimeMs < before.nanoTimeMs ||
            after.elapsedRealtimeMs < before.elapsedRealtimeMs ||
            after.nanoTimeMs - before.nanoTimeMs > MAX_WINDOW_MS ||
            after.elapsedRealtimeMs - before.elapsedRealtimeMs > MAX_WINDOW_MS)
            return reject(Rejection.INVALID_SAMPLE)
        val startOffset = safeSubtract(before.elapsedRealtimeMs, before.nanoTimeMs)
            ?: return reject(Rejection.OVERFLOW)
        val endOffset = safeSubtract(after.elapsedRealtimeMs, after.nanoTimeMs)
            ?: return reject(Rejection.OVERFLOW)
        val drift = safeSubtract(endOffset, startOffset) ?: return reject(Rejection.OVERFLOW)
        if (drift < -MAX_SKEW_CHANGE_MS || drift > MAX_SKEW_CHANGE_MS)
            return reject(Rejection.CLOCK_DRIFT_OR_SUSPEND)
        if (ledger.startedAtMs < before.nanoTimeMs || ledger.updatedAtMs < ledger.startedAtMs ||
            ledger.updatedAtMs > after.nanoTimeMs)
            return reject(Rejection.LEDGER_OUTSIDE_WINDOW)
        val started = safeAdd(ledger.startedAtMs, startOffset) ?: return reject(Rejection.OVERFLOW)
        val updated = safeAdd(ledger.updatedAtMs, startOffset) ?: return reject(Rejection.OVERFLOW)
        if (started < before.elapsedRealtimeMs || updated > after.elapsedRealtimeMs ||
            updated < started) return reject(Rejection.LEDGER_OUTSIDE_WINDOW)
        if (!active()) return reject(Rejection.INVALID_SAMPLE)
        // The existing evidence review retains task ID, STOP, receipt and world checks.
        val advice = CognitiveEvidenceReview.inspect(input.copy(
            nowMs = after.elapsedRealtimeMs,
            ledger = ledger.copy(startedAtMs = started, updatedAtMs = updated)), active)
        return Verdict.Reviewed(advice)
    }
    private fun safeAdd(a: Long, b: Long): Long? =
        try { Math.addExact(a, b) } catch (_: ArithmeticException) { null }
    private fun safeSubtract(a: Long, b: Long): Long? =
        try { Math.subtractExact(a, b) } catch (_: ArithmeticException) { null }
}
