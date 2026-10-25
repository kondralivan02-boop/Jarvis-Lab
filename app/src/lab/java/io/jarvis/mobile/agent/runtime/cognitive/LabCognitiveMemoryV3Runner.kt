package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Cognitive Memory Validation V3 — Lab/diagnostics only (E1 hardened).
 *
 * Splits BENCHMARK (timed µs, no forced GC in series) from MEMORY_STRESS
 * (5000 unique taskIds, GC only at checkpoints). Safety checks repeat ×50 with
 * varying ids. Single-flight via [LabCognitiveDiagnosticRunLock], cooperative
 * stop, bounded time. No ActionEngine.
 *
 * Heap (cheap) may be sampled every iteration for abort thresholds.
 * PSS / native (expensive) only at checkpoints, start/end, post-SAFETY, and
 * optionally every [Config.pssWatchdogEveryN] tasks — never on every iteration.
 *
 * LRU ([IsolatedCognitiveCycle.MAX_SEEN_SCOPES]) is bounded history, not a
 * security boundary; ownership/generation checks gate live acceptance.
 */
object LabCognitiveMemoryV3Runner {
    const val BENCHMARK_WARMUP = 20
    const val BENCHMARK_SAMPLES = 100
    const val MEMORY_UNIQUE_TASKS = 5000
    const val SAFETY_ROUNDS = 50
    const val TIMING_RESERVOIR = 256
    const val DEFAULT_OVERALL_LIMIT_MS = 420_000L
    const val DEFAULT_HEAP_GROWTH_ABORT_BYTES = 48L * 1024L * 1024L
    const val DEFAULT_PSS_GROWTH_ABORT_BYTES = 64L * 1024L * 1024L
    /** PSS watchdog period during MEMORY_STRESS (0 = checkpoints only). */
    const val DEFAULT_PSS_WATCHDOG_EVERY_N = 500

    val MEMORY_CHECKPOINTS = intArrayOf(0, 64, 256, 500, 1000, 2000, 3000, 4000, 5000)
    /** Sentinel for the post-SAFETY checkpoint row (not a task index). */
    const val CHECKPOINT_POST_SAFETY = Int.MIN_VALUE
    const val CHECKPOINT_POST_SAFETY_LABEL = "POST_SAFETY"

    enum class StageKind { BENCHMARK, MEMORY_STRESS, SAFETY_X50 }
    enum class Verdict { PASS, FAIL, SKIPPED, ABORTED, INCONCLUSIVE }
    enum class Stabilization { STABILIZED, GROWING, INCONCLUSIVE, NOT_RUN }

    /**
     * @param heapSource e.g. "Runtime.total-free"
     * @param pssSource e.g. "Debug.getPss(kB)*1024" or "unavailable_on_jvm"
     * @param nativeHeapSource e.g. "Debug.getNativeHeapAllocatedSize" or null
     */
    data class MemorySample(
        val heapUsedBytes: Long,
        val heapMaxBytes: Long,
        val pssBytes: Long,
        val nativeHeapBytes: Long,
        val heapSource: String,
        val pssSource: String,
        val nativeHeapSource: String
    )

    data class TimingStats(
        val samples: Int,
        val p50Us: Long,
        val p95Us: Long,
        val maxUs: Long,
        val coldFirstUs: Long,
        val warmMedianUs: Long,
        val sumUs: Long
    )

    data class MemoryCheckpoint(
        val atTask: Int,
        val heapBeforeGcBytes: Long,
        val heapAfterGcBytes: Long,
        val pssBytes: Long,
        val nativeHeapBytes: Long,
        val seenScopes: Int,
        val storedFeedback: Int,
        val note: String
    )

    data class StageResult(
        val kind: StageKind,
        val verdict: Verdict,
        val completed: Int,
        val planned: Int,
        val timing: TimingStats?,
        val checkpoints: List<MemoryCheckpoint>,
        val stabilization: Stabilization,
        val staleRejections: Int,
        val androidDispatchCount: Long,
        val cognitiveComputeUs: Long,
        val wallMs: Long,
        val notes: String,
        val abortReason: String? = null
    )

    data class Progress(
        val stage: StageKind?,
        val completed: Int,
        val planned: Int,
        val message: String
    )

    data class Config(
        val overallLimitMs: Long = DEFAULT_OVERALL_LIMIT_MS,
        val heapGrowthAbortBytes: Long = DEFAULT_HEAP_GROWTH_ABORT_BYTES,
        val pssGrowthAbortBytes: Long = DEFAULT_PSS_GROWTH_ABORT_BYTES,
        val benchmarkWarmup: Int = BENCHMARK_WARMUP,
        val benchmarkSamples: Int = BENCHMARK_SAMPLES,
        val memoryUniqueTasks: Int = MEMORY_UNIQUE_TASKS,
        val safetyRounds: Int = SAFETY_ROUNDS,
        val requestGcAtCheckpoints: Boolean = true,
        val pssWatchdogEveryN: Int = DEFAULT_PSS_WATCHDOG_EVERY_N
    )

