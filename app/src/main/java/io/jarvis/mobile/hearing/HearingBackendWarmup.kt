package io.jarvis.mobile.hearing

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Opt-in Lab model preloading. Never touches AudioRecord, microphone or permissions.
 * Holds at most one idle decoder for 20 seconds. Claimed instances belong to
 * HearingEngine alone; they must not be closed by the idle-cache lifecycle.
 */
object HearingBackendWarmup {
    private const val IDLE_SECONDS = 20L
    private val lock = Any()
    private val loader = Executors.newSingleThreadScheduledExecutor {
        Thread(it, "jarvis-lab-model-prewarm").apply { isDaemon = true }
    }

    private class Slot(val future: CompletableFuture<HearingBackend> = CompletableFuture()) {
        var claimed = false
        var expiry: ScheduledFuture<*>? = null
    }

    private var idle: Slot? = null

    fun prewarm(factory: () -> HearingBackend) {
        val slot = synchronized(lock) {
            if (idle != null) return
            Slot().also { idle = it }
        }
        loader.execute {
            try {
                val backend = factory()
                synchronized(lock) {
                    if (slot.claimed) {
                        slot.future.complete(backend)
                    } else if (idle === slot) {
                        slot.future.complete(backend)
                        slot.expiry = loader.schedule({ expire(slot) }, IDLE_SECONDS, TimeUnit.SECONDS)
                    } else {
                        // STOP, disabled setting or Activity destruction won this race.
                        runCatching { backend.close() }
                        slot.future.completeExceptionally(IllegalStateException("LAB_PREWARM_DISCARDED"))
                    }
                }
            } catch (error: Throwable) {
                synchronized(lock) {
                    if (idle === slot) idle = null
                    slot.future.completeExceptionally(error)
                }
            }
        }
    }

    /** Runs on HearingEngine's worker. Never wait on the UI thread. */
    fun takeOrCreate(factory: () -> HearingBackend, onWarmupUsed: (readyBeforeClaim: Boolean) -> Unit = {}): HearingBackend {
        val slot = synchronized(lock) {
            idle?.also {
                idle = null
                it.claimed = true
                it.expiry?.cancel(false)
            }
        } ?: return factory()
        val readyBeforeClaim = slot.future.isDone
        return try {
            slot.future.get().also { onWarmupUsed(readyBeforeClaim) }
        } catch (error: ExecutionException) {
            throw (error.cause ?: error)
        }
    }

    /** Invalidate an unused decoder; never close a decoder claimed by the engine. */
    fun releaseIdle() {
        val cached = synchronized(lock) {
            idle?.also {
                idle = null
                it.expiry?.cancel(false)
            }
        } ?: return
        cached.future.getNow(null)?.let { backend ->
            loader.execute { runCatching { backend.close() } }
        }
        // If loading is still in flight, prewarm() will close it on completion.
    }

    private fun expire(slot: Slot) {
        val backend = synchronized(lock) {
            if (idle !== slot || slot.claimed) return
            idle = null
            slot.future.getNow(null)
        }
        if (backend != null) runCatching { backend.close() }
    }
}
