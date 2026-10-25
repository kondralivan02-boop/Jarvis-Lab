package io.jarvis.mobile.agent.runtime.cognitive

import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Real multithreaded race: concurrent tryStart of Stress and Memory V3.
 * Distinct from SAFETY_X50 deterministic single-thread simulations.
 */
fun main() {
    fun verify(ok: Boolean, msg: String) = check(ok) { msg }

    // Exception path releases lock.
    verify(LabCognitiveDiagnosticRunLock.tryAcquire(LabCognitiveDiagnosticRunLock.Owner.MEMORY_V3), "acq")
    try {
        error("boom")
    } catch (_: Throwable) {
        LabCognitiveDiagnosticRunLock.release(LabCognitiveDiagnosticRunLock.Owner.MEMORY_V3)
    }
    verify(!LabCognitiveDiagnosticRunLock.isBusy(), "released after exception")
    verify(LabCognitiveDiagnosticRunLock.tryAcquire(LabCognitiveDiagnosticRunLock.Owner.STRESS), "reacq")
    LabCognitiveDiagnosticRunLock.release(LabCognitiveDiagnosticRunLock.Owner.STRESS)

    val starts = AtomicInteger(0)
    val nulls = AtomicInteger(0)
    val errors = AtomicReference<String?>(null)
    val barrier = CyclicBarrier(2)
    val done = CountDownLatch(2)

    val stressThread = Thread {
        try {
            barrier.await(5, TimeUnit.SECONDS)
            val r = LabCognitiveStressRunner.tryStart(
                LabCognitiveStressRunner.Config(
                    stabilityCycles = 2, performanceCycles = 2,
                    longLoadCycles = 2, leakDistinctIds = 4,
                    overallLimitMs = 60_000L, p95AbortUs = 5_000_000L
                )
            )
            if (r == null) nulls.incrementAndGet() else starts.incrementAndGet()
        } catch (t: Throwable) {
            errors.compareAndSet(null, "stress:" + t.message)
        } finally {
            done.countDown()
        }
    }
    val memoryThread = Thread {
        try {
            barrier.await(5, TimeUnit.SECONDS)
            val r = LabCognitiveMemoryV3Runner.tryStart(
                LabCognitiveMemoryV3Runner.Config(
                    benchmarkWarmup = 0, benchmarkSamples = 2,
                    memoryUniqueTasks = 8, safetyRounds = 1,
                    overallLimitMs = 60_000L, requestGcAtCheckpoints = false
                )
            )
            if (r == null) nulls.incrementAndGet() else starts.incrementAndGet()
        } catch (t: Throwable) {
            errors.compareAndSet(null, "memory:" + t.message)
        } finally {
            done.countDown()
        }
    }
    stressThread.start()
    memoryThread.start()
    verify(done.await(90, TimeUnit.SECONDS), "threads finished")
    verify(errors.get() == null, "no errors: ${errors.get()}")
    verify(starts.get() == 1, "exactly one runner started, starts=${starts.get()}")
    verify(nulls.get() == 1, "exactly one rejected, nulls=${nulls.get()}")
    verify(!LabCognitiveDiagnosticRunLock.isBusy(), "lock free after both finish")
    verify(!LabCognitiveStressRunner.isRunning() && !LabCognitiveMemoryV3Runner.isRunning(), "idle")

    // Repeat start after exception in tryStart body is covered by lock release in finally.
    val again = LabCognitiveMemoryV3Runner.tryStart(
        LabCognitiveMemoryV3Runner.Config(
            benchmarkWarmup = 0, benchmarkSamples = 1,
            memoryUniqueTasks = 2, safetyRounds = 1, requestGcAtCheckpoints = false
        )
    )
    verify(again != null, "restart after parallel exclusion works")
    verify(!LabCognitiveDiagnosticRunLock.isBusy(), "idle after solo")

    println("LAB_COGNITIVE_DIAGNOSTIC_RUN_LOCK_PASS starts=1 nulls=1")
}