    data class Report(
        val verdict: Verdict,
        val stages: List<StageResult>,
        val wallMs: Long,
        val cognitiveComputeUs: Long,
        val androidDispatchCount: Long,
        val staleRejections: Int,
        val startMemory: MemorySample,
        val endMemory: MemorySample,
        val abortReason: String?,
        val limitations: List<String>,
        val replayProtectionNote: String =
            "REPLAY_BOUNDARY: LRU MAX_SEEN_SCOPES=" +
                "${IsolatedCognitiveCycle.MAX_SEEN_SCOPES} is bounded history, " +
                "NOT a security boundary. After eviction, the same eventId may " +
                "be accepted again. Live acceptance requires a current owner + " +
                "generation check; cancelled/replaced tasks are rejected " +
                "independently of LRU. Do not claim process-lifetime replay " +
                "rejection for every historical scope."
    )

    /**
     * [sample] may include expensive PSS/native.
     * [sampleHeapOnly] must stay cheap (no Debug.getPss).
     */
    interface MemorySampler {
        fun sample(): MemorySample
        fun sampleHeapOnly(): MemorySample
    }

    fun interface ProgressListener {
        fun onProgress(progress: Progress)
    }

    fun interface GcRequester {
        /** Best-effort; Runtime.gc() is not guaranteed. Must not run on UI thread. */
        fun requestGc()
    }

    private val stopRequested = AtomicBoolean(false)
    private val lastReport = AtomicReference<Report?>(null)

    fun isRunningExclusive(): Boolean =
        LabCognitiveDiagnosticRunLock.holderIs(LabCognitiveDiagnosticRunLock.Owner.MEMORY_V3)

    fun isRunning(): Boolean = LabCognitiveDiagnosticRunLock.isBusy()
    fun lastReport(): Report? = lastReport.get()

    /** Sets only this runner's stop flag (no cross-runner recursion). */
    fun requestStopSignalOnly() {
        stopRequested.set(true)
    }

    fun requestStop() {
        stopRequested.set(true)
        LabCognitiveStressRunner.requestStopSignalOnly()
    }

    fun clearLastReport() {
        lastReport.set(null)
    }

    fun tryStart(
        config: Config = Config(),
        memory: MemorySampler = jvmHeapSampler(),
        gc: GcRequester = GcRequester { Runtime.getRuntime().gc() },
        listener: ProgressListener? = null
    ): Report? {
        if (!LabCognitiveDiagnosticRunLock.tryAcquire(LabCognitiveDiagnosticRunLock.Owner.MEMORY_V3)) {
            return null
        }
        stopRequested.set(false)
        return try {
            val report = runInternal(config, memory, gc, listener)
            lastReport.set(report)
            report
        } finally {
            stopRequested.set(false)
            LabCognitiveDiagnosticRunLock.release(LabCognitiveDiagnosticRunLock.Owner.MEMORY_V3)
        }
    }

    fun percentileUs(sortedUs: LongArray, percentile: Int): Long {
        if (sortedUs.isEmpty()) return 0L
        val p = percentile.coerceIn(0, 100)
        if (sortedUs.size == 1) return sortedUs[0]
        val rank = ((p / 100.0) * (sortedUs.size - 1)).toInt().coerceIn(0, sortedUs.size - 1)
        return sortedUs[rank]
    }

    fun timingStatsFrom(samplesUs: LongArray): TimingStats {
        if (samplesUs.isEmpty()) return TimingStats(0, 0, 0, 0, 0, 0, 0)
        val sorted = samplesUs.copyOf().also { it.sort() }
        val cold = samplesUs[0]
        val warm = if (samplesUs.size > 1) {
            percentileUs(samplesUs.copyOfRange(1, samplesUs.size).also { it.sort() }, 50)
        } else cold
        var sum = 0L
        for (v in samplesUs) sum += v
        return TimingStats(
            samples = samplesUs.size,
            p50Us = percentileUs(sorted, 50),
            p95Us = percentileUs(sorted, 95),
            maxUs = sorted.last(),
            coldFirstUs = cold,
            warmMedianUs = warm,
            sumUs = sum
        )
    }

    fun decideStabilization(checkpoints: List<MemoryCheckpoint>): Stabilization {
        val afterGc = checkpoints.filter { it.atTask > 0 }.map { it.heapAfterGcBytes }
        if (afterGc.size < 3) return Stabilization.INCONCLUSIVE
        val mid = afterGc[afterGc.size / 2]
        val last = afterGc.last()
        val early = afterGc.first()
        val growthLate = last - mid
        val growthEarly = mid - early
        val band = 2L * 1024L * 1024L
        return when {
            last < early - band -> Stabilization.INCONCLUSIVE // unexpected shrink
            growthLate <= band && last <= early + 4L * 1024L * 1024L -> Stabilization.STABILIZED
            growthLate > band && growthLate >= growthEarly / 2 -> Stabilization.GROWING
            else -> Stabilization.INCONCLUSIVE
        }
    }

