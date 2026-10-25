package io.jarvis.mobile.agent.runtime.cognitive

import java.util.concurrent.atomic.AtomicReference

/**
 * Single atomic owner for Lab diagnostic runners (Stress / Memory V3).
 * Replaces check-then-act pairs of independent AtomicBoolean flags.
 * No isRunning recursion between runners.
 */
object LabCognitiveDiagnosticRunLock {
    enum class Owner { NONE, STRESS, MEMORY_V3 }

    private val owner = AtomicReference(Owner.NONE)

    fun tryAcquire(who: Owner): Boolean {
        require(who != Owner.NONE) { "cannot acquire NONE" }
        return owner.compareAndSet(Owner.NONE, who)
    }

    /** Releases only if [who] currently holds the lock. Safe under exceptions. */
    fun release(who: Owner) {
        owner.compareAndSet(who, Owner.NONE)
    }

    fun current(): Owner = owner.get()

    fun isBusy(): Boolean = owner.get() != Owner.NONE

    fun holderIs(who: Owner): Boolean = owner.get() == who
}
