package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** STOP/uninstall during the caller predicate must not return a live shadow callback. */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, why: String) { check(ok) { why }; checks++ }
    for (transition in listOf("STOP", "UNINSTALL", "REINSTALL_SAME")) {
        val calls = AtomicInteger(0)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val result = AtomicReference<Boolean?>(null)
        val error = AtomicReference<Throwable?>(null)
        var callback: (() -> Boolean)? = null
        val sink = LocalBrainShadowObserver.Sink { _, _, active -> callback = active }
        LocalBrainShadowObserver.install(sink)
        val epoch = AgentCommandCancellation.snapshot()
        LocalBrainShadowObserver.observe("shadow-only", epoch) {
            if (calls.incrementAndGet() == 1) true else {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "PREDICATE_RELEASE_TIMEOUT" }
                true
            }
        }
        verify(callback != null, "Observer callback missing")
        val worker = Thread({
            try { result.set(callback!!.invoke()) }
            catch (t: Throwable) { error.set(t) }
            finally { finished.countDown() }
        }, "shadow-callback-postcheck")
        worker.start()
        try {
            verify(entered.await(5, TimeUnit.SECONDS), "Caller predicate was not entered")
            when (transition) {
                "STOP" -> AgentCommandCancellation.cancel()
                "UNINSTALL" -> LocalBrainShadowObserver.install(null)
                else -> LocalBrainShadowObserver.install(sink)
            }
            release.countDown()
            verify(finished.await(5, TimeUnit.SECONDS), "Callback did not finish")
            verify(error.get() == null, "Callback failed: ${error.get()}")
            verify(result.get() == false,
                "Callback returned active after $transition during caller predicate")
        } finally {
            release.countDown()
            worker.join(5000)
            LocalBrainShadowObserver.install(null)
        }
        verify(!worker.isAlive, "Callback thread leaked")
    }
    // Ordinary current callbacks still work, while a failing caller predicate fails closed.
    var activeCallback: (() -> Boolean)? = null
    LocalBrainShadowObserver.install { _, _, active -> activeCallback = active }
    LocalBrainShadowObserver.observe("valid", AgentCommandCancellation.snapshot()) { true }
    verify(activeCallback != null, "Valid callback was not delivered")
    verify(activeCallback!!.invoke(), "Valid callback was unexpectedly rejected")
    LocalBrainShadowObserver.install(null)
    verify(!activeCallback!!.invoke(), "Removed callback remained active")
    var predicateCalls = 0
    activeCallback = null
    LocalBrainShadowObserver.install { _, _, active -> activeCallback = active }
    LocalBrainShadowObserver.observe("throwing", AgentCommandCancellation.snapshot()) {
        predicateCalls++
        if (predicateCalls == 1) true else error("caller failed")
    }
    verify(activeCallback != null, "Throwing callback was not delivered")
    verify(!activeCallback!!.invoke(), "Throwing predicate must fail closed")
    LocalBrainShadowObserver.install(null)
    println("LOCALBRAIN SHADOW CALLBACK POSTCHECK JVM: $checks/$checks PASS; Android=NOT_RUN")
}
