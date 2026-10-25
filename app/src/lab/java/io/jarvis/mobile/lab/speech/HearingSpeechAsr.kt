package io.jarvis.mobile.lab.speech

import io.jarvis.mobile.hearing.HearingEngine
import java.util.concurrent.atomic.AtomicBoolean

/** Lab-only bridge to the existing engine, never to its early cancelled-result callback. */
class HearingSpeechAsr(
    private val dispatch: SpeechDispatch,
    private val engineFactory: () -> HearingEngine,
) : SpeechAsr {
    @Volatile private var closed = false
    private var engine: HearingEngine? = null
    private var active: Turn? = null

    override fun create(): SpeechTask<String> = Turn()

    private inner class Turn : SpeechTask<String> {
        val cancelled = AtomicBoolean()
        private val started = AtomicBoolean()
        var accepted = false
        var released = false
        var armed = false
        val waiters = ArrayList<() -> Unit>()
        override fun start(complete: (Result<String>) -> Unit) {
            if (!started.compareAndSet(false, true)) return
            dispatch.post {
                if (cancelled.get() || closed) { released = true; return@post }
                if (active != null) { released = true; complete(Result.failure(IllegalStateException("ASR occupied"))); return@post }
                active = this
                try {
                    val hearing = engine ?: engineFactory().also { engine = it }
                    accepted = hearing.start { result -> dispatch.post {
                        if (active === this && !cancelled.get() && !closed) {
                            complete(if (result.error || result.cancelled) Result.failure(IllegalStateException("ASR failed or cancelled"))
                                else Result.success(result.text.trim()))
                        }
                    } }
                    if (!accepted) { active = null; released = true; complete(Result.failure(IllegalStateException("ASR unavailable"))) }
                } catch (_: Exception) {
                    // Queue the witness after start attempt, even if it failed part-way.
                    complete(Result.failure(IllegalStateException("ASR start failed")))
                }
            }
        }

        override fun cancel(released: () -> Unit) {
            cancelled.set(true)
            dispatch.post {
                if (this.released || active !== this) { this.released = true; released(); return@post }
                check(waiters.size < 8) { "Too many release observers" }
                waiters.add(released)
                if (!armed) {
                    armed = true
                    val hearing = engine
                    if (hearing == null) finish(this)
                    else {
                        hearing.cancel()
                        hearing.whenCurrentTurnWorkerReleased { dispatch.post { finish(this) } }
                    }
                }
            }
        }
    }

    private fun finish(turn: Turn) {
        if (active !== turn || turn.released) return
        active = null; turn.released = true
        val callbacks = turn.waiters.toList(); turn.waiters.clear()
        callbacks.forEach { runCatching { it() } }
        if (closed) { engine?.close(); engine = null }
    }

    override fun close() {
        closed = true
        dispatch.post {
            val turn = active
            if (turn != null) turn.cancel {}
            else { engine?.close(); engine = null }
        }
    }
}
