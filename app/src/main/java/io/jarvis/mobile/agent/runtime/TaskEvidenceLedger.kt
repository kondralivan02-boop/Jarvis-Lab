package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.diagnostics.LocalActionEvidence
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import java.util.LinkedHashMap

/**
 * Passive, in-process task ledger. No speech, arguments, model text, contacts or screenshots.
 * A model response, a successful dispatch and verified device state are different facts.
 * This is not a persistent memory store or a replacement for Android safety gates.
 */
object TaskEvidenceLedger {
    enum class Route { UNKNOWN, LOCAL, CLOUD }
    /** Where a proposed meaning originated; never a permission or a training label. */
    enum class MeaningOrigin { NONE, LOCAL_RULE, LOCAL_BRAIN }
    enum class Status {
        RUNNING, WAITING_CONFIRMATION, GOAL_OBSERVED, STATE_CONFIRMED, RETURNED_UNVERIFIED,
        BLOCKED, FAILED, CANCELLED
    }

    /**
     * Per-action outcomes captured independently of the task's final model reply.
     * No action arguments, speech or Android result strings are retained.
     */
    data class ActionReceipts(
        val total: Int = 0,
        val stateConfirmed: Int = 0,
        val returnedUnverified: Int = 0,
        val blocked: Int = 0,
        val failed: Int = 0,
        val cancelled: Int = 0
    ) {
        fun add(evidence: VoiceTaskTrace.Evidence): ActionReceipts = when (evidence) {
            VoiceTaskTrace.Evidence.NONE -> this
            VoiceTaskTrace.Evidence.STATE_CONFIRMED ->
                copy(total = total + 1, stateConfirmed = stateConfirmed + 1)
            VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED ->
                copy(total = total + 1, returnedUnverified = returnedUnverified + 1)
            VoiceTaskTrace.Evidence.BLOCKED ->
                copy(total = total + 1, blocked = blocked + 1)
            VoiceTaskTrace.Evidence.FAILED ->
                copy(total = total + 1, failed = failed + 1)
            VoiceTaskTrace.Evidence.CANCELLED ->
                copy(total = total + 1, cancelled = cancelled + 1)
        }
    }

    data class Snapshot(
        val id: Long,
        val route: Route,
        val status: Status,
        val evidence: VoiceTaskTrace.Evidence,
        val updatedAtMs: Long,
        val startedAtMs: Long,
        val durationMs: Long? = null,
        val hadConfirmation: Boolean = false,
        val actionReceipts: ActionReceipts = ActionReceipts(),
        val meaningOrigin: MeaningOrigin = MeaningOrigin.NONE
    )

    private const val MAX_TASKS = 32
    private val tasks = LinkedHashMap<Long, Snapshot>()

    @Synchronized
    fun begin(id: Long) {
        require(id > 0L)
        if (tasks.containsKey(id)) return
        val now = clock()
        tasks[id] = Snapshot(id, Route.UNKNOWN, Status.RUNNING, VoiceTaskTrace.Evidence.NONE, now, now)
        while (tasks.size > MAX_TASKS) tasks.remove(tasks.keys.first())
    }

    @Synchronized
    fun route(id: Long, route: Route) = mutate(id) { current ->
        if (current.status != Status.RUNNING) current else current.copy(route = route)
    }

    /** Retains a typed hypothesis source on the SAME bounded voice task. */
    @Synchronized
    fun meaningOrigin(id: Long, origin: MeaningOrigin) = mutate(id) { current ->
        if (current.status != Status.RUNNING || origin == MeaningOrigin.NONE ||
            current.meaningOrigin != MeaningOrigin.NONE) current
        else current.copy(meaningOrigin = origin)
    }

    /**
     * A real Android observation twice confirmed a neural goal ALREADY true.
     * No Android action was dispatched. Keep this distinct from action receipts.
     * The trusted native adapter and liveness checks must precede this call.
     */
    @Synchronized
    fun goalObserved(id: Long) = mutate(id) { current ->
        if (current.status != Status.RUNNING || current.route != Route.LOCAL ||
            current.meaningOrigin != MeaningOrigin.LOCAL_BRAIN) current
        else current.copy(
            status = Status.GOAL_OBSERVED,
            evidence = VoiceTaskTrace.Evidence.STATE_CONFIRMED
        )
    }

    @Synchronized
    fun pendingConfirmation(id: Long) = mutate(id) { current ->
        if (current.status != Status.RUNNING) current else current.copy(
            status = Status.WAITING_CONFIRMATION,
            hadConfirmation = true
        )
    }

    @Synchronized
    fun localResult(id: Long, action: Action, result: Result<String>) = mutate(id) { current ->
        if (terminal(current.status)) current else {
            val evidence = LocalActionEvidence.classify(action, result)
            current.copy(
                status = statusFor(evidence),
                evidence = evidence,
                actionReceipts = current.actionReceipts.add(evidence)
            )
        }
    }

    /**
     * Record the actual typed result of a voice-cloud Android action. Never
     * promote the whole multi-step task to STATE_CONFIRMED from one action.
     * Ignore absent/terminal tasks and late receipts from cancelled workers.
     */
    @Synchronized
    fun recordActionResult(id: Long, action: Action, result: Result<String>) = mutate(id) { current ->
        if (terminal(current.status)) current else current.copy(
            actionReceipts = current.actionReceipts.add(LocalActionEvidence.classify(action, result))
        )
    }

