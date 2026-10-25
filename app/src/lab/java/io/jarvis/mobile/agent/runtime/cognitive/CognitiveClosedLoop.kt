package io.jarvis.mobile.agent.runtime.cognitive

import java.util.concurrent.CancellationException

/**
 * Lab-only host simulation of a bounded cognitive cycle. It is not wired into
 * AgentRuntime, ActionEngine, AndroidOperationAuthority, or the device.
 * In particular, a Port is caller-controlled and cannot attest provenance.
 */
object CognitiveClosedLoop {
    const val LIVE_INTEGRATION_ENABLED = false
    private const val MAX_ATTEMPTS = 3
    private const val MAX_FACTS = 64
    private val identifier = Regex("[a-z][a-z0-9_.-]{0,63}")

    data class Goal(val key: String, val value: String)
    data class Snapshot(val epoch: Long, val capturedAtMs: Long, val facts: Map<String, String>)
    data class Step(val id: String, val key: String, val predictedValue: String)
    data class Ticket(val taskId: Long, val cancellationEpoch: Long, val snapshotEpoch: Long, val stepId: String)
    enum class StopReason {
        CANCELLED, INVALID_SNAPSHOT, NO_PLAN, DENIED, EXECUTION_FAILED, BUDGET_EXHAUSTED, PORT_FAILURE
    }
    sealed interface Outcome {
        /** Merely a Port-supplied observation: no native provenance or causal attribution. */
        data class ObservedUnattributed(val attempts: Int, val finalEpoch: Long) : Outcome
        data class Stopped(val reason: StopReason, val attempts: Int) : Outcome
    }

    /**
     * Host diagnostic seam, NOT a second Android executor. Native integration
     * must use the existing AgentRuntime/ActionEngine and independently enforce
     * Android rights, approval, STOP and snapshot validity at actual dispatch.
     */
    interface Port {
        fun active(taskId: Long, cancellationEpoch: Long): Boolean
        fun observe(): Snapshot?
        fun propose(goal: Goal, snapshot: Snapshot): Step?
        fun authorize(ticket: Ticket, step: Step): Boolean
        fun execute(ticket: Ticket, step: Step): Boolean
    }

    /** Bounded read-only validation; no authorization, action or dispatch. */
    fun inspectSnapshot(raw: Snapshot, previousEpoch: Long = 0, previousTime: Long = -1): Snapshot? {
        val snapshot = raw.copy(facts = raw.facts.toMap())
        return snapshot.takeIf { it.epoch > previousEpoch && it.capturedAtMs >= 0 &&
            it.capturedAtMs >= previousTime && it.facts.size <= MAX_FACTS &&
            it.facts.all { (key, value) -> identifier.matches(key) && value.isNotBlank() && value.length <= 128 } }
    }

    /** Never called from the production agent. No external action authority. */
    fun simulate(taskId: Long, cancellationEpoch: Long, goal: Goal, port: Port): Outcome {
        if (taskId <= 0 || cancellationEpoch < 0 || !identifier.matches(goal.key) ||
            goal.value.isBlank() || goal.value.length > 128) {
            return Outcome.Stopped(StopReason.INVALID_SNAPSHOT, 0)
        }
        var previousEpoch = 0L
        var previousTime = -1L
        var attempts = 0
        try {
            while (true) {
                if (!port.active(taskId, cancellationEpoch)) return Outcome.Stopped(StopReason.CANCELLED, attempts)
                val raw = port.observe() ?: return Outcome.Stopped(StopReason.INVALID_SNAPSHOT, attempts)
                // Defensive copy: a caller-owned mutable map must not change
                // after inspection while the planner is using this generation.
                val snapshot = inspectSnapshot(raw, previousEpoch, previousTime)
                    ?: return Outcome.Stopped(StopReason.INVALID_SNAPSHOT, attempts)
                previousEpoch = snapshot.epoch
                previousTime = snapshot.capturedAtMs
                if (!port.active(taskId, cancellationEpoch)) return Outcome.Stopped(StopReason.CANCELLED, attempts)
                if (snapshot.facts[goal.key] == goal.value) {
                    return Outcome.ObservedUnattributed(attempts, snapshot.epoch)
                }
                if (attempts == MAX_ATTEMPTS) return Outcome.Stopped(StopReason.BUDGET_EXHAUSTED, attempts)
                val step = port.propose(goal, snapshot) ?: return Outcome.Stopped(StopReason.NO_PLAN, attempts)
                // Intermediate steps are allowed. The planner may require
                // several preconditions, but each step gets a fresh observation
                // and a fresh gate; no speculative chain receives permission.
                if (!identifier.matches(step.id) || !identifier.matches(step.key) ||
                    step.predictedValue.isBlank() || step.predictedValue.length > 128) {
                    return Outcome.Stopped(StopReason.NO_PLAN, attempts)
                }
                if (!port.active(taskId, cancellationEpoch)) return Outcome.Stopped(StopReason.CANCELLED, attempts)
                val ticket = Ticket(taskId, cancellationEpoch, snapshot.epoch, step.id)
                if (!port.authorize(ticket, step)) return Outcome.Stopped(StopReason.DENIED, attempts)
                if (!port.active(taskId, cancellationEpoch)) return Outcome.Stopped(StopReason.CANCELLED, attempts)
                attempts++
                if (!port.execute(ticket, step)) return Outcome.Stopped(StopReason.EXECUTION_FAILED, attempts)
                // Dispatch does not imply effect. Every subsequent iteration
                // must observe independently before replanning or reporting.
            }
        } catch (_: CancellationException) {
            return Outcome.Stopped(StopReason.CANCELLED, attempts)
        } catch (_: RuntimeException) {
            // A failing host port must not crash the agent or report success.
            return Outcome.Stopped(StopReason.PORT_FAILURE, attempts)
        }
    }
}
