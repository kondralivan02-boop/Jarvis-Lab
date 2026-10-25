package io.jarvis.mobile.diagnostics

import java.util.ArrayDeque

/**
 * Bounded, process-local timing evidence for planner-driven Android actions.
 * Records only stage enums, small counters, duration and typed outcomes.
 * It never retains commands, model output, application names or screen data.
 * A dispatched action is not verified device state.
 */
object AgentStepTelemetry {
    enum class Stage {
        SCREEN_OBSERVATION, TRANSITION_CHECK, VISION_CAPTURE,
        CLOUD_REQUEST, ACTION_DISPATCH, ACTION_EVIDENCE, UI_SETTLE
    }
    enum class Outcome {
        RETURNED, FAILED, STATE_CONFIRMED, RETURNED_UNVERIFIED,
        BLOCKED, CANCELLED, TARGET_OBSERVED, TARGET_NOT_OBSERVED
    }
    data class Entry(
        val runId: Long,
        val round: Int,
        val step: Int,
        val stage: Stage,
        val durationMs: Long,
        val outcome: Outcome
    )

    private const val CAPACITY = 96
    private const val MAX_DURATION_MS = 3_600_000L
    private val entries = ArrayDeque<Entry>(CAPACITY)
    private var nextRunId = 0L

    @Synchronized
    fun beginRun(): Long = ++nextRunId

    @Synchronized
    fun record(
        runId: Long,
        round: Int,
        step: Int,
        stage: Stage,
        durationMs: Long,
        outcome: Outcome = Outcome.RETURNED
    ) {
        if (runId <= 0L) return
        if (entries.size == CAPACITY) entries.removeFirst()
        entries.addLast(Entry(
            runId, round.coerceAtLeast(0), step.coerceAtLeast(0), stage,
            durationMs.coerceIn(0L, MAX_DURATION_MS), outcome
        ))
    }

    /** Records elapsed time even when a stage throws; never swallows the exception. */
    fun <T> measure(runId: Long, round: Int, step: Int, stage: Stage, block: () -> T): T {
        val start = System.nanoTime()
        var outcome = Outcome.RETURNED
        try {
            return block()
        } catch (error: Throwable) {
            outcome = if (error is InterruptedException ||
                error is java.util.concurrent.CancellationException) Outcome.CANCELLED
            else Outcome.FAILED
            throw error
        } finally {
            record(runId, round, step, stage,
                ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0L), outcome)
        }
    }

    @Synchronized
    fun recent(limit: Int = 32): List<Entry> =
        entries.toList().takeLast(limit.coerceIn(0, CAPACITY))

    /** No wall-clock times, free-form strings, inputs, tokens or error messages. */
    @Synchronized
    fun detailedDiagnostic(): String = recent(CAPACITY).joinToString("\n") { entry ->
        "run=" + entry.runId + " round=" + entry.round + " step=" + entry.step +
            " stage=" + entry.stage.name + " duration_ms=" + entry.durationMs +
            " outcome=" + entry.outcome.name
    }.ifBlank { "no cloud step timing recorded in this process" }

    @Synchronized
    internal fun resetForTest() {
        entries.clear()
        nextRunId = 0L
    }
}