    /** Cloud text is never promoted to STATE_CONFIRMED without typed action receipts. */
    @Synchronized
    fun modelReturned(id: Long) = mutate(id) { current ->
        if (terminal(current.status)) current else current.copy(
            status = Status.RETURNED_UNVERIFIED,
            evidence = VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED
        )
    }

    @Synchronized
    fun blocked(id: Long) = conclude(id, Status.BLOCKED, VoiceTaskTrace.Evidence.BLOCKED)

    @Synchronized
    fun failed(id: Long) = conclude(id, Status.FAILED, VoiceTaskTrace.Evidence.FAILED)

    @Synchronized
    fun cancelled(id: Long) = conclude(id, Status.CANCELLED, VoiceTaskTrace.Evidence.CANCELLED)

    @Synchronized
    fun get(id: Long): Snapshot? = tasks[id]

    @Synchronized
    fun recent(limit: Int = 8): List<Snapshot> = tasks.values.toList().takeLast(limit.coerceIn(0, MAX_TASKS))

    @Synchronized
    fun diagnostic(): String = recent().joinToString("; ") {
        "#${it.id}:${it.route.name}/${it.status.name}"
    }.ifBlank { "no task evidence in this process" }

    /**
     * Passive, bounded ledger export. Never includes commands, action
     * arguments, user data, model replies or credential material.
     */
    @Synchronized
    fun detailedDiagnostic(): String = recent(MAX_TASKS).joinToString("\n") { entry ->
        buildString {
            append("task=").append(entry.id)
            append(" route=").append(entry.route.name)
            append(" status=").append(entry.status.name)
            append(" evidence=").append(entry.evidence.name)
            append(" meaning_origin=").append(entry.meaningOrigin.name)
            append(" duration_ms=").append(entry.durationMs?.toString() ?: "pending")
            append(" confirmation=").append(entry.hadConfirmation)
            append(" actions_total=").append(entry.actionReceipts.total)
            append(" actions_state_confirmed=").append(entry.actionReceipts.stateConfirmed)
            append(" actions_unverified=").append(entry.actionReceipts.returnedUnverified)
            append(" actions_blocked=").append(entry.actionReceipts.blocked)
            append(" actions_failed=").append(entry.actionReceipts.failed)
            append(" actions_cancelled=").append(entry.actionReceipts.cancelled)
            append(" elapsed_since_start_ms=")
                .append((entry.updatedAtMs - entry.startedAtMs).coerceAtLeast(0L))
        }
    }.ifBlank { "no task evidence in this process" }

    /**
     * Time from entering the voice command path to terminal return.
     * Excludes human-confirmed tasks, which include unbounded user waiting.
     * Only the latest bounded in-process outcomes are sampled.
     * Excludes STT/wake-word detection and final TTS; cloud time includes network wait,
     * but does not isolate network vs model latency.
     */
    @Synchronized
    fun latencyDiagnostic(): String {
        val completed = tasks.values.filter {
            !it.hadConfirmation &&
                it.durationMs != null &&
                (it.status == Status.STATE_CONFIRMED || it.status == Status.RETURNED_UNVERIFIED)
        }
        fun summary(route: Route): String {
            val values = completed.filter { it.route == route }
                .mapNotNull { it.durationMs }
                .sorted()
            if (values.isEmpty()) return "${route.name.lowercase()}_n=0"
            fun percentile(numerator: Int, denominator: Int): Long =
                values[((values.size - 1) * numerator) / denominator]
            return "${route.name.lowercase()}_n=${values.size}" +
                " p50_ms=${percentile(1, 2)} p90_ms=${percentile(9, 10)}"
        }
        return summary(Route.LOCAL) + "; " + summary(Route.CLOUD)
    }

    @Synchronized
    internal fun resetForTest() = tasks.clear()

    private fun conclude(id: Long, status: Status, evidence: VoiceTaskTrace.Evidence) = mutate(id) { current ->
        if (terminal(current.status)) current else current.copy(status = status, evidence = evidence)
    }

    private fun mutate(id: Long, operation: (Snapshot) -> Snapshot) {
        val current = tasks[id] ?: return
        val next = operation(current)
        if (next != current) {
            val now = clock()
            tasks[id] = next.copy(
                updatedAtMs = now,
                durationMs = if (!terminal(current.status) && terminal(next.status)) {
                    (now - current.startedAtMs).coerceAtLeast(0L)
                } else {
                    current.durationMs
                }
            )
        }
    }

    private fun statusFor(evidence: VoiceTaskTrace.Evidence): Status = when (evidence) {
        VoiceTaskTrace.Evidence.STATE_CONFIRMED -> Status.STATE_CONFIRMED
        VoiceTaskTrace.Evidence.FAILED -> Status.FAILED
        VoiceTaskTrace.Evidence.BLOCKED -> Status.BLOCKED
        VoiceTaskTrace.Evidence.CANCELLED -> Status.CANCELLED
        else -> Status.RETURNED_UNVERIFIED
    }

    private fun terminal(status: Status): Boolean = when (status) {
        Status.RUNNING, Status.WAITING_CONFIRMATION -> false
        else -> true
    }

    private fun clock(): Long = System.nanoTime() / 1_000_000L
}
