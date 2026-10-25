package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Host-only task slot: deterministic pause after invalidation, before sink replacement. */
object TaskContext {
    // Borrowed meaning is not exercised by this deterministic admission fixture.
    // Its lifecycle and snapshot checks use the production TaskContext in voice tests.
    enum class Origin { USER_TURN, MODEL, CELL }
    data class Turn(val id: String, val origin: Origin)
    data class Meaning(val downSteps: Int? = null,
        val conditions: List<String> = emptyList(), val negations: Set<String> = emptySet(),
        val order: List<String> = emptyList(), val unsupported: Set<String> = emptySet())
    data class MeaningToken(val epoch: Long)
    data class MeaningSnapshot(val token: MeaningToken, val meaning: Meaning, val turns: List<Turn>)
    fun meaning(token: MeaningToken, currentEpoch: Long): MeaningSnapshot? = null

    enum class Stage { OPENED, QUEUED, CANCELLED }
    data class Task(val taskId: Long, val cancellationEpoch: Long,
        val requestGeneration: Long, val stage: Stage)

    private data class Pause(val entered: CountDownLatch, val release: CountDownLatch)
    private val pause = AtomicReference<Pause?>(null)
    private val beginPause = AtomicReference<Pause?>(null)
    private val lock = Any()
    private var ids = 0L
    private var generation = 0L
    private var current: Task? = null

    fun pauseNextInvalidate(entered: CountDownLatch, release: CountDownLatch) {
        check(pause.compareAndSet(null, Pause(entered, release)))
    }

    fun invalidateAll() {
        synchronized(lock) { generation++; current = null }
        pause.getAndSet(null)?.let {
            it.entered.countDown()
            check(it.release.await(5, TimeUnit.SECONDS)) { "INVALIDATE_RELEASE_TIMEOUT" }
        }
    }

    fun pauseNextBegin(entered: CountDownLatch, release: CountDownLatch) {
        check(beginPause.compareAndSet(null, Pause(entered, release)))
    }

    fun beginIfActive(epoch: Long): Task? {
        beginPause.getAndSet(null)?.let {
            it.entered.countDown()
            check(it.release.await(5, TimeUnit.SECONDS)) { "BEGIN_RELEASE_TIMEOUT" }
        }
        return synchronized(lock) {
            if (!AgentCommandCancellation.isActive(epoch)) return null
            Task(++ids, epoch, ++generation, Stage.OPENED).also { current = it }
        }
    }

    fun current(): Task? = synchronized(lock) { current }

    fun advance(task: Task, to: Stage): Task? = synchronized(lock) {
        if (to != Stage.QUEUED || task.stage != Stage.OPENED || current?.taskId != task.taskId)
            return null
        task.copy(stage = to).also { current = it }
    }

    fun cancel(task: Task) = synchronized(lock) {
        if (current?.taskId == task.taskId) current = task.copy(stage = Stage.CANCELLED)
    }

    fun isFresh(task: Task): Boolean = synchronized(lock) {
        current?.let {
            it.taskId == task.taskId && it.requestGeneration == task.requestGeneration &&
                it.stage != Stage.CANCELLED
        } == true
    }
}
