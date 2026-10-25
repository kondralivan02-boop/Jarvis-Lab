package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.AgentCommandCancellation
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** An observe racing uninstall must not admit work through a registration being removed. */
fun main() {
    var checks = 0
    fun verify(condition: Boolean, message: String) { check(condition) { message }; checks++ }

    data class Delivery(val text: String, val active: () -> Boolean)
    val deliveries = CopyOnWriteArrayList<Delivery>()
    val original = LocalBrainShadowObserver.Sink { text, _, active ->
        deliveries += Delivery(text, active)
    }
    LocalBrainShadowObserver.install(original)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val observeStarted = CountDownLatch(1)
    val observeDone = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>(null)
    TaskContext.pauseNextInvalidate(entered, release)
    val uninstaller = Thread({
        try { LocalBrainShadowObserver.install(null) }
        catch (t: Throwable) { failure.compareAndSet(null, t) }
    }, "shadow-uninstall")
    val observer = Thread({
        observeStarted.countDown()
        try { LocalBrainShadowObserver.observe("in-flight", AgentCommandCancellation.snapshot()) { true } }
        catch (t: Throwable) { failure.compareAndSet(null, t) }
        finally { observeDone.countDown() }
    }, "shadow-observe-during-uninstall")
    uninstaller.start()
    try {
        verify(entered.await(5, TimeUnit.SECONDS), "Uninstall did not reach invalidation gap")
        observer.start()
        verify(observeStarted.await(5, TimeUnit.SECONDS), "Observer thread did not start")
        verify(!observeDone.await(300, TimeUnit.MILLISECONDS),
            "Observe bypassed pending uninstall instead of waiting for registration transition")
        verify(deliveries.isEmpty(), "Old registration received a callback during uninstall")
        release.countDown()
        uninstaller.join(5000)
        observer.join(5000)
        verify(!uninstaller.isAlive && !observer.isAlive, "Uninstall/observe thread leaked")
        verify(failure.get() == null, "Worker failed: ${failure.get()}")
        verify(!LocalBrainShadowObserver.enabled(), "Sink remained installed")
        verify(TaskContext.current() == null, "Uninstall left a shadow task")
        verify(deliveries.isEmpty(), "Stale observe admitted work after uninstall")

        LocalBrainShadowObserver.install(original)
        LocalBrainShadowObserver.observe("fresh", AgentCommandCancellation.snapshot()) { true }
        verify(deliveries.size == 1 && deliveries.single().text == "fresh",
            "Fresh registration did not deliver exactly one callback")
        val callback = deliveries.single().active
        verify(callback(), "Fresh callback should be active")
        LocalBrainShadowObserver.install(null)
        verify(!callback(), "Uninstall must invalidate the delivered callback")
        LocalBrainShadowObserver.install(original)
        verify(!callback(), "Reinstalling the same sink must not revive the old callback")
    } finally {
        release.countDown()
        uninstaller.join(5000)
        if (observer.state != Thread.State.NEW) observer.join(5000)
        LocalBrainShadowObserver.install(null)
    }
    println("LOCALBRAIN SHADOW INSTALL RACE JVM: $checks/$checks PASS; Android=NOT_RUN")
}
