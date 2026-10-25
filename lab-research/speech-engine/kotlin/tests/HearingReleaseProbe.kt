package io.jarvis.mobile.lab.speech

import io.jarvis.mobile.hearing.HearingBackend
import io.jarvis.mobile.hearing.HearingEngine
import io.jarvis.mobile.hearing.PcmCapture
import io.jarvis.mobile.hearing.PcmSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Uses the existing HearingEngine with controlled source/backend.
 * Each scenario needs a fresh JVM because native acquisition is process-shared.
 * These are contract probes, not model accuracy or Android device tests.
 */
private fun await(latch: CountDownLatch, name: String) {
    check(latch.await(5, TimeUnit.SECONDS)) { "Timed out: $name" }
}

private class ProbeBackend(private val released: CountDownLatch) : HearingBackend {
    override fun begin() = Unit
    override fun accept(frame: ShortArray): ShortArray? = frame.copyOf()
    override fun decode(segment: ShortArray): String = "тестовый результат"
    override fun reset() = Unit
    override fun close() { released.countDown() }
}

fun main(args: Array<String>) {
    require(args.size == 1 && args[0] in setOf("early", "normal", "close")) { "use: early | normal | close" }
    var passed = 0
    fun scenario(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS $name")
    }

    if (args[0] == "early") scenario("acquisition cancellation callback precedes native release") {
        val entered = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val nativeReleased = CountDownLatch(1)
        val resultReceived = CountDownLatch(1)
        val workerReleased = CountDownLatch(1)
        val engine = HearingEngine(
            { error("microphone must never be opened after cancellation") },
            {
                entered.countDown()
                await(finishLoad, "native factory unblocked")
                ProbeBackend(nativeReleased)
            },
        )
        try {
            check(engine.start { result ->
                check(result.cancelled && result.text.isEmpty())
                resultReceived.countDown()
            })
            await(entered, "native acquisition entered")
            engine.cancel()
            await(resultReceived, "cancel callback")
            engine.whenCurrentTurnWorkerReleased { workerReleased.countDown() }
            check(workerReleased.count == 1L) {
                "Early cancellation callback must NOT acknowledge worker release"
            }
            check(nativeReleased.count == 1L) {
                "Expected loader still blocked when early cancelled result is delivered"
            }
            check(!PcmCapture.anyBusy())
        } finally {
            engine.close()
            finishLoad.countDown()
            await(nativeReleased, "native model finally closed")
            await(workerReleased, "late worker-release acknowledgement")
        }
    }

    if (args[0] == "normal") scenario("normal ASR result follows microphone release but precedes model close") {
        val nativeReleased = CountDownLatch(1)
        val sourceReleased = CountDownLatch(1)
        val resultReceived = CountDownLatch(1)
        val workerReleased = CountDownLatch(1)
        val engine = HearingEngine(
            { object : PcmSource {
                override fun start() = Unit
                override fun read(buffer: ShortArray): Int {
                    buffer.fill(42)
                    return buffer.size
                }
                override fun stop() = Unit
                override fun close() { sourceReleased.countDown() }
            } },
            { ProbeBackend(nativeReleased) },
        )
        try {
            check(engine.start { result ->
                check(!result.error && !result.cancelled && result.text == "тестовый результат")
                check(sourceReleased.count == 0L && !PcmCapture.anyBusy())
                engine.whenCurrentTurnWorkerReleased { workerReleased.countDown() }
                check(workerReleased.count == 1L) { "Worker release cannot precede completion callback exit" }
                resultReceived.countDown()
            })
            await(resultReceived, "normal ASR result")
            await(workerReleased, "normal worker-release acknowledgement")
            check(nativeReleased.count == 1L) {
                "ASR completion is not a native model close acknowledgement"
            }
        } finally {
            engine.close()
            await(nativeReleased, "model closed after close request")
        }
    }

    if (args[0] == "close") scenario("close during native loading suppresses callback, not model cleanup") {
        val entered = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val nativeReleased = CountDownLatch(1)
        val callbackCalled = java.util.concurrent.atomic.AtomicBoolean(false)
        val engine = HearingEngine(
            { error("must not capture after close") },
            {
                entered.countDown()
                await(finishLoad, "native load released")
                ProbeBackend(nativeReleased)
            },
        )
        check(engine.start { callbackCalled.set(true) })
        await(entered, "load started")
        engine.close()
        finishLoad.countDown()
        await(nativeReleased, "model disposed")
        check(!callbackCalled.get())
        check(!PcmCapture.anyBusy())
    }

    println("HEARING RELEASE CONTRACT: $passed/$passed PASS [" + args[0] + "]")
}
