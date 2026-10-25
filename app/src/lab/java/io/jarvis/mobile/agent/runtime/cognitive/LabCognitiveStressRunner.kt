package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Lab/diagnostics-only automatic stress runner. Pure Kotlin core: injectable
 * memory sampler, cooperative stop, single-flight guard, bounded timing
 * reservoir. Never reaches ActionEngine / network / permissions.
 */
object LabCognitiveStressRunner {
    const val STABILITY_CYCLES = 100
    const val PERFORMANCE_CYCLES = 500
    const val LONG_LOAD_CYCLES = 2000
    const val LEAK_DISTINCT_IDS = 256
    const val TIMING_RESERVOIR = 256
    const val DEFAULT_OVERALL_LIMIT_MS = 180_000L
    const val DEFAULT_HEAP_GROWTH_ABORT_BYTES = 24L * 1024L * 1024L
    const val DEFAULT_PSS_GROWTH_ABORT_BYTES = 40L * 1024L * 1024L
    const val DEFAULT_HEAP_GROWTH_ABORT_PERCENT = 35
    const val DEFAULT_P95_ABORT_US = 500_000L

    enum class StageKind {
        STABILITY_100,
        PERFORMANCE_500,
        LONG_LOAD_2000,
        LEAK_DISTINCT_IDS,
        SAFETY_CHECKS
    }

    enum class Verdict { PASS, FAIL, SKIPPED, ABORTED }

    data class MemorySample(val heapUsedBytes: Long, val heapMaxBytes: Long, val pssBytes: Long)

    data class TimingStats(
        val samples: Int,
        val p50Us: Long,
        val p95Us: Long,
        val maxUs: Long,
        val coldFirstUs: Long,
        val warmMedianUs: Long
    )

    data class StageResult(
        val kind: StageKind,
        val verdict: Verdict,
        val completedCycles: Int,
        val plannedCycles: Int,
        val timing: TimingStats?,
        val heapDeltaBytes: Long,
        val pssDeltaBytes: Long,
        val staleRejections: Int,
        val androidDispatchCount: Long,
        val notes: String,
        val abortReason: String? = null
    )

    data class Progress(
        val stage: StageKind?,
        val completedInStage: Int,
        val plannedInStage: Int,
        val message: String
    )

    data class Config(
        val overallLimitMs: Long = DEFAULT_OVERALL_LIMIT_MS,
        val heapGrowthAbortBytes: Long = DEFAULT_HEAP_GROWTH_ABORT_BYTES,
        val pssGrowthAbortBytes: Long = DEFAULT_PSS_GROWTH_ABORT_BYTES,
        val heapGrowthAbortPercent: Int = DEFAULT_HEAP_GROWTH_ABORT_PERCENT,
        val p95AbortUs: Long = DEFAULT_P95_ABORT_US,
        /** Test hook: shrink long-load / leak counts without changing production defaults. */
        val stabilityCycles: Int = STABILITY_CYCLES,
        val performanceCycles: Int = PERFORMANCE_CYCLES,
        val longLoadCycles: Int = LONG_LOAD_CYCLES,
        val leakDistinctIds: Int = LEAK_DISTINCT_IDS
    )

    data class Report(
        val verdict: Verdict,
        val stages: List<StageResult>,
        val totalCycles: Int,
        val staleRejections: Int,
        val androidDispatchCount: Long,
        val startMemory: MemorySample,
        val endMemory: MemorySample,
        val abortReason: String?,
        val wallMs: Long,
        val noteIdenticalRunsNotLeakTest: String =
            "NOTE: 2000 identical FULL_CYCLE runs are NOT a leak test; LEAK_DISTINCT_IDS is."
    )

    fun interface MemorySampler {
        fun sample(): MemorySample
    }

    fun interface ProgressListener {
        fun onProgress(progress: Progress)
    }

    private val stopRequested = AtomicBoolean(false)
    private val lastReport = AtomicReference<Report?>(null)

