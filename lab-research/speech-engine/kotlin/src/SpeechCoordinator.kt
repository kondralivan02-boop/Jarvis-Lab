package io.jarvis.mobile.lab.speech

/** Unstarted task. start/cancel must return promptly; cancel acknowledges real release.
 * start after cancellation must be a no-op. No callbacks may acquire Android authority. */
interface SpeechTask<T> {
    fun start(complete: (Result<T>) -> Unit)
    fun cancel(released: () -> Unit)
}

/** create is bounded and side-effect-free: audio/resources are acquired by task.start. */
interface SpeechAsr : AutoCloseable { fun create(): SpeechTask<String> }
/** Advisory text response only; this interface grants no Android action authority. */
interface SpeechResponder : AutoCloseable { fun create(transcript: String): SpeechTask<String> }
interface SpeechTts : AutoCloseable { fun create(text: String): SpeechTask<Unit> }

/** Shared by experimental coordinators only; not the Android PcmCapture lease. */
class SpeechAudioGate {
    private var owner: Any? = null
    @Synchronized internal fun acquire(candidate: Any): Boolean {
        if (owner != null) return false
        owner = candidate
        return true
    }
    @Synchronized internal fun release(candidate: Any) {
        check(owner === candidate)
        owner = null
    }
    companion object { val process = SpeechAudioGate() }
}

/** Half-duplex, opt-in Lab coordinator. No threads, retries or request queue.
 * Adapter methods run outside the state monitor. A cancelled task retains the
 * shared cycle lease until its release acknowledgement; stale results cannot
 * launch a subsequent stage. cancel must also be safe before/during start.
 */
