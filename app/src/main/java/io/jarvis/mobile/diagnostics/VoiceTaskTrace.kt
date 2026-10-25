package io.jarvis.mobile.diagnostics

import java.util.ArrayDeque

/**
 * Privacy-first, process-local flight recorder for the voice pipeline.
 * Only fixed enums, task IDs, monotonic timestamps and platform error codes are stored.
 * Never put transcripts, contact data, model replies or exception messages here.
 * A returned model response is not proof of a completed Android action.
 */
object VoiceTaskTrace {
    enum class Event {
        TASK_STARTED, STT_ERROR, STT_EMPTY, STT_RESULT,
        STOP_PHRASE, WAKE_MISSING, WAKE_ONLY, WAKE_WINDOW,
        CONFIRMATION_ACCEPTED, CONFIRMATION_CANCELLED,
        AUTH_MISSING, OWNER_DENIED, BUSY, ROUTE_LOCAL, ROUTE_CLOUD, CLOUD_DISABLED,
        ACTION_RETURNED, GOAL_OBSERVED, MODEL_RETURNED, PREFLIGHT_BLOCKED, CONFIRMATION_REQUIRED,
        MODEL_UNAVAILABLE, WORKER_FAILED, CANCELLED, STALE_DISCARDED,
        TTS_STOPPED_REARMED, TTS_WATCHDOG_REARMED
    }

    enum class Evidence {
        NONE, STATE_CONFIRMED, RETURNED_UNVERIFIED, FAILED, BLOCKED, CANCELLED
    }

    data class Entry(
        val taskId: Long,
        val monotonicMs: Long,
        val event: Event,
        val evidence: Evidence,
        val code: Int
    )

    private const val CAPACITY = 48
    private val events = ArrayDeque<Entry>(CAPACITY)
    private var nextTaskId = 0L

    @Synchronized
    fun begin(): Long {
        nextTaskId += 1L
        append(nextTaskId, Event.TASK_STARTED, Evidence.NONE, 0)
        return nextTaskId
    }

    @Synchronized
    fun note(
        taskId: Long,
        event: Event,
        evidence: Evidence = Evidence.NONE,
        code: Int = 0
    ) {
        append(taskId.coerceAtLeast(0L), event, evidence, code)
    }

    @Synchronized
    fun recent(limit: Int = 12): List<Entry> =
        events.toList().takeLast(limit.coerceIn(0, CAPACITY))

    fun diagnostic(): String = recent(10).joinToString(separator = "; ") { entry ->
        buildString {
            append('#').append(entry.taskId).append(':').append(entry.event.name)
            if (entry.evidence != Evidence.NONE) append('/').append(entry.evidence.name)
            if (entry.code != 0) append('(').append(entry.code).append(')')
        }
    }.ifBlank { "no voice tasks recorded in this process" }

    /**
     * Complete bounded event snapshot for an explicitly requested diagnostic.
     * No audio, transcripts, model output, arguments or secrets are retained.
     * Offsets are relative to the oldest retained event, not wall-clock time.
     */
    fun detailedDiagnostic(): String {
        val snapshot = recent(CAPACITY)
        if (snapshot.isEmpty()) return "no voice events recorded in this process"
        val firstMs = snapshot.first().monotonicMs
        return snapshot.joinToString("\n") { entry ->
            buildString {
                append("t+").append((entry.monotonicMs - firstMs).coerceAtLeast(0L))
                append("ms task=").append(entry.taskId)
                append(" event=").append(entry.event.name)
                append(" evidence=").append(entry.evidence.name)
                if (entry.code != 0) append(" code=").append(entry.code)
            }
        }
    }

    /** For deterministic tests only; production must not erase evidence on demand. */
    @Synchronized
    internal fun resetForTest() {
        events.clear()
        nextTaskId = 0L
    }

    private fun append(taskId: Long, event: Event, evidence: Evidence, code: Int) {
        if (events.size == CAPACITY) events.removeFirst()
        events.addLast(
            Entry(taskId, System.nanoTime() / 1_000_000L, event, evidence, code)
        )
    }
}
