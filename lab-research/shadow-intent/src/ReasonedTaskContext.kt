package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.CommandIntent

/**
 * Offline, immutable reasoning context for one current task. It has no Android
 * executor, no persistence, and cannot turn a model reply into device evidence.
 *
 * An EXECUTION_ADAPTER origin is a simulation contract, NOT authentication:
 * production wiring must construct receipts from existing typed device evidence,
 * never from a model, UI string, or stored memory.
 */
object ReasonedTaskContext {
    private const val MAX_STEPS = 4

    enum class Phase {
        ANSWER_ONLY, ACKNOWLEDGE_PROHIBITION, CLARIFY, DEFER,
        AWAITING_EVIDENCE, RESULT_UNVERIFIED, EVIDENCE_READY_FOR_REVIEW,
        WAITING_OWNER_CONFIRMATION, BLOCKED, FAILED, CANCELLED
    }

    enum class Origin { MODEL, EXECUTION_ADAPTER }
    enum class Outcome { STATE_CONFIRMED, RETURNED_UNVERIFIED, BLOCKED, FAILED, CANCELLED }

    data class Snapshot(
        val taskId: Long,
        val epoch: Long,
        val intent: CommandIntent,
        val phase: Phase,
        val expectedSteps: Int,
        val receipts: List<Outcome?>,
        val modelReturned: Boolean = false
    ) {
        val confirmedSteps: Int get() = receipts.count { it == Outcome.STATE_CONFIRMED }
        val needsExecutionReview: Boolean get() = phase == Phase.EVIDENCE_READY_FOR_REVIEW
    }

    sealed interface Event {
        val taskId: Long
        val epoch: Long

        data class ModelReturned(override val taskId: Long, override val epoch: Long) : Event
        data class OwnerConfirmationRequired(override val taskId: Long, override val epoch: Long) : Event
        data class Stop(override val taskId: Long, override val epoch: Long) : Event
        data class Receipt(
            override val taskId: Long,
            override val epoch: Long,
            val step: Int,
            val outcome: Outcome,
            val origin: Origin
        ) : Event
    }

    fun begin(taskId: Long, epoch: Long, decision: LogicalIntentCandidate.Decision, expectedSteps: Int): Snapshot {
        require(taskId > 0 && epoch > 0) { "INVALID_TASK_IDENTITY" }
        val phase = when (decision.nextStep) {
            LogicalIntentCandidate.NextStep.ANSWER -> Phase.ANSWER_ONLY
            LogicalIntentCandidate.NextStep.ACKNOWLEDGE_PROHIBITION -> Phase.ACKNOWLEDGE_PROHIBITION
            LogicalIntentCandidate.NextStep.CLARIFY -> Phase.CLARIFY
            LogicalIntentCandidate.NextStep.DEFER_TO_AGENT -> Phase.DEFER
            LogicalIntentCandidate.NextStep.CONSIDER_ACTION -> Phase.AWAITING_EVIDENCE
        }
        if (phase == Phase.AWAITING_EVIDENCE) {
            require(decision.speechAct == LogicalIntentCandidate.SpeechAct.REQUEST &&
                expectedSteps in 1..MAX_STEPS) { "INVALID_ACTION_PLAN" }
        } else {
            require(expectedSteps == 0) { "NON_ACTION_PLAN_MUST_BE_EMPTY" }
        }
        return Snapshot(taskId, epoch, decision.intent, phase, expectedSteps, List(expectedSteps) { null })
    }

    /** Out-of-epoch, late or duplicate events are ignored, never applied to a different task. */
    fun advance(current: Snapshot, event: Event): Snapshot {
        if (event.taskId != current.taskId || event.epoch != current.epoch) return current
        if (current.phase in setOf(
                Phase.ANSWER_ONLY, Phase.ACKNOWLEDGE_PROHIBITION, Phase.CLARIFY, Phase.DEFER,
                Phase.EVIDENCE_READY_FOR_REVIEW, Phase.BLOCKED, Phase.FAILED, Phase.CANCELLED
            )) return current
        if (event is Event.Stop) return current.copy(phase = Phase.CANCELLED)
        if (current.phase == Phase.WAITING_OWNER_CONFIRMATION) return current
        return when (event) {
            is Event.ModelReturned -> current.copy(
                modelReturned = true,
                phase = Phase.RESULT_UNVERIFIED
            )
            is Event.OwnerConfirmationRequired -> current.copy(phase = Phase.WAITING_OWNER_CONFIRMATION)
            is Event.Stop -> current // processed above
            is Event.Receipt -> receipt(current, event)
        }
    }

    private fun receipt(current: Snapshot, event: Event.Receipt): Snapshot {
        if (event.origin != Origin.EXECUTION_ADAPTER || event.step !in 1..current.expectedSteps) return current
        val at = event.step - 1
        if (current.receipts[at] == Outcome.STATE_CONFIRMED) return current
        return when (event.outcome) {
            Outcome.BLOCKED -> current.copy(phase = Phase.BLOCKED)
            Outcome.FAILED -> current.copy(phase = Phase.FAILED)
            Outcome.CANCELLED -> current.copy(phase = Phase.CANCELLED)
            Outcome.RETURNED_UNVERIFIED, Outcome.STATE_CONFIRMED -> {
                val updated = current.receipts.toMutableList()
                updated[at] = event.outcome
                current.copy(
                    receipts = updated.toList(),
                    phase = when {
                        updated.all { it == Outcome.STATE_CONFIRMED } -> Phase.EVIDENCE_READY_FOR_REVIEW
                        event.outcome == Outcome.RETURNED_UNVERIFIED || current.modelReturned -> Phase.RESULT_UNVERIFIED
                        else -> Phase.AWAITING_EVIDENCE
                    }
                )
            }
        }
    }
}
