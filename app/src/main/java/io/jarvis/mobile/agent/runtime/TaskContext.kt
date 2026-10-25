package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-local identity for one experimental shadow task.
 *
 * This is not a second runtime, dispatcher, executor, or permission store.
 * [Task.taskId] is a stable positive id for a single request. It is distinct
 * from [Task.cancellationEpoch] (the captured STOP generation) and from
 * [Task.requestGeneration] (the freshness token that rejects stale callbacks).
 * Neither value is an Android observation or capture number.
 *
 * Nothing here is written to disk. After the process ends there is no ledger
 * that can turn a remembered taskId back into authority. [Task.authorityGranted]
 * is always false; this type cannot authorize Android work.
 *
 * Production entry: [LocalBrainShadowObserver], called only from
 * [AgentRuntime.matchLocal]. A missing shadow sink allocates no task.
 */
object TaskContext {
    enum class Stage { OPENED, QUEUED, INSPECTING, PUBLISHED, CANCELLED, CLOSED }

    data class Task(
        val taskId: Long,
        val cancellationEpoch: Long,
        val requestGeneration: Long,
        val stage: Stage
    ) {
        /** A shadow id is never an execution permit. There is no setter. */
        val authorityGranted: Boolean get() = false

        init {
            require(taskId > 0L) { "INVALID_TASK_ID" }
            require(cancellationEpoch >= 0L) { "INVALID_CANCELLATION_EPOCH" }
            require(requestGeneration > 0L) { "INVALID_REQUEST_GENERATION" }
        }
    }

    /** Structured shadow hypothesis, never a parsed command or an execution permit. */
    enum class Origin { USER_TURN, MODEL, CELL }
    data class Turn(val id: String, val origin: Origin) {
        init { require(id.isNotBlank() && id.length <= 128) }
    }
    data class Meaning(
        val downSteps: Int? = null,
        val conditions: List<String> = emptyList(),
        val negations: Set<String> = emptySet(),
        val order: List<String> = emptyList(),
        val unsupported: Set<String> = emptySet()
    ) {
        init {
            require(downSteps == null || downSteps in 1..10)
            require(listOf(conditions, negations, order, unsupported).all { values ->
                values.size <= 16 && values.all { it.isNotBlank() && it.length <= 128 }
            })
        }
    }
    data class MeaningToken(val processId: String, val taskId: Long,
        val generation: Long, val epoch: Long, val revision: Long)
    data class MeaningSnapshot(val token: MeaningToken, val meaning: Meaning, val turns: List<Turn>)

    private val processId = java.util.UUID.randomUUID().toString()
    private data class Slot(val generation: Long, val task: Task?, val meaning: MeaningSnapshot? = null)

    private val ids = AtomicLong(0L)
    private val slot = AtomicReference(Slot(0L, null))

    /** Opens one shadow task and supersedes any previous in-process task. */
    fun begin(cancellationEpoch: Long): Task {
        require(cancellationEpoch >= 0L) { "INVALID_CANCELLATION_EPOCH" }
        while (true) {
            val current = slot.get()
            val task = Task(
                taskId = ids.incrementAndGet(),
                cancellationEpoch = cancellationEpoch,
                requestGeneration = current.generation + 1L,
                stage = Stage.OPENED
            )
            if (slot.compareAndSet(current, Slot(task.requestGeneration, task))) return task
        }
    }

    /**
     * Shadow-only admission: recheck STOP inside the slot CAS loop.
     * An epoch checked by the caller may expire before task allocation;
     * a stale attempt must not replace a task opened by the newer epoch.
     */
    fun beginIfActive(cancellationEpoch: Long): Task? {
        if (cancellationEpoch < 0L) return null
        while (true) {
            val current = slot.get()
            if (!AgentCommandCancellation.isActive(cancellationEpoch)) return null
            val task = Task(
                taskId = ids.incrementAndGet(),
                cancellationEpoch = cancellationEpoch,
                requestGeneration = current.generation + 1L,
                stage = Stage.OPENED
            )
            if (slot.compareAndSet(current, Slot(task.requestGeneration, task))) {
                if (!AgentCommandCancellation.isActive(cancellationEpoch)) {
                    cancel(task)
                    return null
                }
                return task
            }
        }
    }

    /**
     * Moves the same task to the next non-terminal stage.
     * Returns null when the callback is stale or the transition is illegal.
     * The taskId does not change.
     */
    fun advance(task: Task, to: Stage): Task? {
        val from = when (to) {
            Stage.QUEUED -> Stage.OPENED
            Stage.INSPECTING -> Stage.QUEUED
            else -> return null
        }
        if (task.stage != from) return null
        return cas(task, to) { it.stage == from }
    }

    /**
     * Accepts one in-process inspection result for this task only.
     * A stale generation, a replaced task, or a different cancellation epoch
     * publishes nothing. The returned task still grants no Android authority.
     */
    fun publish(task: Task, currentEpoch: Long): Task? {
        // Equality with a caller-supplied epoch is not proof that STOP is inactive.
        // Reject a replayed snapshot, even when the caller forgot to refresh it.
        if (task.stage != Stage.INSPECTING || currentEpoch != task.cancellationEpoch ||
            !AgentCommandCancellation.isActive(currentEpoch)) {
            if (currentEpoch != task.cancellationEpoch ||
                !AgentCommandCancellation.isActive(task.cancellationEpoch)) cancel(task)
            return null
        }
        val published = cas(task, Stage.PUBLISHED) {
            it.stage == Stage.INSPECTING && AgentCommandCancellation.isActive(currentEpoch)
        }
        // A concurrent STOP after the CAS must not return a publishable receipt.
        if (!AgentCommandCancellation.isActive(currentEpoch)) {
            cancel(task)
            return null
        }
        return published
    }

