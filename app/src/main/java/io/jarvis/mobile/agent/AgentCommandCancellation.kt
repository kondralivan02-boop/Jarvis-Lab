package io.jarvis.mobile.agent

import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide cancellation epoch. A command captures a snapshot after
 * acquiring AgentExecutionGate and checks it before each new action/result.
 * Cancellation cannot undo an Android action already dispatched.
 */
object AgentCommandCancellation {
    private val epoch = AtomicLong(0L)

    fun snapshot(): Long = epoch.get()

    fun cancel(): Long {
        val next = synchronized(epoch) { epoch.incrementAndGet() }
        ConfirmationTicketGate.invalidateAll()
        return next
    }

    fun isActive(snapshot: Long): Boolean = epoch.get() == snapshot

    /**
     * Orders a short in-memory finalization against STOP. Callers must sample
     * external callbacks beforehand; no I/O or Android dispatch under this lock.
     * Confirmation invalidation runs outside it to avoid nesting ticket locks.
     */
    internal fun withFinalizationEpoch(commit: (Long) -> Unit) =
        synchronized(epoch) { commit(epoch.get()) }
}
