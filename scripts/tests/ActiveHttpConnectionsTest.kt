// Standalone JVM regression test (no Android SDK needed):
// kotlinc app/src/main/java/io/jarvis/mobile/openai/ActiveHttpConnections.kt \
//   scripts/tests/ActiveHttpConnectionsTest.kt -include-runtime -d /tmp/jarvis-http-test.jar
// java -jar /tmp/jarvis-http-test.jar
package io.jarvis.mobile.openai

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.InterruptedIOException

private class FakeConn : HttpURLConnection(URL("https://example.invalid")) {
    @Volatile var disconnected = false
    override fun disconnect() { disconnected = true }
    override fun usingProxy() = false
    override fun connect() {}
}

fun main() {
    val registry = ActiveHttpConnections()
    val started = CountDownLatch(1)
    val done = CountDownLatch(1)
    val a = FakeConn()
    val worker = Thread {
        val thread = registry.register(a)
        started.countDown()
        try {
            while (!Thread.currentThread().isInterrupted) Thread.sleep(5)
        } catch (_: InterruptedException) {
        } finally {
            registry.close(thread, a)
            done.countDown()
        }
    }
    worker.start()
    check(started.await(2, TimeUnit.SECONDS)) { "Worker did not start" }
    registry.cancel(worker)
    check(done.await(2, TimeUnit.SECONDS)) { "Worker did not finish" }
    check(a.disconnected) { "Connection was not closed" }
    println("PASS: cancels own worker and disconnects connection")

    val other = FakeConn()
    registry.register(other)
    registry.cancel(worker)
    check(!other.disconnected) { "Unrelated connection was disconnected" }
    registry.close(Thread.currentThread(), other)
    check(other.disconnected)
    println("PASS: does not disconnect another worker's connection")

    val interrupted = FakeConn()
    Thread.currentThread().interrupt()
    try {
        registry.register(interrupted)
        error("Interrupted registration unexpectedly succeeded")
    } catch (_: InterruptedIOException) {
        check(interrupted.disconnected)
    } finally {
        Thread.interrupted()
    }
    println("PASS: cancellation before registration closes the connection")
}
