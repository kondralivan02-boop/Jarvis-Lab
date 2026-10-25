package io.jarvis.mobile.lab.speech

/** Serial, FIFO, asynchronous control queue. Never execute a posted job inline. */
fun interface SpeechDispatch { fun post(job: () -> Unit) }

enum class PlaybackEnd { DONE, STOPPED, ERROR, REJECTED }

/** REJECTED is legal only when no playback was submitted. stop's return is not a witness. */
interface SpeechPlayback : AutoCloseable {
    fun listen(listener: (String, PlaybackEnd) -> Unit)
    fun play(utteranceId: String, text: String)
    fun stop(utteranceId: String)
}

/** One utterance, no text history or task queue. Android-specific work stays in the driver.
 * ERROR is a result, not proof that playback has stopped. Missing onStop fails closed.
 */
class AcknowledgedSpeechTts(
    private val dispatch: SpeechDispatch,
    private val playback: SpeechPlayback,
) : SpeechTts {
    private val prefix = java.util.UUID.randomUUID().toString()
    private val serial = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var closed = false
    private var driverClosed = false
    private var active: Turn? = null

    init { playback.listen { id, event -> dispatch.post { terminal(id, event) } } }

    override fun create(text: String): SpeechTask<Unit> {
        require(text.isNotBlank() && text.length <= 8000)
        return Turn("$prefix-${serial.incrementAndGet()}", text)
    }

    private inner class Turn(val id: String, private var text: String) : SpeechTask<Unit> {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        private val started = java.util.concurrent.atomic.AtomicBoolean()
        var released = false
        var stopRequested = false
        var result: ((Result<Unit>) -> Unit)? = null
        val waiters = ArrayList<() -> Unit>()

        override fun start(complete: (Result<Unit>) -> Unit) {
            if (!started.compareAndSet(false, true)) return
            dispatch.post {
                if (cancelled.get() || closed) { text = ""; released = true; return@post }
                if (active != null) { text = ""; released = true; complete(Result.failure(IllegalStateException("TTS occupied"))); return@post }
                result = complete
                active = this
                val speech = text; text = ""
                try { playback.play(id, speech) }
                catch (_: Exception) {
                    // An exception may occur after submission: never pretend nothing played.
                    deliver(Result.failure(IllegalStateException("TTS submission failed")))
                }
            }
        }

        fun deliver(value: Result<Unit>) {
            val callback = result; result = null
            if (!cancelled.get()) callback?.invoke(value)
        }

        override fun cancel(released: () -> Unit) {
            cancelled.set(true)
            dispatch.post {
                text = ""; result = null
                if (this.released || active !== this) { this.released = true; released(); return@post }
                check(waiters.size < 8) { "Too many release observers" }
                waiters.add(released)
                requestStop(this)
            }
        }
    }

    private fun requestStop(turn: Turn) {
        if (turn.stopRequested) return
        turn.stopRequested = true
        try { playback.stop(turn.id) }
        catch (_: Exception) { turn.stopRequested = false /* retain lease; explicit STOP can retry */ }
    }

    private fun terminal(id: String, event: PlaybackEnd) {
        val turn = active ?: return
        if (id != turn.id) return
        if (event == PlaybackEnd.ERROR) {
            turn.deliver(Result.failure(IllegalStateException("TTS error")))
            return
        }
        active = null
        turn.released = true
        turn.deliver(if (event == PlaybackEnd.DONE) Result.success(Unit)
            else Result.failure(IllegalStateException("TTS stopped or rejected")))
        val callbacks = turn.waiters.toList(); turn.waiters.clear()
        callbacks.forEach { runCatching { it() } }
        finishClose()
    }

    override fun close() {
        closed = true
        dispatch.post {
            active?.let { it.cancelled.set(true); it.result = null; requestStop(it) }
            finishClose()
        }
    }

    private fun finishClose() {
        if (closed && active == null && !driverClosed) {
            playback.close()
            driverClosed = true
        }
    }
}
