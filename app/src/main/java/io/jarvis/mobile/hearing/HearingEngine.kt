package io.jarvis.mobile.hearing

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Implementations run only on the engine worker. PCM never leaves this process. */
interface HearingBackend : AutoCloseable {
    fun begin()
    fun accept(frame: ShortArray): ShortArray?
    fun speechActive(): Boolean = false
    fun decode(segment: ShortArray): String
    fun reset()
}

/** One bounded utterance per turn; native models are reused until service destruction. */
class HearingEngine(private val sourceFactory: () -> PcmSource, private val backendFactory: () -> HearingBackend,
    private val onSpeechActivity: (Boolean) -> Unit = {}, private val onRecognizing: () -> Unit = {},
    private val onBackendReady: () -> Unit = {}, private val onCaptureStarted: () -> Unit = {},
    private val onFirstPcmFrame: () -> Unit = {},
    private val backendTimeoutMs: Long = 30_000) : AutoCloseable {
    companion object {
        // Includes abandoned native acquisition: replacing an engine must not
        // start another model loader while the old one is still returning.
        private val backendAcquisition=java.util.concurrent.atomic.AtomicBoolean(false)
    }
    data class Result(val text: String, val error: Boolean, val cancelled: Boolean,
        val samples: Int, val loadMs: Long, val decodeMs: Long)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "jarvis-local-asr").apply { isDaemon=true } }
    private val stopper = Executors.newSingleThreadScheduledExecutor { Thread(it, "jarvis-local-stop").apply { isDaemon=true } }
    private val generation = AtomicLong()
    @Volatile private var closed=false
    @Volatile private var busy=false
    @Volatile private var source: PcmSource?=null
    private var backend: HearingBackend?=null
    init { require(backendTimeoutMs in 1..30_000) }
    // A cancelled native loader cannot safely be killed. Keep the single worker
    // occupied until it returns; reject retries instead of queueing more loaders.
    private var workerActive=false
    private var acquiring=false
    private var completion: ((Result)->Unit)?=null
    private var acquisitionTimer: java.util.concurrent.ScheduledFuture<*>?=null
    private val releaseFence = HearingTurnReleaseFence()

    /** Acknowledges that the currently observed ASR turn has left its native worker.
     * This does not dispose the cached recognition model or grant any Android authority.
     * Subscribe before treating an early cancellation Result as actual resource release.
     */
    fun whenCurrentTurnWorkerReleased(callback: () -> Unit) = releaseFence.whenCurrentReleased(callback)
    @Synchronized private fun complete(result: Result) {
        val callback=completion
        completion=null;busy=false
        if(!closed) callback?.invoke(result)
    }
    @Synchronized private fun abandonAcquisition(epoch: Long) {
        if(!acquiring || generation.get()!=epoch) return
        generation.incrementAndGet()
        acquisitionTimer?.cancel(false)
        complete(Result("",false,true,0,0,0))
    }
    @Synchronized private fun notify(epoch: Long, event: ()->Unit) {
        if(!closed && generation.get()==epoch) event()
    }
    fun isBusy()=busy

    @Synchronized fun start(timeoutMs: Long=30_000, callback: (Result)->Unit): Boolean {
        require(timeoutMs in 1..30_000)
        if(closed || workerActive || busy || PcmCapture.anyBusy()) return false
        val ownsAcquisition=backend==null
        if(ownsAcquisition && !backendAcquisition.compareAndSet(false,true)) return false
        busy=true;workerActive=true;acquiring=true;completion=callback
        val epoch=generation.incrementAndGet()
        val releaseTurn = releaseFence.begin()
        acquisitionTimer=stopper.schedule({ abandonAcquisition(epoch) },backendTimeoutMs,TimeUnit.MILLISECONDS)
        worker.execute {
            var samples=0;var failed=false;var loadMs=0L;var decodeMs=0L;var text=""
            var segment:ShortArray?=null
            var reportedSpeech=false
            var microphoneAcquired=false
            val frame=ShortArray(512)
            var timer:java.util.concurrent.ScheduledFuture<*>?=null
            try {
                val start=System.nanoTime()
                val loaded=if(backend==null && generation.get()==epoch) backendFactory() else null
                val accepted=synchronized(this) {
                    acquisitionTimer?.cancel(false)
                    acquiring=false
                    if(generation.get()==epoch && !closed) {
                        if(loaded!=null) backend=loaded
                        microphoneAcquired=PcmCapture.acquireMicrophone()
                        if(!microphoneAcquired) failed=true
                        true
                    } else false
                }
                // Dispose on the same worker, never concurrently with native use.
                if(!accepted) runCatching { loaded?.close() }
                loadMs=(System.nanoTime()-start)/1_000_000
                if(microphoneAcquired && generation.get()==epoch) {
                    val decoder=checkNotNull(backend)
                    decoder.begin()
                    notify(epoch, onBackendReady)
                    val s=sourceFactory();source=s
                    if(generation.get()==epoch) {
                        s.start()
                        notify(epoch, onCaptureStarted)
                        timer=stopper.schedule({
                            generation.compareAndSet(epoch,epoch+1)
                            runCatching { s.stop() }
                        },timeoutMs,TimeUnit.MILLISECONDS)
                        var filled=0
                        while(generation.get()==epoch && segment==null) {
                            // Android source normally fills a frame; accumulate short reads safely.
                            val chunk=ShortArray(512-filled)
                            try {
                                val n=s.read(chunk)
                                if(n<=0 || n>chunk.size) {
                                    if(generation.get()==epoch) failed=true
                                    break
                                }
                                if(samples==0) notify(epoch, onFirstPcmFrame)
                                chunk.copyInto(frame,filled,0,n);filled+=n;samples+=n
                                if(filled==512 && generation.get()==epoch) {
                                    segment=decoder.accept(frame);frame.fill(0);filled=0
                                    if(generation.get()==epoch) {
                                        val active=decoder.speechActive()
                                        if(active!=reportedSpeech) { reportedSpeech=active;notify(epoch) { onSpeechActivity(active) } }
                                    }
                                }
                            } finally { chunk.fill(0) }
                        }
                    }
                }
            } catch(_:Exception) { failed=true }
              catch(_:LinkageError) { failed=true }
            finally {
                timer?.cancel(false)
                source?.let { runCatching { it.stop() };runCatching { it.close() } }
                source=null;frame.fill(0)
                if(microphoneAcquired) PcmCapture.releaseMicrophone()
                synchronized(this) { if(!closed && completion!=null) runCatching { onSpeechActivity(false) } }
            }
            // The capture is released before potentially expensive decoding, TTS or fallback.
            try {
                if(!failed && generation.get()==epoch && segment!=null) {
                    notify(epoch, onRecognizing)
                    val start=System.nanoTime()
                    text=checkNotNull(backend).decode(segment!!).trim()
                    decodeMs=(System.nanoTime()-start)/1_000_000
                }
            } catch(_:Exception) { failed=true }
              catch(_:LinkageError) { failed=true }
            finally {
                segment?.fill(0)
                runCatching { backend?.reset() }
                val cancelled=generation.get()!=epoch
                if(cancelled || failed) text=""
                try {
                    synchronized(this) {
                        acquisitionTimer?.cancel(false);acquiring=false;workerActive=false
                        if(ownsAcquisition) backendAcquisition.set(false)
                        complete(Result(text,failed,cancelled,samples,loadMs,decodeMs))
                    }
                } finally {
                    // A cancellation Result can precede native acquisition cleanup.
                    // The release fence is fired only when this worker turn is finished.
                    releaseFence.finish(releaseTurn)
                }
            }
        }
        return true
    }
    @Synchronized fun cancel() {
        if(acquiring) abandonAcquisition(generation.get())
        else generation.incrementAndGet()
        val captured=source
        if(!stopper.isShutdown) stopper.execute { runCatching { captured?.stop() } }
    }
    @Synchronized override fun close() {
        if(closed) return
        closed=true;cancel();completion=null;busy=false
        worker.execute { runCatching { backend?.close() };backend=null }
        worker.shutdown();stopper.shutdown()
    }
}

/**
 * A generation-specific native-worker quiescence witness. It deliberately does
 * not assert that a cached backend is disposed or that Android TTS has stopped.
 * Waiters are bound to the latest accepted turn at registration time. The same
 * worker processes turns serially, so completion must be reported in order.
 */
internal class HearingTurnReleaseFence {
    private var started = 0L
    private var released = 0L
    private val waiting = ArrayList<Pair<Long, () -> Unit>>()

    @Synchronized fun begin(): Long {
        check(started != Long.MAX_VALUE)
        return ++started
    }

    fun whenCurrentReleased(callback: () -> Unit) {
        val now = synchronized(this) {
            if (released >= started) true
            else { waiting.add(started to callback); false }
        }
        if (now) runCatching { callback() }
    }

    fun finish(turn: Long) {
        val callbacks = synchronized(this) {
            check(turn == released + 1 && turn <= started) { "out-of-order worker release" }
            released = turn
            val ready = waiting.filter { it.first <= released }.map { it.second }
            waiting.removeAll { it.first <= released }
            ready
        }
        callbacks.forEach { runCatching { it() } }
    }
}