    /** STOP / caller cancellation. Does not record a permission. */
    fun cancel(task: Task) {
        cas(task, Stage.CANCELLED) { it.stage != Stage.CLOSED && it.stage != Stage.CANCELLED }
    }

    /** Normal cleanup of the single live shadow task. Does not record a permission. */
    fun close(task: Task) {
        cas(task, Stage.CLOSED) { it.stage != Stage.CLOSED && it.stage != Stage.CANCELLED }
    }

    /** Drops the live task. Used when shadow mode turns off or the sink is replaced. */
    fun invalidateAll() {
        while (true) {
            val current = slot.get()
            if (slot.compareAndSet(current, Slot(current.generation + 1L, null))) return
        }
    }

    fun current(): Task? = slot.get().task

    /** Explicit structured input only. Origin labels are provenance, not authentication. */
    fun beginMeaning(task: Task, meaning: Meaning, turn: Turn, currentEpoch: Long): MeaningSnapshot? {
        if (turn.origin != Origin.USER_TURN || task.cancellationEpoch != currentEpoch ||
            !AgentCommandCancellation.isActive(currentEpoch)) return null
        val frozen = meaning.copy(
            conditions = java.util.Collections.unmodifiableList(ArrayList(meaning.conditions)),
            negations = java.util.Collections.unmodifiableSet(LinkedHashSet(meaning.negations)),
            order = java.util.Collections.unmodifiableList(ArrayList(meaning.order)),
            unsupported = java.util.Collections.unmodifiableSet(LinkedHashSet(meaning.unsupported)))
        while (true) {
            val current = slot.get()
            if (current.meaning != null || !live(current, task) ||
                !AgentCommandCancellation.isActive(currentEpoch)) return null
            val snapshot = MeaningSnapshot(MeaningToken(processId, task.taskId,
                task.requestGeneration, currentEpoch, 1), frozen, listOf(turn))
            if (slot.compareAndSet(current, current.copy(meaning = snapshot)))
                return snapshot.takeIf { AgentCommandCancellation.isActive(currentEpoch) }
        }
    }

    /** Fills only the missing quantity. A second turn cannot erase conditions or prohibitions. */
    fun clarifyMeaning(token: MeaningToken, downSteps: Int, turn: Turn, currentEpoch: Long): MeaningSnapshot? {
        if (turn.origin != Origin.USER_TURN || downSteps !in 1..10 ||
            !AgentCommandCancellation.isActive(currentEpoch)) return null
        while (true) {
            val current = slot.get()
            val previous = freshMeaning(current, token, currentEpoch) ?: return null
            if (previous.meaning.downSteps != null || previous.turns.any { it.id == turn.id }) return null
            val next = previous.copy(token = token.copy(revision = token.revision + 1),
                meaning = previous.meaning.copy(downSteps = downSteps),
                turns = java.util.Collections.unmodifiableList(previous.turns + turn))
            if (slot.compareAndSet(current, current.copy(meaning = next)))
                return next.takeIf { AgentCommandCancellation.isActive(currentEpoch) }
        }
    }

    fun meaning(token: MeaningToken, currentEpoch: Long): MeaningSnapshot? =
        freshMeaning(slot.get(), token, currentEpoch)

    fun isMeaningFresh(token: MeaningToken, currentEpoch: Long): Boolean = meaning(token, currentEpoch) != null

    /**
     * Read-only view of the live meaning on the current task, if still fresh.
     * Does not allocate, cancel, or advance ownership.
     */
    fun currentMeaningIfFresh(currentEpoch: Long): MeaningSnapshot? {
        val snap = slot.get().meaning ?: return null
        return meaning(snap.token, currentEpoch)
    }

    private fun live(current: Slot, task: Task): Boolean = current.task?.let {
        it.taskId == task.taskId && it.requestGeneration == task.requestGeneration &&
            it.cancellationEpoch == task.cancellationEpoch &&
            it.stage != Stage.CANCELLED && it.stage != Stage.CLOSED
    } == true && current.generation == task.requestGeneration

    private fun freshMeaning(current: Slot, token: MeaningToken, currentEpoch: Long): MeaningSnapshot? {
        // The caller may replay an old epoch: equality with the token is not STOP evidence.
        if (!AgentCommandCancellation.isActive(currentEpoch)) return null
        val snapshot = current.meaning ?: return null
        val task = current.task ?: return null
        return snapshot.takeIf { token.processId == processId && token == it.token &&
            token.epoch == currentEpoch && live(current, task) &&
            AgentCommandCancellation.isActive(currentEpoch) }
    }

    /** Same id and request generation, and not yet cancelled or closed. */
    fun isFresh(task: Task): Boolean {
        val current = slot.get()
        val live = current.task ?: return false
        return current.generation == task.requestGeneration &&
            live.taskId == task.taskId &&
            live.requestGeneration == task.requestGeneration &&
            live.stage != Stage.CANCELLED &&
            live.stage != Stage.CLOSED
    }

    /** No taskId, including one from a previous process, restores Android authority. */
    fun authorityFor(@Suppress("UNUSED_PARAMETER") taskId: Long): Boolean = false

    private fun cas(task: Task, to: Stage, accept: (Task) -> Boolean): Task? {
        while (true) {
            val current = slot.get()
            val live = current.task ?: return null
            if (current.generation != task.requestGeneration ||
                live.taskId != task.taskId ||
                live.requestGeneration != task.requestGeneration ||
                !accept(live)
            ) return null
            val next = live.copy(stage = to)
            if (slot.compareAndSet(current, current.copy(task = next,
                    meaning = if (to == Stage.CANCELLED || to == Stage.CLOSED) null else current.meaning))) return next
        }
    }
}