class SpeechCoordinator(
    private val asr: SpeechAsr,
    private val responder: SpeechResponder,
    private val tts: SpeechTts,
    private val enabled: Boolean = false,
    private val audioGate: SpeechAudioGate = SpeechAudioGate.process,
) : AutoCloseable {
    enum class State { IDLE, LISTENING, PROCESSING, SPEAKING, STOPPING, CLOSED }
    enum class Failure { ASR, RESPONSE, TTS, EMPTY_ASR, EMPTY_RESPONSE, CANCEL, CLOSE }
    data class Snapshot(val state: State, val failure: Failure?)

    private class Slot<T>(
        val epoch: Long,
        val phase: State,
        val failure: Failure,
        val create: () -> SpeechTask<T>,
        val invalid: (T) -> Failure?,
        val next: (T) -> (() -> Unit)?,
    ) {
        var task: SpeechTask<T>? = null
        var terminal = false
        var releasing = false
        var continuation: (() -> Unit)? = null
    }

    private val monitor = Any()
    private var state = State.IDLE
    private var failure: Failure? = null
    private var epoch = 0L
    private var active: Slot<*>? = null
    private var ownsAudio = false
    private var closed = false
    private var portsClosing = false
    private val portsClosed = BooleanArray(3)

    fun snapshot(): Snapshot = synchronized(monitor) { Snapshot(state, failure) }

    /** True means accepted, including an immediately reported adapter failure. */
    fun start(): Boolean {
        val slot = synchronized(monitor) {
            if (!enabled || closed || state != State.IDLE || !audioGate.acquire(this)) return false
            ownsAudio = true
            failure = null
            epoch++
            listening(epoch).also { active = it; state = it.phase }
        }
        begin(slot)
        return true
    }

    private fun listening(generation: Long) = Slot(
        generation, State.LISTENING, Failure.ASR, { asr.create() },
        { text: String -> if (text.isBlank()) Failure.EMPTY_ASR else null },
        { text: String -> { processing(generation, text) } },
    )

    private fun processing(generation: Long, transcript: String) {
        install(Slot(
            generation, State.PROCESSING, Failure.RESPONSE, { responder.create(transcript) },
            { text: String -> if (text.isBlank()) Failure.EMPTY_RESPONSE else null },
            { text: String -> { speaking(generation, text) } },
        ))
    }

    private fun speaking(generation: Long, text: String) {
        install(Slot(
            generation, State.SPEAKING, Failure.TTS, { tts.create(text) },
            { _: Unit -> null }, { _: Unit -> null },
        ))
    }

    private fun <T> install(slot: Slot<T>) {
        synchronized(monitor) {
            if (closed || epoch != slot.epoch || !ownsAudio || active != null) return
            active = slot
            state = slot.phase
        }
        begin(slot)
    }

    private fun <T> begin(slot: Slot<T>) {
        val task = try { slot.create() } catch (_: Exception) {
            val closePorts = synchronized(monitor) {
                if (active !== slot) return
                if (!closed && epoch == slot.epoch) failure = slot.failure
                active = null
                finishLocked()
            }
            if (closePorts) closePorts()
            return
        }
        val mayStart = synchronized(monitor) {
            slot.task = task
            !closed && active === slot && epoch == slot.epoch && !slot.terminal
        }
        if (!mayStart) { requestRelease(slot); return }
        try { task.start { result -> completed(slot, result) } }
        catch (_: Exception) { completed(slot, Result.failure(IllegalStateException("adapter start failed"))) }
    }

    private fun <T> completed(slot: Slot<T>, result: Result<T>) {
        synchronized(monitor) {
            if (closed || active !== slot || epoch != slot.epoch || slot.terminal) return
            slot.terminal = true
            val problem = if (result.isFailure) slot.failure else slot.invalid(result.getOrThrow())
            if (problem != null) {
                failure = problem
                epoch++
                state = State.STOPPING
            } else {
                slot.continuation = slot.next(result.getOrThrow())
            }
        }
        requestRelease(slot)
    }

    private fun requestRelease(slot: Slot<*>) {
        val task = synchronized(monitor) {
            if (active !== slot || slot.releasing) return
            val ready = slot.task ?: return // Factory still running; begin will cancel without start.
            slot.releasing = true
            ready
        }
        try { task.cancel { released(slot) } }
        catch (_: Exception) {
            synchronized(monitor) {
                if (active !== slot) return
                slot.releasing = false
                slot.terminal = true
                slot.continuation = null
                epoch++
                failure = Failure.CANCEL
                state = State.STOPPING // Keep lease; repeated STOP can retry release.
            }
        }
    }

    private fun released(slot: Slot<*>) {
        var next: (() -> Unit)? = null
        val closePorts = synchronized(monitor) {
            if (active !== slot || !slot.releasing) return
            active = null
            if (!closed && epoch == slot.epoch) next = slot.continuation
            slot.continuation = null
            if (next == null) finishLocked() else false
        }
        if (closePorts) closePorts()
        next?.invoke() // install rechecks epoch in case STOP/close won between stages.
    }

    fun stop() {
        var closePorts = false
        val slot = synchronized(monitor) {
            if (closed || state == State.IDLE) return
            epoch++
            state = State.STOPPING
            active?.apply { terminal = true; continuation = null }.also {
                if (it == null) closePorts = finishLocked()
            }
        }
        if (closePorts) closePorts()
        slot?.let { requestRelease(it) }
    }

    /** Requests shutdown; CLOSED is reached only after active task release. */
    override fun close() {
        var closePorts = false
        val slot = synchronized(monitor) {
            if (state == State.CLOSED) return
            closed = true
            epoch++
            state = State.STOPPING
            active?.apply { terminal = true; continuation = null }.also {
                if (it == null) closePorts = finishLocked()
            }
        }
        if (closePorts) closePorts()
        slot?.let { requestRelease(it) }
    }

    private fun finishLocked(): Boolean {
        if (!closed) {
            if (ownsAudio) { audioGate.release(this); ownsAudio = false }
            state = State.IDLE
            return false
        }
        state = State.STOPPING
        if (portsClosing) return false
        portsClosing = true
        return true
    }

    private fun closePorts() {
        for ((index, port) in listOf(asr, responder, tts).withIndex()) {
            if (synchronized(monitor) { portsClosed[index] }) continue
            try {
                port.close()
                synchronized(monitor) { portsClosed[index] = true }
            }
            catch (_: Exception) { synchronized(monitor) { failure = Failure.CLOSE } }
        }
        synchronized(monitor) {
            portsClosing = false
            if (portsClosed.all { it }) {
                if (ownsAudio) { audioGate.release(this); ownsAudio = false }
                state = State.CLOSED
            }
        }
    }
}
