package io.jarvis.mobile.diagnostics

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object OpenAiCommandMetrics {
    data class Snapshot(
        val commands: Long,
        val lastRequests: Int,
        val maxRequests: Int,
        val rateLimits429: Long
    )

    private val commands = AtomicLong(0L)
    private val lastRequests = AtomicInteger(0)
    private val maxRequests = AtomicInteger(0)
    private val rateLimits429 = AtomicLong(0L)

    fun record(
        requestCount: Int,
        rateLimited: Boolean
    ) {
        val cleanCount =
            requestCount.coerceAtLeast(0)

        commands.incrementAndGet()
        lastRequests.set(cleanCount)
        maxRequests.updateAndGet { current ->
            maxOf(current, cleanCount)
        }

        if (rateLimited) {
            rateLimits429.incrementAndGet()
        }
    }

    fun snapshot(): Snapshot =
        Snapshot(
            commands = commands.get(),
            lastRequests = lastRequests.get(),
            maxRequests = maxRequests.get(),
            rateLimits429 = rateLimits429.get()
        )
}
