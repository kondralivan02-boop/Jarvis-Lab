package io.jarvis.mobile.agent.runtime.cognitive

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

fun main() {
    var checks = 0
    fun verify(ok: Boolean, what: String) {
        check(ok) { what }
        checks++
    }

    // Percentile math
    val samples = longArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)
    verify(LabCognitiveStressRunner.percentileUs(samples, 50) == 50L, "p50")
    verify(LabCognitiveStressRunner.percentileUs(samples, 95) == 90L, "p95 rank")
    verify(LabCognitiveStressRunner.percentileUs(longArrayOf(), 50) == 0L, "empty percentile")
    val stats = LabCognitiveStressRunner.timingStatsFrom(longArrayOf(5, 15, 25, 35))
    verify(stats.coldFirstUs == 5L && stats.samples == 4, "cold first")
    verify(stats.maxUs == 35L, "max")

    // Parallel / single-flight: second tryStart returns null while running is simulated
    // by holding the lock via a sampler that attempts nested start.
    val nested = AtomicInteger(0)
    val blockingSampler = LabCognitiveStressRunner.MemorySampler {
        if (nested.getAndIncrement() == 0 && LabCognitiveStressRunner.isRunning()) {
            val second = LabCognitiveStressRunner.tryStart(
                LabCognitiveStressRunner.Config(
                    stabilityCycles = 1, performanceCycles = 1,
                    longLoadCycles = 1, leakDistinctIds = 1,
                    overallLimitMs = 60_000L
                )
            )
            verify(second == null, "no parallel second run")
        }
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        LabCognitiveStressRunner.MemorySample(used, rt.maxMemory(), used)
    }
    LabCognitiveDiagnostics.clear()
    LabCognitiveStressRunner.clearLastReport()
    val tiny = LabCognitiveStressRunner.Config(
        stabilityCycles = 2,
        performanceCycles = 2,
        longLoadCycles = 2,
        leakDistinctIds = 8,
        overallLimitMs = 120_000L,
        p95AbortUs = 5_000_000L
    )
    val report = LabCognitiveStressRunner.tryStart(tiny, blockingSampler)
    verify(report != null, "first run starts")
    verify(report!!.androidDispatchCount == 0L, "dispatch 0")
    verify(report.verdict == LabCognitiveStressRunner.Verdict.PASS, "tiny stress PASS: ${report.abortReason} ${report.stages}")
    verify(report.stages.any { it.kind == LabCognitiveStressRunner.StageKind.LEAK_DISTINCT_IDS &&
        it.verdict == LabCognitiveStressRunner.Verdict.PASS }, "leak stage ran")
    verify(
        report.noteIdenticalRunsNotLeakTest.contains("NOT a leak test"),
        "explicit identical-runs note"
    )
    val leak = report.stages.first { it.kind == LabCognitiveStressRunner.StageKind.LEAK_DISTINCT_IDS }
    verify(leak.completedCycles == 8, "leak used distinct ids count")
    verify(IsolatedCognitiveCycle.seenScopeCount() <= IsolatedCognitiveCycle.MAX_SEEN_SCOPES, "scope cap")

    // Stop button cooperatively aborts
    LabCognitiveDiagnostics.clear()
    val stopFlag = AtomicInteger(0)
    val stopSampler = LabCognitiveStressRunner.MemorySampler {
        if (stopFlag.incrementAndGet() == 3) LabCognitiveStressRunner.requestStop()
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        LabCognitiveStressRunner.MemorySample(used, rt.maxMemory(), used)
    }
    val stopped = LabCognitiveStressRunner.tryStart(
        LabCognitiveStressRunner.Config(
            stabilityCycles = 50, performanceCycles = 50,
            longLoadCycles = 50, leakDistinctIds = 50,
            overallLimitMs = 120_000L, p95AbortUs = 5_000_000L
        ),
        stopSampler
    )
    verify(stopped != null && stopped.verdict == LabCognitiveStressRunner.Verdict.ABORTED, "stop aborts")
    verify(stopped!!.abortReason == "STOP_REQUESTED" ||
        stopped.stages.any { it.abortReason == "STOP_REQUESTED" }, "stop reason")

    // Memory threshold abort via injectable sampler
    LabCognitiveDiagnostics.clear()
    val heap = AtomicLong(1_000_000L)
    val memAbort = LabCognitiveStressRunner.tryStart(
        LabCognitiveStressRunner.Config(
            stabilityCycles = 20, performanceCycles = 20,
            longLoadCycles = 20, leakDistinctIds = 20,
            overallLimitMs = 120_000L, p95AbortUs = 5_000_000L,
            heapGrowthAbortBytes = 5_000_000L
        ),
        LabCognitiveStressRunner.MemorySampler {
            val v = heap.getAndAdd(2_000_000L)
            LabCognitiveStressRunner.MemorySample(v, 64L * 1024L * 1024L, v)
        }
    )
    verify(memAbort != null && memAbort.verdict == LabCognitiveStressRunner.Verdict.ABORTED, "mem abort")
    verify(
        memAbort!!.abortReason?.startsWith("HEAP_GROWTH_") == true ||
            memAbort.stages.any { it.abortReason?.startsWith("HEAP_GROWTH_") == true },
        "heap growth reason"
    )

    // Long-load skipped when stability fails (force fail via dispatch impossible —
    // instead use zero overall limit after first samples by tiny limit)
    LabCognitiveDiagnostics.clear()
    val skipped = LabCognitiveStressRunner.tryStart(
        LabCognitiveStressRunner.Config(
            stabilityCycles = 5, performanceCycles = 5,
            longLoadCycles = 5, leakDistinctIds = 5,
            overallLimitMs = 0L, p95AbortUs = 5_000_000L
        )
    )
    verify(skipped != null, "zero limit run")
    verify(
        skipped!!.stages.any {
            it.kind == LabCognitiveStressRunner.StageKind.LONG_LOAD_2000 &&
                (it.verdict == LabCognitiveStressRunner.Verdict.SKIPPED ||
                    it.verdict == LabCognitiveStressRunner.Verdict.ABORTED)
        },
        "long load not fully PASS when timed out early"
    )

    // Safety stage counts stale rejection
    LabCognitiveDiagnostics.clear()
    val safetyOnly = LabCognitiveStressRunner.tryStart(
        LabCognitiveStressRunner.Config(
            stabilityCycles = 1, performanceCycles = 1,
            longLoadCycles = 1, leakDistinctIds = 4,
            overallLimitMs = 180_000L, p95AbortUs = 5_000_000L
        )
    )
    verify(safetyOnly != null && safetyOnly.verdict == LabCognitiveStressRunner.Verdict.PASS, "safety path PASS")
    val safety = safetyOnly!!.stages.first { it.kind == LabCognitiveStressRunner.StageKind.SAFETY_CHECKS }
    verify(safety.staleRejections >= 1 || safetyOnly.staleRejections >= 1, "stale counted")
    verify(safetyOnly.androidDispatchCount == 0L, "safety dispatch 0")

    // Report builder: always-available clipboard text, bounded, includes scenarios + stress
    val header = LabCognitiveReportBuilder.DeviceHeader(
        model = "SM-A525F", androidRelease = "14", sdkInt = 34,
        applicationId = "io.jarvis.mobile.diagnostics.lab",
        versionName = "0.7.0-dev-diagnostics-lab", versionCode = 8,
        buildRef = "abc"
    )
    val built = LabCognitiveReportBuilder.build(
        LabCognitiveReportBuilder.Snapshot(
            header = header,
            scenarioLines = listOf("PASS FULL_CYCLE", "PASS STOP"),
            statsLine = "stats runs=2 errors=0 dispatch=0",
            stress = safetyOnly
        )
    )
    verify(built.contains("SM-A525F") && built.contains("io.jarvis.mobile.diagnostics.lab"), "header")
    verify(built.contains("PASS FULL_CYCLE") && built.contains("stats runs=2"), "scenarios")
    verify(built.contains("Stress test") && built.contains("LEAK_DISTINCT_IDS"), "stress section")
    verify(built.contains("NOT a leak test"), "leak disclaimer in report")
    verify(built.length <= LabCognitiveReportBuilder.MAX_REPORT_CHARS, "bounded")

    val hugeLines = (1..200).map { "line-$it-" + "x".repeat(100) }
    val truncated = LabCognitiveReportBuilder.build(
        LabCognitiveReportBuilder.Snapshot(header, hugeLines, "stats", null)
    )
    verify(
        truncated.contains("truncated") || truncated.length <= LabCognitiveReportBuilder.MAX_REPORT_CHARS,
        "truncates large scenario dumps"
    )
    verify(truncated.contains("(stress test not run)"), "stress absent message")

    // isRunning false after completion
    verify(!LabCognitiveStressRunner.isRunning(), "not running after finish")

    println("LAB_COGNITIVE_STRESS_RUNNER_PASS checks=$checks android_dispatch=0")
}
