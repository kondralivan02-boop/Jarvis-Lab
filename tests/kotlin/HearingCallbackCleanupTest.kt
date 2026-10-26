import io.jarvis.mobile.hearing.HearingBackend
import io.jarvis.mobile.hearing.HearingEngine
import io.jarvis.mobile.hearing.PcmCapture
import io.jarvis.mobile.hearing.PcmSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class OneTurnSource(private val successful: Boolean, private val closed: CountDownLatch) : PcmSource {
    private var reads = 0
    override fun start() {}
    override fun read(buffer: ShortArray): Int {
        reads++
        if (!successful || reads > 1) return -1
        buffer.fill(700)
        return buffer.size
    }
    override fun stop() {}
    override fun close() { closed.countDown() }
}
private class OneTurnBackend(private val successful: Boolean) : HearingBackend {
    override fun begin() {}
    override fun accept(frame: ShortArray): ShortArray? = if (successful) frame.copyOf() else null
    override fun decode(segment: ShortArray): String = "recognized"
    override fun reset() {}
    override fun close() {}
}
private fun checkTurn(successful: Boolean, round: Int) {
    val closed = CountDownLatch(1)
    val completed = CountDownLatch(1)
    val released = CountDownLatch(1)
    val callbacks = AtomicInteger(0)
    var result: HearingEngine.Result? = null
    val engine = HearingEngine(
        sourceFactory = { OneTurnSource(successful, closed) },
        backendFactory = { OneTurnBackend(successful) },
        onSpeechActivity = { active ->
            check(!active) { "unexpected speech activity" }
            callbacks.incrementAndGet()
            error("observer failed")
        }
    )
    try {
        check(engine.start { result = it; completed.countDown() }) { "start failed round=$round" }
        engine.whenCurrentTurnWorkerReleased { released.countDown() }
        check(closed.await(3, TimeUnit.SECONDS)) { "source leaked round=$round" }
        check(completed.await(3, TimeUnit.SECONDS)) { "completion lost round=$round" }
        check(released.await(3, TimeUnit.SECONDS)) { "release fence lost round=$round" }
        check(!engine.isBusy() && !PcmCapture.anyBusy()) { "busy after release round=$round" }
        check(callbacks.get() == 1) { "observer called more than once round=$round" }
        val got = checkNotNull(result)
        check(!got.cancelled) { "unexpected cancellation round=$round" }
        if (successful) {
            check(!got.error && got.text == "recognized" && got.samples == 512) { "success result changed: $got" }
        } else {
            check(got.error && got.text.isEmpty() && got.samples == 0) { "failure result changed: $got" }
        }
    } finally { engine.close() }
}
fun main() {
    repeat(25) { checkTurn(false, it) }
    repeat(25) { checkTurn(true, it) }
    println("HEARING CALLBACK CLEANUP JVM: PASS; 50 turns, failed observer, release fence and microphone ownership")
}