    fun isRunningExclusive(): Boolean =
        LabCognitiveDiagnosticRunLock.holderIs(LabCognitiveDiagnosticRunLock.Owner.STRESS)

    fun isRunning(): Boolean = LabCognitiveDiagnosticRunLock.isBusy()
    fun lastReport(): Report? = lastReport.get()
    /** Sets only this runner's stop flag (no cross-runner recursion). */
    fun requestStopSignalOnly() {
        stopRequested.set(true)
    }

    fun requestStop() {
        stopRequested.set(true)
        LabCognitiveMemoryV3Runner.requestStopSignalOnly()
    }

    fun clearLastReport() {
        lastReport.set(null)
    }

    /**
     * Single-flight entry via [LabCognitiveDiagnosticRunLock].
     * Returns null if Stress or Memory V3 already holds the lock.
     */
    fun tryStart(
        config: Config = Config(),
        memory: MemorySampler = defaultHeapSampler(),
        listener: ProgressListener? = null
    ): Report? {
        if (!LabCognitiveDiagnosticRunLock.tryAcquire(LabCognitiveDiagnosticRunLock.Owner.STRESS)) {
            return null
        }
        stopRequested.set(false)
        return try {
            val report = runInternal(config, memory, listener)
            lastReport.set(report)
            report
        } finally {
            stopRequested.set(false)
            LabCognitiveDiagnosticRunLock.release(LabCognitiveDiagnosticRunLock.Owner.STRESS)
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
        if (samplesUs.isEmpty()) {
            return TimingStats(0, 0, 0, 0, 0, 0)
        }
        val sorted = samplesUs.copyOf().also { it.sort() }
        val cold = samplesUs[0]
        val warm = if (samplesUs.size > 1) {
            val rest = samplesUs.copyOfRange(1, samplesUs.size).also { it.sort() }
            percentileUs(rest, 50)
        } else {
            cold
        }
        return TimingStats(
            samples = samplesUs.size,
            p50Us = percentileUs(sorted, 50),
            p95Us = percentileUs(sorted, 95),
            maxUs = sorted.last(),
            coldFirstUs = cold,
            warmMedianUs = warm
        )
    }

    private fun runInternal(
        config: Config,
        memory: MemorySampler,
        listener: ProgressListener?
    ): Report {
        val wallStart = System.nanoTime()
        val startMem = memory.sample()
        val stages = ArrayList<StageResult>(5)
        var totalCycles = 0
        var staleTotal = 0
        var dispatch = 0L
        var abort: String? = null
        var overall = Verdict.PASS

        fun timedOut(): Boolean {
            val elapsedMs = (System.nanoTime() - wallStart) / 1_000_000L
            return elapsedMs > config.overallLimitMs
        }

        fun checkMemory(baseline: MemorySample): String? {
            val now = memory.sample()
            val heapDelta = now.heapUsedBytes - baseline.heapUsedBytes
            val pssDelta = now.pssBytes - baseline.pssBytes
            if (heapDelta > config.heapGrowthAbortBytes) {
                return "HEAP_GROWTH_${heapDelta}_GT_${config.heapGrowthAbortBytes}"
            }
            if (pssDelta > config.pssGrowthAbortBytes) {
                return "PSS_GROWTH_${pssDelta}_GT_${config.pssGrowthAbortBytes}"
            }
            if (baseline.heapMaxBytes > 0L) {
                val pct = (heapDelta * 100L) / baseline.heapMaxBytes
                if (pct > config.heapGrowthAbortPercent) {
                    return "HEAP_GROWTH_PCT_${pct}_GT_${config.heapGrowthAbortPercent}"
                }
            }
            return null
        }

        fun runCycleBatch(kind: StageKind, planned: Int, resetEach: Boolean): StageResult {
            listener?.onProgress(Progress(kind, 0, planned, "start $kind"))
            val stageStartMem = memory.sample()
            val reservoir = LongArray(TIMING_RESERVOIR)
            var reservoirCount = 0
            var completed = 0
            var stageStale = 0
            var stageDispatch = 0L
            var notes = ""
            var verdict = Verdict.PASS
            var stageAbort: String? = null

            for (i in 0 until planned) {
                if (stopRequested.get()) {
                    verdict = Verdict.ABORTED
                    stageAbort = "STOP_REQUESTED"
                    notes = "cooperative stop"
                    break
                }
                if (timedOut()) {
                    verdict = Verdict.ABORTED
                    stageAbort = "OVERALL_TIME_LIMIT"
                    notes = "overall limit ${config.overallLimitMs}ms"
                    break
                }
                checkMemory(startMem)?.let {
                    verdict = Verdict.ABORTED
                    stageAbort = it
                    notes = "memory abort"
                    return@runCycleBatch StageResult(
                        kind, verdict, completed, planned,
                        if (reservoirCount > 0) timingStatsFrom(reservoir.copyOf(reservoirCount)) else null,
                        memory.sample().heapUsedBytes - stageStartMem.heapUsedBytes,
                        memory.sample().pssBytes - stageStartMem.pssBytes,
                        stageStale, stageDispatch, notes, stageAbort
                    )
                }

                val t0 = System.nanoTime()
                val mini: MiniCycle = if (resetEach) {
                    val r = LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.FULL_CYCLE)
                    MiniCycle(
                        ok = r.verdict == LabCognitiveDiagnostics.Verdict.PASS,
                        dispatch = r.androidDispatchCount,
                        failReason = r.rejectionReason
                    )
                } else {
                    runDistinctIdCycle(i.toLong() + 1L)
                }
                val durUs = (System.nanoTime() - t0) / 1_000L
                if (reservoirCount < TIMING_RESERVOIR) {
                    reservoir[reservoirCount++] = durUs
                } else {
                    // Fixed reservoir: overwrite round-robin slot (bounded).
                    reservoir[i % TIMING_RESERVOIR] = durUs
                }
                completed++
                totalCycles++
                stageDispatch += mini.dispatch
                dispatch += mini.dispatch
                if (mini.dispatch != 0L) {
                    verdict = Verdict.FAIL
                    notes = "androidDispatchCount!=0"
                    break
                }
                if (!mini.ok) {
                    verdict = Verdict.FAIL
                    notes = mini.failReason ?: "cycle_failed"
                    break
                }
                if (i % 25 == 0 || i + 1 == planned) {
                    listener?.onProgress(Progress(kind, completed, planned, "$kind $completed/$planned"))
                }
            }

            val timing = if (reservoirCount > 0) timingStatsFrom(reservoir.copyOf(reservoirCount)) else null
            if (verdict == Verdict.PASS && timing != null && timing.p95Us > config.p95AbortUs) {
                verdict = Verdict.ABORTED
                stageAbort = "P95_${timing.p95Us}_GT_${config.p95AbortUs}"
                notes = "p95 overload"
            }
            val endMem = memory.sample()
            return StageResult(
                kind = kind,
                verdict = verdict,
                completedCycles = completed,
                plannedCycles = planned,
                timing = timing,
                heapDeltaBytes = endMem.heapUsedBytes - stageStartMem.heapUsedBytes,
                pssDeltaBytes = endMem.pssBytes - stageStartMem.pssBytes,
                staleRejections = stageStale,
                androidDispatchCount = stageDispatch,
                notes = notes.ifEmpty { "ok" },
                abortReason = stageAbort
            )
        }

        // Stage 1–3: identical FULL_CYCLE batches (stability / performance / long load).
        val s1 = runCycleBatch(StageKind.STABILITY_100, config.stabilityCycles, resetEach = true)
        stages += s1
        if (s1.verdict != Verdict.PASS) {
            overall = s1.verdict
            abort = s1.abortReason
        } else {
            val s2 = runCycleBatch(StageKind.PERFORMANCE_500, config.performanceCycles, resetEach = true)
            stages += s2
            if (s2.verdict != Verdict.PASS) {
                overall = s2.verdict
                abort = s2.abortReason
            } else {
                val s3 = runCycleBatch(StageKind.LONG_LOAD_2000, config.longLoadCycles, resetEach = true)
                stages += s3
                if (s3.verdict != Verdict.PASS) {
                    overall = s3.verdict
                    abort = s3.abortReason
                }
            }
        }
        if (stages.none { it.kind == StageKind.PERFORMANCE_500 }) {
            stages += StageResult(
                StageKind.PERFORMANCE_500, Verdict.SKIPPED, 0, config.performanceCycles,
                null, 0, 0, 0, 0, "skipped: prior stage not PASS", null
            )
        }
        if (stages.none { it.kind == StageKind.LONG_LOAD_2000 }) {
            stages += StageResult(
                StageKind.LONG_LOAD_2000, Verdict.SKIPPED, 0, config.longLoadCycles,
                null, 0, 0, 0, 0, "skipped: prior stage not PASS (identical runs are not the leak test)", null
            )
        }

        // Stage 4: leak — distinct ids, no reset between cycles.
        if (overall == Verdict.PASS && !stopRequested.get() && !timedOut()) {
            IsolatedCognitiveCycle.restart()
            TaskOwnershipContract.restart()
            listener?.onProgress(
                Progress(
                    StageKind.LEAK_DISTINCT_IDS, 0, config.leakDistinctIds,
                    "leak: distinct taskIds without reset"
                )
            )
            val leakStart = memory.sample()
            val reservoir = LongArray(TIMING_RESERVOIR)
            var reservoirCount = 0
            var completed = 0
            var leakDispatch = 0L
            var leakVerdict = Verdict.PASS
            var leakAbort: String? = null
            var leakNotes = "distinct ids; caps checked"

            for (i in 0 until config.leakDistinctIds) {
                if (stopRequested.get()) {
                    leakVerdict = Verdict.ABORTED
                    leakAbort = "STOP_REQUESTED"
                    break
                }
                if (timedOut()) {
                    leakVerdict = Verdict.ABORTED
                    leakAbort = "OVERALL_TIME_LIMIT"
                    break
                }
                checkMemory(startMem)?.let {
                    leakVerdict = Verdict.ABORTED
                    leakAbort = it
                    break
                }
                val t0 = System.nanoTime()
                val cycle = runDistinctIdCycle(10_000L + i)
                val durUs = (System.nanoTime() - t0) / 1_000L
                if (reservoirCount < TIMING_RESERVOIR) reservoir[reservoirCount++] = durUs
                else reservoir[i % TIMING_RESERVOIR] = durUs
                completed++
                totalCycles++
                leakDispatch += cycle.dispatch
                dispatch += cycle.dispatch
                if (cycle.dispatch != 0L || !cycle.ok) {
                    leakVerdict = Verdict.FAIL
                    leakNotes = cycle.failReason ?: "leak_cycle_fail"
                    break
                }
                if (IsolatedCognitiveCycle.seenScopeCount() > IsolatedCognitiveCycle.MAX_SEEN_SCOPES) {
                    leakVerdict = Verdict.FAIL
                    leakNotes = "seenScopeCount>${IsolatedCognitiveCycle.MAX_SEEN_SCOPES}"
                    break
                }
                if (IsolatedCognitiveCycle.stored().size > IsolatedCognitiveCycle.MAX_STORED_RESULTS) {
                    leakVerdict = Verdict.FAIL
                    leakNotes = "stored>${IsolatedCognitiveCycle.MAX_STORED_RESULTS}"
                    break
                }
                if (LabCognitiveDiagnostics.stats().historySize > LabCognitiveDiagnostics.MAX_HISTORY) {
                    leakVerdict = Verdict.FAIL
                    leakNotes = "diagnostics history over cap"
                    break
                }
            }
            if (leakVerdict == Verdict.PASS) {
                leakNotes =
                    "scopes=${IsolatedCognitiveCycle.seenScopeCount()}/${IsolatedCognitiveCycle.MAX_SEEN_SCOPES}; " +
                        "stored=${IsolatedCognitiveCycle.stored().size}/${IsolatedCognitiveCycle.MAX_STORED_RESULTS}"
            }
            val leakEnd = memory.sample()
            val leakStage = StageResult(
                kind = StageKind.LEAK_DISTINCT_IDS,
                verdict = leakVerdict,
                completedCycles = completed,
                plannedCycles = config.leakDistinctIds,
                timing = if (reservoirCount > 0) timingStatsFrom(reservoir.copyOf(reservoirCount)) else null,
                heapDeltaBytes = leakEnd.heapUsedBytes - leakStart.heapUsedBytes,
                pssDeltaBytes = leakEnd.pssBytes - leakStart.pssBytes,
                staleRejections = 0,
                androidDispatchCount = leakDispatch,
                notes = leakNotes,
                abortReason = leakAbort
            )
            stages += leakStage
            if (leakVerdict != Verdict.PASS) {
                overall = leakVerdict
                abort = leakAbort ?: leakNotes
            }
        } else if (stages.none { it.kind == StageKind.LEAK_DISTINCT_IDS }) {
            stages += StageResult(
                StageKind.LEAK_DISTINCT_IDS, Verdict.SKIPPED, 0, config.leakDistinctIds,
                null, 0, 0, 0, 0, "skipped: prior stage not PASS", null
            )
        }

        // Stage 5: safety — STOP/cancel/rebind/duplicate/stale/owned.
        if (overall == Verdict.PASS && !stopRequested.get() && !timedOut()) {
            listener?.onProgress(Progress(StageKind.SAFETY_CHECKS, 0, 1, "safety checks"))
            val safety = runSafetyChecks()
            staleTotal += safety.staleRejections
            dispatch += safety.androidDispatchCount
            stages += safety
            if (safety.verdict != Verdict.PASS) {
                overall = safety.verdict
                abort = safety.abortReason ?: safety.notes
            }
        } else if (stages.none { it.kind == StageKind.SAFETY_CHECKS }) {
            stages += StageResult(
                StageKind.SAFETY_CHECKS, Verdict.SKIPPED, 0, 1,
                null, 0, 0, 0, 0, "skipped: prior stage not PASS", null
            )
        }

        if (dispatch != 0L) {
            overall = Verdict.FAIL
            abort = abort ?: "DISPATCH_NONZERO"
        }
        val endMem = memory.sample()
        val wallMs = (System.nanoTime() - wallStart) / 1_000_000L
        return Report(
            verdict = overall,
            stages = stages.toList(),
            totalCycles = totalCycles,
            staleRejections = staleTotal,
            androidDispatchCount = dispatch,
            startMemory = startMem,
            endMemory = endMem,
            abortReason = abort,
            wallMs = wallMs
        )
    }

