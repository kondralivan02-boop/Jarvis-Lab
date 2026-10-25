package io.jarvis.mobile.agent

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Host-only STOP model with one controllable stale preflight read. */
object AgentCommandCancellation {
    private val epoch = AtomicLong(0L)
    private data class Pause(val thread: String, val entered: CountDownLatch, val release: CountDownLatch)
    private val pause = AtomicReference<Pause?>(null)

    fun snapshot(): Long = epoch.get()
    fun cancel(): Long = epoch.incrementAndGet()
    fun pauseOneCheck(thread: String, entered: CountDownLatch, release: CountDownLatch) {
        check(pause.compareAndSet(null, Pause(thread, entered, release)))
    }
    fun isActive(snapshot: Long): Boolean {
        // Capture before blocking, as if the preflight completed just before STOP.
        val captured = epoch.get() == snapshot
        val pending = pause.get()
        if (pending != null && Thread.currentThread().name == pending.thread &&
            pause.compareAndSet(pending, null)) {
            pending.entered.countDown()
            check(pending.release.await(5, TimeUnit.SECONDS)) { "PRECHECK_RELEASE_TIMEOUT" }
        }
        return captured
    }
}
