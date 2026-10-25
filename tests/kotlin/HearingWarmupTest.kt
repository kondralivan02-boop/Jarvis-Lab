import io.jarvis.mobile.hearing.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun await(l: CountDownLatch) = check(l.await(3, TimeUnit.SECONDS)) { "timeout" }
private class FakeBackend(private val onClose: () -> Unit = {}) : HearingBackend {
    override fun begin() {}
    override fun accept(frame: ShortArray): ShortArray? = null
    override fun decode(segment: ShortArray) = ""
    override fun reset() {}
    override fun close() = onClose()
}
fun main() {
    val loads = AtomicInteger()
    val loading = CountDownLatch(1)
    val allow = CountDownLatch(1)
    val model = FakeBackend()
    val start = System.nanoTime()
    HearingBackendWarmup.prewarm {
        loads.incrementAndGet()
        loading.countDown()
        await(allow)
        model
    }
    check((System.nanoTime() - start) / 1_000_000 < 500) { "UI prewarm call blocked" }
    await(loading)
    HearingBackendWarmup.prewarm { error("double native allocation") }
    val taken = CountDownLatch(1)
    var reused: HearingBackend? = null
    var readyBefore = true
    val takeRequested = CountDownLatch(1)
    Thread {
        takeRequested.countDown()
        reused = HearingBackendWarmup.takeOrCreate({ error("unexpected fallback") }) { readyBefore = it }
        taken.countDown()
    }.start()
    await(takeRequested)
    Thread.sleep(40) // Let the worker claim the pending slot before it resolves.
    allow.countDown()
    await(taken)
    check(reused === model && loads.get() == 1 && !readyBefore)
    HearingBackendWarmup.releaseIdle()
    check(HearingBackendWarmup.takeOrCreate(factory = { loads.incrementAndGet(); FakeBackend() }) !== model)
    check(loads.get() == 2)

    val ready = CountDownLatch(1)
    val released = CountDownLatch(1)
    val cached = FakeBackend { released.countDown() }
    HearingBackendWarmup.prewarm { ready.countDown(); cached }
    await(ready)
    Thread.sleep(50)
    val observed = CountDownLatch(1)
    val warmTaken = HearingBackendWarmup.takeOrCreate({ error("cache miss") }) { check(it); observed.countDown() }
    await(observed)
    check(warmTaken === cached)
    HearingBackendWarmup.releaseIdle()
    check(released.count == 1L) { "claimed backend released while in use" }
    warmTaken.close()
    await(released)

    val discardLoading = CountDownLatch(1)
    val discardAllowed = CountDownLatch(1)
    val discardClosed = CountDownLatch(1)
    HearingBackendWarmup.prewarm {
        discardLoading.countDown()
        await(discardAllowed)
        FakeBackend { discardClosed.countDown() }
    }
    await(discardLoading)
    HearingBackendWarmup.releaseIdle()
    discardAllowed.countDown()
    await(discardClosed)
    HearingBackendWarmup.takeOrCreate(factory = { FakeBackend() }).close()
    println("HEARING LAB WARMUP JVM: PASS (pending claim, UI nonblocking, ownership, release, discard)")
}
