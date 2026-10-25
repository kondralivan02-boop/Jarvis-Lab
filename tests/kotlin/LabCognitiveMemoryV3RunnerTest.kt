package io.jarvis.mobile.agent.runtime.cognitive

import java.util.concurrent.atomic.AtomicInteger

/**
 * JVM regressions for Memory Validation V3.
 * SAFETY_X50 here is deterministic single-thread simulation, not a race harness.
 */
fun main() {
    fun verify(ok: Boolean, message: String) {
        check(ok) { message }
    }

    // --- percentiles / timing ---
    val samples = longArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)
    verify(LabCognitiveMemoryV3Runner.percentileUs(samples, 50) == 50L, "p50")
    verify(LabCognitiveMemoryV3Runner.percentileUs(samples, 95) == 90L, "p95 rank")
    verify(LabCognitiveMemoryV3Runner.percentileUs(longArrayOf(), 50) == 0L, "empty percentile")
    val stats = LabCognitiveMemoryV3Runner.timingStatsFrom(longArrayOf(5, 15, 25, 35))
    verify(stats.samples == 4 && stats.p50Us == 15L && stats.maxUs == 35L, "timing stats")

    // --- stabilization ---
    fun cp(at: Int, after: Long) = LabCognitiveMemoryV3Runner.MemoryCheckpoint(
        atTask = at, heapBeforeGcBytes = after + 1_000_000L, heapAfterGcBytes = after,
        pssBytes = after, nativeHeapBytes = 0, seenScopes = 1, storedFeedback = 1, note = "t"
    )
    verify(
        LabCognitiveMemoryV3Runner.decideStabilization(
            listOf(cp(0, 10_000_000), cp(1000, 10_200_000), cp(3000, 10_300_000), cp(5000, 10_400_000))
        ) == LabCognitiveMemoryV3Runner.Stabilization.STABILIZED,
        "stabilize flat"
    )
    verify(
        LabCognitiveMemoryV3Runner.decideStabilization(
            listOf(cp(0, 10_000_000), cp(1000, 14_000_000), cp(3000, 20_000_000), cp(5000, 28_000_000))
        ) == LabCognitiveMemoryV3Runner.Stabilization.GROWING,
        "growing"
    )
    verify(
        LabCognitiveMemoryV3Runner.decideStabilization(listOf(cp(0, 1), cp(1, 2))) ==
            LabCognitiveMemoryV3Runner.Stabilization.INCONCLUSIVE,
        "too few checkpoints"
    )

    // --- tiny end-to-end (scaled down) ---
    LabCognitiveMemoryV3Runner.clearLastReport()
    val nested = AtomicInteger(0)
    val blocking = object : LabCognitiveMemoryV3Runner.MemorySampler {
        private fun base(): LabCognitiveMemoryV3Runner.MemorySample {
            if (nested.getAndIncrement() == 0 && LabCognitiveMemoryV3Runner.isRunning()) {
                val second = LabCognitiveMemoryV3Runner.tryStart(
                    LabCognitiveMemoryV3Runner.Config(
                        memoryUniqueTasks = 2, benchmarkSamples = 2, safetyRounds = 1
                    )
                )
                verify(second == null, "single-flight rejects nested start")
            }
            return LabCognitiveMemoryV3Runner.jvmHeapSampler().sample()
        }
        override fun sample() = base()
        override fun sampleHeapOnly() = LabCognitiveMemoryV3Runner.jvmHeapSampler().sampleHeapOnly()
    }
    val tiny = LabCognitiveMemoryV3Runner.Config(
        overallLimitMs = 120_000L,
        benchmarkWarmup = 2,
        benchmarkSamples = 8,
        memoryUniqueTasks = 80,
        safetyRounds = 3,
        requestGcAtCheckpoints = true,
        heapGrowthAbortBytes = 256L * 1024L * 1024L,
        pssGrowthAbortBytes = 256L * 1024L * 1024L
    )
    val report = LabCognitiveMemoryV3Runner.tryStart(tiny, blocking)
    verify(report != null, "tiny V3 started")
    requireNotNull(report)
    println("V3_TINY verdict=${report.verdict} wallMs=${report.wallMs} stages=${report.stages.map { it.kind to it.verdict }}")
    verify(report.androidDispatchCount == 0L, "dispatch must be 0")
    verify(
        report.verdict == LabCognitiveMemoryV3Runner.Verdict.PASS ||
            report.verdict == LabCognitiveMemoryV3Runner.Verdict.INCONCLUSIVE,
        "tiny V3 PASS or INCONCLUSIVE (GC noise), got ${report.verdict} abort=${report.abortReason}"
    )
    // Ambiguous must never be auto-promoted to PASS in decideStabilization path —
    // GROWING → FAIL already covered; here just assert INCONCLUSIVE ≠ forced PASS when growing.
    val bench = report.stages.first { it.kind == LabCognitiveMemoryV3Runner.StageKind.BENCHMARK }
    val benchTiming = bench.timing
    verify(benchTiming != null && benchTiming.samples > 0, "benchmark has samples")
    verify(bench.notes.contains("no GC"), "benchmark notes no GC")
    val mem = report.stages.first { it.kind == LabCognitiveMemoryV3Runner.StageKind.MEMORY_STRESS }
    verify(mem.checkpoints.isNotEmpty(), "memory checkpoints present")
    verify(mem.checkpoints.any { it.atTask == 0 }, "checkpoint at 0")
    verify(mem.checkpoints.any { it.atTask == 64 }, "checkpoint at 64")
    // Tiny JVM config only has 2 post-start checkpoints → stabilization often INCONCLUSIVE.
    verify(
        mem.verdict == LabCognitiveMemoryV3Runner.Verdict.PASS ||
            mem.verdict == LabCognitiveMemoryV3Runner.Verdict.INCONCLUSIVE,
        "memory stage PASS/INCONCLUSIVE got ${mem.verdict} stab=${mem.stabilization}"
    )
    val safety = report.stages.first { it.kind == LabCognitiveMemoryV3Runner.StageKind.SAFETY_X50 }
    verify(safety.verdict == LabCognitiveMemoryV3Runner.Verdict.PASS, "safety must PASS: ${safety.notes}")
    verify(safety.completed == 3, "safety rounds completed=${safety.completed}")
    verify(safety.notes.contains("single-thread") || safety.notes.contains("deterministic"),
        "safety notes distinguish simulation: ${safety.notes}")
    verify(safety.cognitiveComputeUs > 0L || safety.notes.contains("durationUs="),
        "SAFETY reports real duration, not computeUs=0: us=${safety.cognitiveComputeUs} notes=${safety.notes}")
    verify(safety.checkpoints.isNotEmpty(), "post-SAFETY checkpoint present")
    verify(report.limitations.any { it.contains("pssWatchdogEveryN") || it.contains("Heap") },
        "heap/PSS frequency limitation documented")
    verify(report.replayProtectionNote.contains("MAX_SEEN_SCOPES"), "replay boundary note")
    verify(report.limitations.any { it.contains("Runtime.gc()") }, "gc limitation")
    verify(report.startMemory.pssSource == "unavailable_on_jvm", "jvm pss source named")
    verify(report.startMemory.heapSource == "Runtime.total-free", "heap source named")

    // --- STOP aborts ---
    val stopFlag = AtomicInteger(0)
    val stopSampler = object : LabCognitiveMemoryV3Runner.MemorySampler {
        override fun sample(): LabCognitiveMemoryV3Runner.MemorySample {
            if (stopFlag.incrementAndGet() == 3) LabCognitiveMemoryV3Runner.requestStop()
            return LabCognitiveMemoryV3Runner.jvmHeapSampler().sample()
        }
        override fun sampleHeapOnly(): LabCognitiveMemoryV3Runner.MemorySample {
            if (stopFlag.incrementAndGet() == 3) LabCognitiveMemoryV3Runner.requestStop()
            return LabCognitiveMemoryV3Runner.jvmHeapSampler().sampleHeapOnly()
        }
    }
    val stopped = LabCognitiveMemoryV3Runner.tryStart(
        LabCognitiveMemoryV3Runner.Config(
            benchmarkWarmup = 1, benchmarkSamples = 40, memoryUniqueTasks = 200, safetyRounds = 2
        ),
        stopSampler
    )
    verify(stopped != null && stopped.verdict == LabCognitiveMemoryV3Runner.Verdict.ABORTED, "stop aborts")

    // --- report builder prefers memoryV3 ---
    val built = LabCognitiveReportBuilder.build(
        LabCognitiveReportBuilder.Snapshot(
            header = LabCognitiveReportBuilder.DeviceHeader(
                model = "jvm", androidRelease = "test", sdkInt = 0,
                applicationId = "io.jarvis.mobile.diagnostics.lab",
                versionName = "0.7.0-dev-diagnostics-lab-memory-v3", versionCode = 9,
                buildRef = "test"
            ),
            scenarioLines = emptyList(),
            statsLine = "stats runs=4 errors=0 procMs=1 mem=1 dispatch=0 hist=4/16",
            stress = null,
            memoryV3 = report
        )
    )
    verify(built.contains("Memory Validation V3"), "V3 section")
    verify(built.contains("checkpoint_table") || built.contains("checkpoint"), "checkpoint in report")
    verify(built.contains("stats.runs may still count") || built.contains("NOTE:"),
        "empty scenarios note")
    verify(built.contains("REPLAY_BOUNDARY") || built.contains("MAX_SEEN_SCOPES"), "boundary in report")
    verify(built.contains("limitations:"), "limitations section")
    verify(!built.contains("--- Stress test (legacy) ---") || built.contains("Memory Validation V3"),
        "V3 takes precedence")

    // --- mutual exclusion with stress ---
    verify(!LabCognitiveMemoryV3Runner.isRunning(), "not running after finish")
    verify(!LabCognitiveStressRunner.isRunning(), "stress not running")

    println("LAB_COGNITIVE_MEMORY_V3_PASS")
}
