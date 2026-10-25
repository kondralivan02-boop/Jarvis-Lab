package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Later uninstall must not be overwritten by an earlier install paused mid-transition. */
fun main() {
    var checks = 0
    fun verify(condition: Boolean, message: String) { check(condition) { message }; checks++ }

    LocalBrainShadowObserver.install(null)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val secondStarted = CountDownLatch(1)
    val secondDone = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>(null)
    var deliveries = 0
    val observer = LocalBrainShadowObserver.Sink { _, _, _ -> deliveries++ }
    TaskContext.pauseNextInvalidate(entered, release)
    val first = Thread({
        try { LocalBrainShadowObserver.install(observer) }
        catch (t: Throwable) { failure.compareAndSet(null, t) }
    }, "shadow-install-first")
    val second = Thread({
        secondStarted.countDown()
        try { LocalBrainShadowObserver.install(null) }
        catch (t: Throwable) { failure.compareAndSet(null, t) }
        finally { secondDone.countDown() }
    }, "shadow-uninstall-second")
    first.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "First install did not pause in invalidateAll")
        second.start()
        verify(secondStarted.await(5, TimeUnit.SECONDS), "Second install did not start")
        val secondFinishedEarly = secondDone.await(500, TimeUnit.MILLISECONDS)
        release.countDown()
        first.join(5000)
        second.join(5000)
        verify(!first.isAlive && !second.isAlive, "Install threads did not finish")
        verify(failure.get() == null, "Worker failed: ${failure.get()}")
        verify(!secondFinishedEarly, "Later uninstall overtook an incomplete install")
        verify(!LocalBrainShadowObserver.enabled(), "Earlier install resurrected sink after uninstall")
        LocalBrainShadowObserver.observe("post-uninstall", AgentCommandCancellation.snapshot()) { true }
        verify(deliveries == 0, "Uninstalled observer received a callback")
    } finally {
        release.countDown()
        first.join(5000)
        if (second.state != Thread.State.NEW) second.join(5000)
        LocalBrainShadowObserver.install(null)
    }
    println("LOCALBRAIN SHADOW INSTALL ORDERING JVM: $checks/$checks PASS; Android=NOT_RUN")
}