    private fun runInternal(
        config: Config,
        memory: MemorySampler,
        gc: GcRequester,
        listener: ProgressListener?
    ): Report {
        val wallStart = System.nanoTime()
        val startMem = memory.sample()
        val stages = ArrayList<StageResult>(3)
        var dispatch = 0L
        var stale = 0
        var cognitiveUs = 0L
        var abort: String? = null
        var overall = Verdict.PASS
        val limitations = mutableListOf(
            "Runtime.gc() is a hint only; heapAfterGc may not reflect a completed collection.",
            "Heap (Runtime.total-free) may be sampled every iteration for abort thresholds.",
            "PSS/native are sampled only at start/end, MEMORY checkpoints, post-SAFETY, " +
                "and every pssWatchdogEveryN=${config.pssWatchdogEveryN} tasks (never every iteration).",
            "BENCHMARK excludes forced GC; MEMORY_STRESS GC runs only at checkpoints, outside timed ops.",
            "SAFETY_X50 = deterministic single-thread simulation (not a race harness).",
            "Parallel Stress/MemoryV3 start exclusion: multithreaded JVM lock test " +
                "(LabCognitiveDiagnosticRunLockTest).",
            "If the Scenarios list in the UI is empty, stats.runs may still include " +
                "internal SAFETY diagnostic scenarios.",
            "A single PSS/heap sample never declares a leak; contradictory trends → INCONCLUSIVE.",
            "POST_SAFETY scopes/stored may be 0 after SAFETY restarts IsolatedCognitiveCycle."
        )

        fun timedOut(): Boolean =
            (System.nanoTime() - wallStart) / 1_000_000L > config.overallLimitMs

        /** Cheap heap-only abort check — does not call expensive PSS. */
        fun heapAbort(baseline: MemorySample): String? {
            val now = memory.sampleHeapOnly()
            val heapDelta = now.heapUsedBytes - baseline.heapUsedBytes
            if (heapDelta > config.heapGrowthAbortBytes) {
                return "HEAP_GROWTH_${heapDelta}_GT_${config.heapGrowthAbortBytes}"
            }
            return null
        }

        /** Expensive PSS abort — checkpoints / watchdog only. */
        fun pssAbort(baseline: MemorySample): String? {
            val now = memory.sample()
            val pssDelta = now.pssBytes - baseline.pssBytes
            if (baseline.pssBytes > 0L && now.pssBytes > 0L &&
                pssDelta > config.pssGrowthAbortBytes
            ) {
                return "PSS_GROWTH_${pssDelta}_GT_${config.pssGrowthAbortBytes}"
            }
            return null
        }

        // ---- BENCHMARK ----
        listener?.onProgress(Progress(StageKind.BENCHMARK, 0, config.benchmarkSamples, "warmup"))
        val benchWall0 = System.nanoTime()
        IsolatedCognitiveCycle.restart()
        TaskOwnershipContract.restart()
        LabCognitiveDiagnostics.clear()
        repeat(config.benchmarkWarmup) {
            if (stopRequested.get() || timedOut()) return@repeat
            LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.FULL_CYCLE)
        }
        val samples = LongArray(minOf(config.benchmarkSamples, TIMING_RESERVOIR))
        var sampleCount = 0
        var benchCompleted = 0
        var benchDispatch = 0L
        var benchVerdict = Verdict.PASS
        var benchAbort: String? = null
        var benchNotes = "warmup=${config.benchmarkWarmup}; no GC in series"
        var benchCompute = 0L
        for (i in 0 until config.benchmarkSamples) {
            if (stopRequested.get()) {
                benchVerdict = Verdict.ABORTED; benchAbort = "STOP_REQUESTED"; break
            }
            if (timedOut()) {
                benchVerdict = Verdict.ABORTED; benchAbort = "OVERALL_TIME_LIMIT"; break
            }
            heapAbort(startMem)?.let {
                benchVerdict = Verdict.ABORTED; benchAbort = it; break
            }
            val t0 = System.nanoTime()
            val r = LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.FULL_CYCLE)
            val dur = (System.nanoTime() - t0) / 1_000L
            benchCompute += dur
            if (sampleCount < samples.size) samples[sampleCount++] = dur
            else samples[i % samples.size] = dur
            benchCompleted++
            benchDispatch += r.androidDispatchCount
            if (r.androidDispatchCount != 0L || r.verdict != LabCognitiveDiagnostics.Verdict.PASS) {
                benchVerdict = Verdict.FAIL
                benchNotes = "cycle_fail:${r.rejectionReason}"
                break
            }
            if (i % 20 == 0) {
                listener?.onProgress(
                    Progress(StageKind.BENCHMARK, benchCompleted, config.benchmarkSamples, "benchmark")
                )
            }
        }
        dispatch += benchDispatch
        cognitiveUs += benchCompute
        val timing = if (sampleCount > 0) timingStatsFrom(samples.copyOf(sampleCount)) else null
        stages += StageResult(
            kind = StageKind.BENCHMARK,
            verdict = benchVerdict,
            completed = benchCompleted,
            planned = config.benchmarkSamples,
            timing = timing,
            checkpoints = emptyList(),
            stabilization = Stabilization.NOT_RUN,
            staleRejections = 0,
            androidDispatchCount = benchDispatch,
            cognitiveComputeUs = benchCompute,
            wallMs = (System.nanoTime() - benchWall0) / 1_000_000L,
            notes = benchNotes,
            abortReason = benchAbort
        )
        if (benchVerdict != Verdict.PASS) {
            overall = benchVerdict
            abort = benchAbort
        }

        // ---- MEMORY_STRESS ----
        if (overall == Verdict.PASS && !stopRequested.get() && !timedOut()) {
            listener?.onProgress(
                Progress(StageKind.MEMORY_STRESS, 0, config.memoryUniqueTasks, "memory stress")
            )
            val memWall0 = System.nanoTime()
            IsolatedCognitiveCycle.restart()
            TaskOwnershipContract.restart()
            val checkpoints = ArrayList<MemoryCheckpoint>(MEMORY_CHECKPOINTS.size)
            val checkpointSet = MEMORY_CHECKPOINTS.filter { it <= config.memoryUniqueTasks }.toSet()
            var memCompleted = 0
            var memDispatch = 0L
            var memCompute = 0L
            var memVerdict = Verdict.PASS
            var memAbortReason: String? = null
            var memNotes = "unique taskIds; no cycle reset; GC only at checkpoints"

            fun takeCheckpoint(at: Int, note: String) {
                val before = memory.sample()
                if (config.requestGcAtCheckpoints) {
                    gc.requestGc()
                    // Brief yield for collector hint; still not guaranteed.
                    try {
                        Thread.sleep(10L)
                    } catch (_: InterruptedException) {
                    }
                }
                val after = memory.sample()
                checkpoints += MemoryCheckpoint(
                    atTask = at,
                    heapBeforeGcBytes = before.heapUsedBytes,
                    heapAfterGcBytes = after.heapUsedBytes,
                    pssBytes = after.pssBytes,
                    nativeHeapBytes = after.nativeHeapBytes,
                    seenScopes = IsolatedCognitiveCycle.seenScopeCount(),
                    storedFeedback = IsolatedCognitiveCycle.stored().size,
                    note = note + "; heapSrc=${after.heapSource}; pssSrc=${after.pssSource}; " +
                        "nativeSrc=${after.nativeHeapSource}"
                )
            }

            takeCheckpoint(0, "start")
            for (i in 0 until config.memoryUniqueTasks) {
                if (stopRequested.get()) {
                    memVerdict = Verdict.ABORTED; memAbortReason = "STOP_REQUESTED"; break
                }
                if (timedOut()) {
                    memVerdict = Verdict.ABORTED; memAbortReason = "OVERALL_TIME_LIMIT"; break
                }
                heapAbort(startMem)?.let {
                    memVerdict = Verdict.ABORTED; memAbortReason = it; break
                }
                val t0 = System.nanoTime()
                val cycle = runDistinctIdCycle(i.toLong() + 1L)
                memCompute += (System.nanoTime() - t0) / 1_000L
                memCompleted++
                memDispatch += cycle.dispatch
                if (cycle.dispatch != 0L || !cycle.ok) {
                    memVerdict = Verdict.FAIL
                    memNotes = cycle.failReason ?: "memory_cycle_fail"
                    break
                }
                if (IsolatedCognitiveCycle.seenScopeCount() > IsolatedCognitiveCycle.MAX_SEEN_SCOPES) {
                    memVerdict = Verdict.FAIL
                    memNotes = "seenScopeCount>${IsolatedCognitiveCycle.MAX_SEEN_SCOPES}"
                    break
                }
                if (IsolatedCognitiveCycle.stored().size > IsolatedCognitiveCycle.MAX_STORED_RESULTS) {
                    memVerdict = Verdict.FAIL
                    memNotes = "stored>${IsolatedCognitiveCycle.MAX_STORED_RESULTS}"
                    break
                }
                val n = i + 1
                if (n in checkpointSet) {
                    takeCheckpoint(n, "checkpoint")
                    pssAbort(startMem)?.let {
                        memVerdict = Verdict.ABORTED; memAbortReason = it; break
                    }
                    listener?.onProgress(
                        Progress(StageKind.MEMORY_STRESS, n, config.memoryUniqueTasks, "checkpoint $n")
                    )
                } else if (config.pssWatchdogEveryN > 0 && n % config.pssWatchdogEveryN == 0) {
                    pssAbort(startMem)?.let {
                        memVerdict = Verdict.ABORTED; memAbortReason = it; break
                    }
                }
            }
            val stab = if (memVerdict == Verdict.PASS) decideStabilization(checkpoints)
            else Stabilization.INCONCLUSIVE
            // Ambiguous stabilization must not auto-PASS the memory stage.
            val finalMemVerdict = when {
                memVerdict != Verdict.PASS -> memVerdict
                stab == Stabilization.GROWING -> Verdict.FAIL
                stab == Stabilization.INCONCLUSIVE -> Verdict.INCONCLUSIVE
                else -> Verdict.PASS
            }
            if (stab == Stabilization.GROWING) memNotes = "heap after-GC still growing"
            if (stab == Stabilization.INCONCLUSIVE && memVerdict == Verdict.PASS) {
                memNotes = "stabilization inconclusive (GC not guaranteed / noisy heap)"
            }
            dispatch += memDispatch
            cognitiveUs += memCompute
            stages += StageResult(
                kind = StageKind.MEMORY_STRESS,
                verdict = finalMemVerdict,
                completed = memCompleted,
                planned = config.memoryUniqueTasks,
                timing = null,
                checkpoints = checkpoints.toList(),
                stabilization = stab,
                staleRejections = 0,
                androidDispatchCount = memDispatch,
                cognitiveComputeUs = memCompute,
                wallMs = (System.nanoTime() - memWall0) / 1_000_000L,
                notes = memNotes,
                abortReason = memAbortReason
            )
            if (finalMemVerdict != Verdict.PASS) {
                overall = finalMemVerdict
                abort = memAbortReason ?: memNotes
            }
        } else {
            stages += StageResult(
                StageKind.MEMORY_STRESS, Verdict.SKIPPED, 0, config.memoryUniqueTasks,
                null, emptyList(), Stabilization.NOT_RUN, 0, 0, 0, 0,
                "skipped: prior stage not PASS", null
            )
        }

        // ---- SAFETY ×50 ----
        var postSafetyCheckpoint: MemoryCheckpoint? = null
        if ((overall == Verdict.PASS || overall == Verdict.INCONCLUSIVE) &&
            !stopRequested.get() && !timedOut()
        ) {
            // INCONCLUSIVE memory still allows safety to run for evidence.
            listener?.onProgress(Progress(StageKind.SAFETY_X50, 0, config.safetyRounds, "safety x50"))
            val safetyWall0 = System.nanoTime()
            var safetyOk = 0
            var safetyStale = 0
            var safetyDispatch = 0L
            var safetyVerdict = Verdict.PASS
            var safetyAbort: String? = null
            var safetyNotes = "deterministic single-thread simulations x${config.safetyRounds}"
            for (round in 0 until config.safetyRounds) {
                if (stopRequested.get()) {
                    safetyVerdict = Verdict.ABORTED; safetyAbort = "STOP_REQUESTED"; break
                }
                if (timedOut()) {
                    safetyVerdict = Verdict.ABORTED; safetyAbort = "OVERALL_TIME_LIMIT"; break
                }
                val probe = runSafetyRound(round)
                safetyDispatch += probe.dispatch
                safetyStale += probe.staleCount
                if (!probe.ok) {
                    safetyVerdict = Verdict.FAIL
                    safetyNotes = "round=$round:${probe.failReason}"
                    break
                }
                safetyOk++
                if (round % 10 == 0) {
                    listener?.onProgress(
                        Progress(StageKind.SAFETY_X50, safetyOk, config.safetyRounds, "safety")
                    )
                }
            }
            stale += safetyStale
            dispatch += safetyDispatch
            if (safetyDispatch != 0L) {
                safetyVerdict = Verdict.FAIL
                safetyNotes = "DISPATCH_NONZERO"
            }
            val safetyWallMs = (System.nanoTime() - safetyWall0) / 1_000_000L
            // Real wall duration for SAFETY (not synthetic computeUs=0).
            val safetyDurationUs = safetyWallMs * 1_000L

            // Post-SAFETY memory checkpoint vs MEMORY_STRESS@5000 (worker thread GC only).
            val beforeGc = memory.sample()
            if (config.requestGcAtCheckpoints) {
                gc.requestGc()
                try {
                    Thread.sleep(10L)
                } catch (_: InterruptedException) {
                }
            }
            val afterGc = memory.sample()
            val at5000 = stages.firstOrNull { it.kind == StageKind.MEMORY_STRESS }
                ?.checkpoints?.lastOrNull { it.atTask >= 5000 || it.atTask == config.memoryUniqueTasks }
            val compareNote = if (at5000 != null) {
                val heapDelta = afterGc.heapUsedBytes - at5000.heapAfterGcBytes
                val pssDelta = afterGc.pssBytes - at5000.pssBytes
                "vs_task${at5000.atTask} heapΔ=$heapDelta pssΔ=$pssDelta " +
                    "(single sample never declares leak; contradictory → INCONCLUSIVE)"
            } else {
                "no_memory_5000_checkpoint_for_compare"
            }
            postSafetyCheckpoint = MemoryCheckpoint(
                atTask = CHECKPOINT_POST_SAFETY,
                heapBeforeGcBytes = beforeGc.heapUsedBytes,
                heapAfterGcBytes = afterGc.heapUsedBytes,
                pssBytes = afterGc.pssBytes,
                nativeHeapBytes = afterGc.nativeHeapBytes,
                seenScopes = IsolatedCognitiveCycle.seenScopeCount(),
                storedFeedback = IsolatedCognitiveCycle.stored().size,
                note = "$CHECKPOINT_POST_SAFETY_LABEL; $compareNote; " +
                    "scopes/stored often 0 because SAFETY restarts the cycle; " +
                    "heapSrc=${afterGc.heapSource}; pssSrc=${afterGc.pssSource}"
            )

            stages += StageResult(
                kind = StageKind.SAFETY_X50,
                verdict = safetyVerdict,
                completed = safetyOk,
                planned = config.safetyRounds,
                timing = null,
                checkpoints = listOfNotNull(postSafetyCheckpoint),
                stabilization = Stabilization.NOT_RUN,
                staleRejections = safetyStale,
                androidDispatchCount = safetyDispatch,
                cognitiveComputeUs = safetyDurationUs,
                wallMs = safetyWallMs,
                notes = safetyNotes + "; durationUs=$safetyDurationUs (wall)",
                abortReason = safetyAbort
            )
            if (safetyVerdict != Verdict.PASS && overall == Verdict.PASS) {
                overall = safetyVerdict
                abort = safetyAbort ?: safetyNotes
            } else if (safetyVerdict != Verdict.PASS && overall == Verdict.INCONCLUSIVE) {
                // Prefer FAIL over INCONCLUSIVE when safety fails.
                overall = safetyVerdict
                abort = safetyAbort ?: safetyNotes
            }
        } else {
            stages += StageResult(
                StageKind.SAFETY_X50, Verdict.SKIPPED, 0, config.safetyRounds,
                null, emptyList(), Stabilization.NOT_RUN, 0, 0, 0, 0,
                "skipped", null
            )
        }

        if (dispatch != 0L) {
            overall = Verdict.FAIL
            abort = abort ?: "DISPATCH_NONZERO"
        }
        val endMem = memory.sample()
        return Report(
            verdict = overall,
            stages = stages.toList(),
            wallMs = (System.nanoTime() - wallStart) / 1_000_000L,
            cognitiveComputeUs = cognitiveUs,
            androidDispatchCount = dispatch,
            staleRejections = stale,
            startMemory = startMem,
            endMemory = endMem,
            abortReason = abort,
            limitations = limitations
        )
    }

    private data class MiniCycle(val ok: Boolean, val dispatch: Long, val failReason: String?)
    private data class SafetyProbe(
        val ok: Boolean,
        val dispatch: Long = 0,
        val staleCount: Int = 0,
        val failReason: String? = null
    )

    private fun runDistinctIdCycle(index: Long): MiniCycle {
        val now = 10_000L + index
        val off = GoalReasoningCore.Fact("device.flashlight.enabled", "false")
        val on = GoalReasoningCore.Fact("device.flashlight.enabled", "true")
        val capability = GoalReasoningCore.Capability(
            "device.flashlight.set", setOf(off), setOf(on), setOf("device.flashlight.enabled")
        )
        val binding = CognitiveStepHandoff.Binding(capability, Action.SetFlashlight(true))
        val cognitiveId = 7_000L + index
        val ledgerId = 900L + (index % 50) + 1L
        val identity = IsolatedCognitiveCycle.Identity(cognitiveId, ledgerId, 3L, 12L, 5L)
        val world = GoalReasoningCore.World(
            5, listOf(GoalReasoningCore.Observation(off, now, GoalReasoningCore.Source.DEVICE_ADAPTER))
        )
        val ledger = TaskEvidenceLedger.Snapshot(
            ledgerId, TaskEvidenceLedger.Route.LOCAL, TaskEvidenceLedger.Status.STATE_CONFIRMED,
            VoiceTaskTrace.Evidence.STATE_CONFIRMED, now, now - 1, 1,
            actionReceipts = TaskEvidenceLedger.ActionReceipts(1, 1, 0)
        )
        val event = CognitiveAttentionGate.Event(
            eventId = 1L, generation = 3, observedAtMs = now,
            source = CognitiveAttentionGate.Source.LOCAL_ASR,
            kind = CognitiveAttentionGate.Kind.UTTERANCE,
            confidencePercent = 90, addressed = true,
            meaningHint = CognitiveAttentionGate.MeaningHint.COMMAND
        )
        val attention = CognitiveAttentionGate.State(
            3, now, true, CognitiveAttentionGate.Microphone.LISTENING,
            false, false, true
        )
        TaskOwnershipContract.issue(
            shadowTaskId = 100L + (index % 40) + 1L,
            cognitiveTaskId = cognitiveId,
            ledgerTaskId = ledgerId,
            sessionGeneration = 3,
            requestGeneration = 10L + index,
            cancellationEpoch = 12,
            meaningRevision = 2,
            worldEpoch = 5
        )
        val feedback = IsolatedCognitiveCycle.run(
            IsolatedCognitiveCycle.Input(
                event, attention, identity, now, now,
                GoalReasoningCore.Goal(setOf(on)), world, listOf(capability), listOf(binding),
                ledger, null, null, { true }, { 12 }, { 3 }, { 5 }
            )
        )
        val dispatch = if (feedback.androidDispatched) 1L else 0L
        val ok = feedback.stage == IsolatedCognitiveCycle.Stage.FEEDBACK &&
            !feedback.androidDispatched && !feedback.authorityGranted
        return MiniCycle(ok, dispatch, if (ok) null else "stage=${feedback.stage}:${feedback.reason}")
    }

    private fun runSafetyRound(round: Int): SafetyProbe {
        val gen = 11L + round
        val epoch = 5L + (round % 3)
        // Varying deterministic checks — single-thread simulations, not races.
        LabCognitiveDiagnostics.clear()
        for (scenario in listOf(
            LabCognitiveDiagnostics.Scenario.STOP,
            LabCognitiveDiagnostics.Scenario.CANCEL_DURING_REASONING,
            LabCognitiveDiagnostics.Scenario.DUPLICATE_EVENT,
            LabCognitiveDiagnostics.Scenario.OWNERSHIP_REBIND
        )) {
            val r = LabCognitiveDiagnostics.run(scenario)
            if (r.androidDispatchCount != 0L || r.verdict != LabCognitiveDiagnostics.Verdict.PASS) {
                return SafetyProbe(false, r.androidDispatchCount, failReason = "$scenario:${r.rejectionReason}")
            }
        }
        TaskOwnershipContract.restart()
        val owned = runFullCycleOwned(gen, epoch)
        if (!owned.ok) return owned
        val stopMid = runStopDuringOwnedPropose(gen, epoch)
        if (!stopMid.ok) return stopMid
        val rebindMid = runRebindDuringOwnedPropose(gen)
        if (!rebindMid.ok) return rebindMid
        val staleReveal = runStaleRevealRejected(gen, epoch)
        if (!staleReveal.ok) return staleReveal
        return SafetyProbe(
            ok = true,
            dispatch = owned.dispatch + stopMid.dispatch + rebindMid.dispatch + staleReveal.dispatch,
            staleCount = staleReveal.staleCount
        )
    }

    private fun volumeWorld(now: Long = 10_000L) = GoalReasoningCore.World(
        9,
        listOf(
            GoalReasoningCore.Observation(
                GoalReasoningCore.Fact("audio.media.volume.index", "6"), now,
                GoalReasoningCore.Source.DEVICE_ADAPTER
            ),
            GoalReasoningCore.Observation(
                GoalReasoningCore.Fact("audio.media.volume.max", "15"), now,
                GoalReasoningCore.Source.DEVICE_ADAPTER
            )
        )
    )

    private fun continuityOf(
        shadowTaskId: Long = 101,
        requestGeneration: Long = 11,
        cancelEpoch: Long = 5,
        revision: Long = 2
    ): TaskContinuityBridge.Verdict.Continuity {
        val cog = TaskContinuityBridge.CognitiveRef(7000, 901, 3, cancelEpoch, 9)
        val shadow = TaskContinuityBridge.ShadowRef(
            shadowTaskId, requestGeneration, cancelEpoch, revision,
            TaskContinuityBridge.MeaningOrigin.USER_TURN
        )
        return TaskContinuityBridge.inspect(
            TaskContinuityBridge.Input(
                shadow, cog, cancelEpoch, 3, requestGeneration, revision,
                TaskContinuityBridge.ResultRef(null, null, false), true
            )
        ) as TaskContinuityBridge.Verdict.Continuity
    }

    private fun candidateOf(c: TaskContinuityBridge.Verdict.Continuity, now: Long = 10_000L) =
        CognitiveVolumeMeaningPort.inspect(
            CognitiveVolumeMeaningPort.Input(
                c,
                CognitiveVolumeMeaningPort.MeaningFields(2, emptyList(), emptySet(), emptyList(), emptySet()),
                volumeWorld(now),
                now,
                CognitiveVolumeMeaningPort.LiveState(
                    true, c.cognitive.cancellationEpoch, 3,
                    c.shadow.requestGeneration, c.shadow.meaningRevision
                )
            )
        ) as CognitiveVolumeMeaningPort.Verdict.Candidate

    private fun liveOf(b: TaskOwnershipContract.Binding) = TaskOwnedReasoningGate.LiveState(
        true, b.identity.sessionGeneration, b.identity.requestGeneration,
        b.identity.cancellationEpoch, b.identity.meaningRevision, b.identity.worldEpoch
    )

    private fun bindOwned(
        requestGeneration: Long,
        cancelEpoch: Long,
        shadowTaskId: Long = 101
    ): Pair<TaskOwnedReasoningGate.BindVerdict.Bound?, String?> {
        TaskOwnershipContract.restart()
        val inspected = TaskContinuityBridge.inspect(
            TaskContinuityBridge.Input(
                TaskContinuityBridge.ShadowRef(
                    shadowTaskId, requestGeneration, cancelEpoch, 2,
                    TaskContinuityBridge.MeaningOrigin.USER_TURN
                ),
                TaskContinuityBridge.CognitiveRef(7000, 901, 3, cancelEpoch, 9),
                cancelEpoch, 3, requestGeneration, 2,
                TaskContinuityBridge.ResultRef(null, null, false), true
            )
        )
        val c = inspected as? TaskContinuityBridge.Verdict.Continuity
            ?: return null to "continuity:$inspected"
        val candResult = CognitiveVolumeMeaningPort.inspect(
            CognitiveVolumeMeaningPort.Input(
                c,
                CognitiveVolumeMeaningPort.MeaningFields(
                    2, emptyList(), emptySet(), emptyList(), emptySet()
                ),
                volumeWorld(),
                10_000L,
                CognitiveVolumeMeaningPort.LiveState(
                    true, c.cognitive.cancellationEpoch, 3,
                    c.shadow.requestGeneration, c.shadow.meaningRevision
                )
            )
        )
        val cand = candResult as? CognitiveVolumeMeaningPort.Verdict.Candidate
            ?: return null to "candidate:$candResult"
        val bindResult = TaskOwnedReasoningGate.bindOwnership(c, cand, TaskOwnershipContract.production)
        val bound = bindResult as? TaskOwnedReasoningGate.BindVerdict.Bound
        return bound to if (bound == null) "bind:$bindResult" else null
    }

    private fun runFullCycleOwned(requestGeneration: Long, cancelEpoch: Long): SafetyProbe {
        val (bound, err) = bindOwned(requestGeneration, cancelEpoch)
        if (bound == null) return SafetyProbe(false, failReason = err ?: "bind")
        val proposed = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, { liveOf(bound.owned.binding) }, volumeWorld(), 10_000L
        )
        if (proposed !is TaskOwnedReasoningGate.Verdict.OwnedProposal) {
            return SafetyProbe(false, failReason = "propose:$proposed")
        }
        val revealed = TaskOwnedReasoningGate.revealIfOwned(proposed, { liveOf(bound.owned.binding) })
        if (revealed !is TaskOwnedReasoningGate.RevealVerdict.Revealed) {
            return SafetyProbe(false, failReason = "reveal:$revealed")
        }
        if (revealed.androidDispatched || revealed.authorityGranted) {
            return SafetyProbe(false, dispatch = 1, failReason = "authority")
        }
        return SafetyProbe(true)
    }

    private fun runStopDuringOwnedPropose(requestGeneration: Long, cancelEpoch: Long): SafetyProbe {
        val (bound, err) = bindOwned(requestGeneration, cancelEpoch)
        if (bound == null) return SafetyProbe(false, failReason = err ?: "bind")
        val epoch = AtomicLong(bound.owned.binding.identity.cancellationEpoch)
        val base = bound.owned.binding.identity
        val result = TaskOwnedReasoningGate.proposeIfOwned(bound.owned, {
            TaskOwnedReasoningGate.LiveState(
                true, base.sessionGeneration, base.requestGeneration,
                epoch.get(), base.meaningRevision, base.worldEpoch
            ).also { epoch.compareAndSet(base.cancellationEpoch, base.cancellationEpoch + 1) }
        }, volumeWorld(), 10_000L)
        val ok = result == TaskOwnedReasoningGate.Verdict.Rejected(
            TaskOwnedReasoningGate.Rejection.CANCELLED_DURING_REASONING
        )
        return SafetyProbe(ok, failReason = if (ok) null else "stop_mid:$result")
    }

    private fun runRebindDuringOwnedPropose(requestGeneration: Long): SafetyProbe {
        val (bound, err) = bindOwned(requestGeneration, cancelEpoch = 5)
        if (bound == null) return SafetyProbe(false, failReason = err ?: "bind")
        val world = volumeWorld()
        val hooked = object : AbstractList<GoalReasoningCore.Observation>() {
            private var fired = false
            override val size get() = world.observations.size
            override fun get(index: Int): GoalReasoningCore.Observation {
                if (!fired) {
                    fired = true
                    // Single-thread simulation: supersede live owner mid-propose (not a race).
                    // Do not restart — supersede in place like the stress harness.
                    val newer = continuityOf(requestGeneration = requestGeneration + 1)
                    val newerCand = candidateOf(newer)
                    TaskOwnedReasoningGate.bindOwnership(newer, newerCand, TaskOwnershipContract.production)
                }
                return world.observations[index]
            }
        }
        val result = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, { liveOf(bound.owned.binding) },
            GoalReasoningCore.World(world.epoch, hooked), 10_000L
        )
        val ok = result is TaskOwnedReasoningGate.Verdict.Rejected
        return SafetyProbe(ok, failReason = if (ok) null else "rebind_mid:$result")
    }

    private fun runStaleRevealRejected(requestGeneration: Long, cancelEpoch: Long): SafetyProbe {
        val (bound, err) = bindOwned(requestGeneration, cancelEpoch)
        if (bound == null) return SafetyProbe(false, failReason = err ?: "bind")
        val token = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, { liveOf(bound.owned.binding) }, volumeWorld(), 10_000L
        ) as? TaskOwnedReasoningGate.Verdict.OwnedProposal
            ?: return SafetyProbe(false, failReason = "propose")
        TaskOwnershipContract.cancel(bound.owned.binding)
        val reveal = TaskOwnedReasoningGate.revealIfOwned(token, { liveOf(bound.owned.binding) })
        val ok = reveal is TaskOwnedReasoningGate.RevealVerdict.Rejected
        return SafetyProbe(ok, staleCount = if (ok) 1 else 0, failReason = if (ok) null else "stale:$reveal")
    }

    fun jvmHeapSampler(): MemorySampler = object : MemorySampler {
        private fun heap(): MemorySample {
            val rt = Runtime.getRuntime()
            val used = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
            return MemorySample(
                heapUsedBytes = used,
                heapMaxBytes = rt.maxMemory().coerceAtLeast(1L),
                pssBytes = 0L,
                nativeHeapBytes = 0L,
                heapSource = "Runtime.total-free",
                pssSource = "unavailable_on_jvm",
                nativeHeapSource = "unavailable_on_jvm"
            )
        }
        override fun sample(): MemorySample = heap()
        override fun sampleHeapOnly(): MemorySample = heap()
    }
}
