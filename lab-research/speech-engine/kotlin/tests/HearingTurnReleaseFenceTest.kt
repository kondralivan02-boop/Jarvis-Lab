package io.jarvis.mobile.hearing

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private var passed = 0
private fun test(label: String, action: () -> Unit) {
    action()
    println("PASS $label")
    passed++
}

fun main() {
    test("idle fence can complete without a turn") {
        val fence = HearingTurnReleaseFence()
        var called = false
        fence.whenCurrentReleased { called = true }
        check(called)
    }
    test("cancel callback cannot fake worker release") {
        val fence = HearingTurnReleaseFence()
        val turn = fence.begin()
        var calls = 0
        fence.whenCurrentReleased { calls++ }
        check(calls == 0)
        // A cancelled-result callback may have fired here: no release yet.
        fence.finish(turn)
        check(calls == 1)
    }
    test("late observers receive completed release") {
        val fence = HearingTurnReleaseFence()
        val t = fence.begin()
        fence.finish(t)
        var calls = 0
        fence.whenCurrentReleased { calls++ }
        check(calls == 1)
    }
    test("new turn cannot be released by prior turn") {
        val fence = HearingTurnReleaseFence()
        val t1 = fence.begin()
        var first = 0
        fence.whenCurrentReleased { first++ }
        val t2 = fence.begin()
        var second = 0
        fence.whenCurrentReleased { second++ }
        fence.finish(t1)
        check(first == 1 && second == 0)
        fence.finish(t2)
        check(first == 1 && second == 1)
    }
    test("reentrant start targets the correct next turn") {
        val fence = HearingTurnReleaseFence()
        val first = fence.begin()
        var next = 0L
        var newReleased = false
        fence.whenCurrentReleased {
            next = fence.begin()
            fence.whenCurrentReleased { newReleased = true }
        }
        fence.finish(first)
        check(next == first + 1 && !newReleased)
        fence.finish(next)
        check(newReleased)
    }
    test("one failed observer cannot suppress another") {
        val fence = HearingTurnReleaseFence()
        val t = fence.begin()
        var ok = false
        fence.whenCurrentReleased { error("observer bug") }
        fence.whenCurrentReleased { ok = true }
        fence.finish(t)
        check(ok)
    }
    test("several listeners receive a single turn release") {
        val fence = HearingTurnReleaseFence()
        val t = fence.begin()
        val called = BooleanArray(10)
        for (i in called.indices) fence.whenCurrentReleased { called[i] = true }
        check(called.none { it })
        fence.finish(t)
        check(called.all { it })
    }
    test("concurrent registration waits for worker drain") {
        val fence = HearingTurnReleaseFence()
        val t = fence.begin()
        val ready = CountDownLatch(16)
        val done = CountDownLatch(16)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(16) {
                pool.execute {
                    fence.whenCurrentReleased { done.countDown() }
                    ready.countDown()
                }
            }
            check(ready.await(5, TimeUnit.SECONDS))
            check(done.count == 16L)
            fence.finish(t)
            check(done.await(5, TimeUnit.SECONDS))
        } finally { pool.shutdownNow() }
    }
    test("out-of-order finish is rejected") {
        val fence = HearingTurnReleaseFence()
        val t1 = fence.begin()
        val t2 = fence.begin()
        check(runCatching { fence.finish(t2) }.isFailure)
        fence.finish(t1)
        fence.finish(t2)
    }
    println("HEARING TURN RELEASE FENCE: $passed/$passed PASS")
}
