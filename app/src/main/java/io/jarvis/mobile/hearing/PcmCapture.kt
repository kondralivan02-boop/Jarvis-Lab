package io.jarvis.mobile.hearing

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

interface PcmSource : AutoCloseable {
    fun start()
    fun read(buffer: ShortArray): Int
    fun stop()
}

/** Capture-only prototype. Closed callback means source has actually released. */
class PcmCapture(private val factory: () -> PcmSource) : AutoCloseable {
    companion object {
        private val microphoneOwner=AtomicBoolean(false)
        fun anyBusy(): Boolean = microphoneOwner.get()
        internal fun acquireMicrophone() = microphoneOwner.compareAndSet(false,true)
        internal fun releaseMicrophone() { microphoneOwner.set(false) }
    }
    data class Summary(val samples: Int, val ringSamples: Int, val error: Boolean, val cancelled: Boolean, val segments: Int, val maxRms: Double)
    private val worker = Executors.newSingleThreadExecutor { Thread(it,"jarvis-pcm").apply { isDaemon=true } }
    private val stopper = Executors.newSingleThreadScheduledExecutor { Thread(it,"jarvis-pcm-stop").apply { isDaemon=true } }
    private val busy = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile private var source: PcmSource? = null
    private val ring = PcmRing(16000)
    fun isBusy(): Boolean = busy.get()
    @Synchronized fun start(durationMs: Long = 1000, onClosed: (Summary) -> Unit): Boolean {
        require(durationMs in 1..1000)
        if(closed.get() || !busy.compareAndSet(false,true)) return false
        if(!microphoneOwner.compareAndSet(false,true)){busy.set(false);return false}
        cancelled.set(false)
        worker.execute {
            var total=0; var error=false;var segments=0
            val segmenter=EnergySegments()
            var timer: java.util.concurrent.ScheduledFuture<*>?=null
            val frame=ShortArray(320)
            try {
                val s=factory();source=s
                if(!cancelled.get()) {
                    s.start()
                    timer=stopper.schedule({ cancelled.set(true); runCatching { s.stop() } },durationMs,TimeUnit.MILLISECONDS)
                    val maxSamples=16000
                    while(!cancelled.get() && total<maxSamples) {
                        val n=s.read(frame)
                        if(n<=0 || n>frame.size) { if(!cancelled.get()) error=true;break }
                        if(!cancelled.get()){val count=minOf(n,maxSamples-total);ring.append(frame,count);total+=count;segmenter.accept(frame,count)?.let {segments++;it.fill(0)}}
                    }
                }
            }catch(_:Exception){error=true}
            finally {
                timer?.cancel(false)
                source?.let { runCatching { it.stop() };runCatching { it.close() } }
                source=null
                segmenter.finish()?.let {segments++;it.fill(0)}
                val summary=Summary(total,ring.size,error,cancelled.get(),segments,segmenter.maxRms)
                frame.fill(0);ring.clear();busy.set(false);microphoneOwner.set(false)
                if(!closed.get()) onClosed(summary)
            }
        }
        return true
    }
    @Synchronized fun cancel() {
        cancelled.set(true)
        val currentSource=source
        if(!closed.get()) stopper.execute { currentSource?.let { runCatching { it.stop() } } }
    }
    @Synchronized override fun close() {
        cancel();closed.set(true);worker.shutdown();stopper.shutdown()
    }
}
