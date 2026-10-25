package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Host JVM proof that Lab cognitive diagnostics never dispatch Android actions
 * and that every typed scenario returns a closed PASS/FAIL result.
 */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, what: String) {
        check(ok) { what }
        checks++
    }

    LabCognitiveDiagnostics.clear()
    verify(LabCognitiveDiagnostics.stats().androidDispatchCount == 0L, "clear starts at dispatch 0")
    verify(LabCognitiveDiagnostics.stats().runCount == 0L, "clear resets runs")
    verify(LabCognitiveDiagnostics.stats().historySize == 0, "clear resets history")

    val results = LabCognitiveDiagnostics.runAll()
    verify(results.size == LabCognitiveDiagnostics.Scenario.entries.size, "all scenarios ran")
    for (r in results) {
        verify(r.verdict == LabCognitiveDiagnostics.Verdict.PASS, "PASS ${r.scenario}: ${r.rejectionReason}")
        verify(r.androidDispatchCount == 0L, "dispatch 0 for ${r.scenario}")
        verify(!r.authorityGranted && !r.deviceEffectVerified, "closed flags ${r.scenario}")
        verify(r.fullDurationNs >= 0L, "non-negative duration ${r.scenario}")
        verify(r.stageTimings.isNotEmpty(), "stage timings ${r.scenario}")
    }

    val stats = LabCognitiveDiagnostics.stats()
    verify(stats.androidDispatchCount == 0L, "aggregate dispatch stays 0")
    verify(stats.runCount == results.size.toLong(), "run count matches")
    verify(stats.errorCount == 0L, "no errors")
    verify(stats.historySize <= LabCognitiveDiagnostics.MAX_HISTORY, "history capped")
    verify(stats.processingTimeMs <= LabCognitiveDiagnostics.MAX_PROCESSING_MS_ACCUM, "proc time capped")
    verify(stats.memoryUsedBytes <= LabCognitiveDiagnostics.MAX_MEMORY_BYTES_REPORTED, "memory capped")

    // Boundedness: flooding history must not grow past the cap.
    repeat(LabCognitiveDiagnostics.MAX_HISTORY + 8) {
        LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.ATTENTION_IGNORE)
    }
    verify(
        LabCognitiveDiagnostics.stats().historySize == LabCognitiveDiagnostics.MAX_HISTORY,
        "history hard cap"
    )
    verify(LabCognitiveDiagnostics.stats().androidDispatchCount == 0L, "flood still dispatch 0")

    // Live experimental flags must stay OFF in this Lab diagnostic slice.
    verify(!CognitiveStepHandoff.LIVE_INTEGRATION_ENABLED, "handoff live OFF")
    verify(!TaskOwnershipContract.LIVE_INTEGRATION_ENABLED, "ownership live OFF")
    verify(!TaskOwnedReasoningGate.LIVE_INTEGRATION_ENABLED, "owned gate live OFF")
    verify(!TaskContinuityBridge.LIVE_INTEGRATION_ENABLED, "continuity live OFF")
    verify(!CognitiveVolumeMeaningPort.LIVE_INTEGRATION_ENABLED, "volume meaning live OFF")
    verify(
        CognitiveStepHandoff.runtimeEntry() == CognitiveStepHandoff.Verdict.Disabled,
        "runtime entry disabled"
    )

    LabCognitiveDiagnostics.clear()
    verify(LabCognitiveDiagnostics.stats().runCount == 0L, "clear after flood")
    verify(LabCognitiveDiagnostics.stats().androidDispatchCount == 0L, "clear keeps dispatch 0")

    println("LAB_COGNITIVE_DIAGNOSTICS_PASS checks=$checks android_dispatch=0")
}
