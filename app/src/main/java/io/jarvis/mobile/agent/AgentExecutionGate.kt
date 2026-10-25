package io.jarvis.mobile.agent

import java.util.concurrent.atomic.AtomicBoolean

object AgentExecutionGate {
    private val busy = AtomicBoolean(false)

    fun tryAcquire(): Boolean =
        busy.compareAndSet(false, true)

    fun release() {
        busy.set(false)
    }

    fun isBusy(): Boolean =
        busy.get()
}