    private data class MiniCycle(val ok: Boolean, val dispatch: Long, val failReason: String?)

    /** Distinct cognitive/shadow/request ids; does NOT restart cycle/ownership. */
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
        val shadowGen = 10L + index
        val identity = IsolatedCognitiveCycle.Identity(
            cognitiveId, ledgerId, 3L, 12L, 5L
        )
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
            hasActiveTurn = false, awaitingClarification = false, deliberationBudgetAvailable = true
        )
        // Issue ownership with unique requestGeneration to exercise ownership map.
        TaskOwnershipContract.issue(
            shadowTaskId = 100L + (index % 40) + 1L,
            cognitiveTaskId = cognitiveId,
            ledgerTaskId = ledgerId,
            sessionGeneration = 3,
            requestGeneration = shadowGen,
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

    private fun runSafetyChecks(): StageResult {
        var stale = 0
        var dispatch = 0L
        val notes = StringBuilder()

        fun fail(msg: String): StageResult {
            return StageResult(
                StageKind.SAFETY_CHECKS, Verdict.FAIL, 0, 1, null,
                0, 0, stale, dispatch, msg, null
            )
        }

        // Regular diagnostic scenarios including STOP/cancel/duplicate.
        LabCognitiveDiagnostics.clear()
        for (scenario in listOf(
            LabCognitiveDiagnostics.Scenario.STOP,
            LabCognitiveDiagnostics.Scenario.CANCEL_DURING_REASONING,
            LabCognitiveDiagnostics.Scenario.OWNERSHIP_REBIND,
            LabCognitiveDiagnostics.Scenario.DUPLICATE_EVENT
        )) {
            val r = LabCognitiveDiagnostics.run(scenario)
            dispatch += r.androidDispatchCount
            if (r.verdict != LabCognitiveDiagnostics.Verdict.PASS || r.androidDispatchCount != 0L) {
                return fail("scenario_fail:$scenario:${r.rejectionReason}")
            }
        }
        notes.append("diag_ok;")

        // FULL_CYCLE_OWNED: bind → propose → reveal (volume path).
        TaskOwnershipContract.restart()
        val owned = runFullCycleOwned()
        if (!owned.ok) return fail("FULL_CYCLE_OWNED:${owned.failReason}")
        dispatch += owned.dispatch
        notes.append("owned_ok;")

        // STOP during reasoning (deterministic live sampler flip).
        val stopMid = runStopDuringOwnedPropose()
        if (!stopMid.ok) return fail("STOP_DURING:${stopMid.failReason}")
        notes.append("stop_mid_ok;")

        // Rebind during propose.
        val rebindMid = runRebindDuringOwnedPropose()
        if (!rebindMid.ok) return fail("REBIND_DURING:${rebindMid.failReason}")
        notes.append("rebind_mid_ok;")

        // Stale revealIfOwned after cancel / supersede.
        val staleReveal = runStaleRevealRejected()
        stale += staleReveal.staleCount
        if (!staleReveal.ok) return fail("STALE_REVEAL:${staleReveal.failReason}")
        notes.append("stale_reject=$stale;")

        if (dispatch != 0L) return fail("DISPATCH_NONZERO")
        return StageResult(
            kind = StageKind.SAFETY_CHECKS,
            verdict = Verdict.PASS,
            completedCycles = 1,
            plannedCycles = 1,
            timing = null,
            heapDeltaBytes = 0,
            pssDeltaBytes = 0,
            staleRejections = stale,
            androidDispatchCount = dispatch,
            notes = notes.toString(),
            abortReason = null
        )
    }

    private data class OwnedProbe(val ok: Boolean, val dispatch: Long = 0, val failReason: String? = null, val staleCount: Int = 0)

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

    private fun candidateOf(
        continuity: TaskContinuityBridge.Verdict.Continuity,
        now: Long = 10_000L
    ): CognitiveVolumeMeaningPort.Verdict.Candidate {
        val fields = CognitiveVolumeMeaningPort.MeaningFields(
            2, emptyList(), emptySet(), emptyList(), emptySet()
        )
        val live = CognitiveVolumeMeaningPort.LiveState(
            true, continuity.cognitive.cancellationEpoch, 3,
            continuity.shadow.requestGeneration, continuity.shadow.meaningRevision
        )
        return CognitiveVolumeMeaningPort.inspect(
            CognitiveVolumeMeaningPort.Input(continuity, fields, volumeWorld(now), now, live)
        ) as CognitiveVolumeMeaningPort.Verdict.Candidate
    }

    private fun liveOf(binding: TaskOwnershipContract.Binding) = TaskOwnedReasoningGate.LiveState(
        active = true,
        sessionGeneration = binding.identity.sessionGeneration,
        requestGeneration = binding.identity.requestGeneration,
        cancellationEpoch = binding.identity.cancellationEpoch,
        meaningRevision = binding.identity.meaningRevision,
        worldEpoch = binding.identity.worldEpoch
    )

    private fun runFullCycleOwned(): OwnedProbe {
        TaskOwnershipContract.restart()
        val c = continuityOf()
        val cand = candidateOf(c)
        val bound = TaskOwnedReasoningGate.bindOwnership(c, cand, TaskOwnershipContract.production) as? TaskOwnedReasoningGate.BindVerdict.Bound
            ?: return OwnedProbe(false, failReason = "bind_failed")
        val proposed = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, { liveOf(bound.owned.binding) }, volumeWorld(), 10_000L
        )
        if (proposed !is TaskOwnedReasoningGate.Verdict.OwnedProposal) {
            return OwnedProbe(false, failReason = "propose_failed:$proposed")
        }
        val revealed = TaskOwnedReasoningGate.revealIfOwned(proposed, { liveOf(bound.owned.binding) })
        if (revealed !is TaskOwnedReasoningGate.RevealVerdict.Revealed) {
            return OwnedProbe(false, failReason = "reveal_failed:$revealed")
        }
        if (revealed.androidDispatched || revealed.authorityGranted) {
            return OwnedProbe(false, dispatch = 1, failReason = "authority_or_dispatch")
        }
        return OwnedProbe(true)
    }

    private fun runStopDuringOwnedPropose(): OwnedProbe {
        TaskOwnershipContract.restart()
        val c = continuityOf()
        val cand = candidateOf(c)
        val bound = TaskOwnedReasoningGate.bindOwnership(c, cand, TaskOwnershipContract.production) as? TaskOwnedReasoningGate.BindVerdict.Bound
            ?: return OwnedProbe(false, failReason = "bind")
        val epoch = java.util.concurrent.atomic.AtomicLong(bound.owned.binding.identity.cancellationEpoch)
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
        return OwnedProbe(ok, failReason = if (ok) null else "got=$result")
    }

    private fun runRebindDuringOwnedPropose(): OwnedProbe {
        TaskOwnershipContract.restart()
        val c = continuityOf()
        val cand = candidateOf(c)
        val bound = TaskOwnedReasoningGate.bindOwnership(c, cand, TaskOwnershipContract.production) as? TaskOwnedReasoningGate.BindVerdict.Bound
            ?: return OwnedProbe(false, failReason = "bind")
        val world = volumeWorld()
        // Hook via observation list that rebinds on first access during propose.
        val hooked = object : AbstractList<GoalReasoningCore.Observation>() {
            private var fired = false
            override val size get() = world.observations.size
            override fun get(index: Int): GoalReasoningCore.Observation {
                if (!fired) {
                    fired = true
                    TaskOwnedReasoningGate.bindOwnership(
                        continuityOf(requestGeneration = 12),
                        candidateOf(continuityOf(requestGeneration = 12)),
                        TaskOwnershipContract.production
                    )
                }
                return world.observations[index]
            }
        }
        val hookedWorld = GoalReasoningCore.World(world.epoch, hooked)
        val result = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, { liveOf(bound.owned.binding) }, hookedWorld, 10_000L
        )
        val ok = result is TaskOwnedReasoningGate.Verdict.Rejected
        return OwnedProbe(ok, failReason = if (ok) null else "got=$result")
    }

    private fun runStaleRevealRejected(): OwnedProbe {
        TaskOwnershipContract.restart()
        val c = continuityOf()
        val cand = candidateOf(c)
        val bound = TaskOwnedReasoningGate.bindOwnership(c, cand, TaskOwnershipContract.production) as? TaskOwnedReasoningGate.BindVerdict.Bound
            ?: return OwnedProbe(false, failReason = "bind")
        val token = TaskOwnedReasoningGate.proposeIfOwned(
            bound.owned, { liveOf(bound.owned.binding) }, volumeWorld(), 10_000L
        ) as? TaskOwnedReasoningGate.Verdict.OwnedProposal
            ?: return OwnedProbe(false, failReason = "propose")
        TaskOwnershipContract.cancel(bound.owned.binding)
        val reveal = TaskOwnedReasoningGate.revealIfOwned(token, { liveOf(bound.owned.binding) })
        val ok = reveal is TaskOwnedReasoningGate.RevealVerdict.Rejected
        return OwnedProbe(ok, staleCount = if (ok) 1 else 0, failReason = if (ok) null else "got=$reveal")
    }

    fun defaultHeapSampler(): MemorySampler = MemorySampler {
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        MemorySample(used, rt.maxMemory().coerceAtLeast(1L), used)
    }
}
