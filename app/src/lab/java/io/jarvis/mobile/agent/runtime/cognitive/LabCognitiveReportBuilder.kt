package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Plain-text report builder for the diagnostic screen clipboard button.
 * Pure Kotlin, bounded output, no Android dependencies (JVM-testable).
 */
object LabCognitiveReportBuilder {
    const val MAX_REPORT_CHARS = 16_000
    const val MAX_SCENARIO_LINES = 32

    data class DeviceHeader(
        val model: String,
        val androidRelease: String,
        val sdkInt: Int,
        val applicationId: String,
        val versionName: String,
        val versionCode: Int,
        val buildRef: String
    )

    /** Lightweight Э2 shadow summary — avoids coupling ReportBuilder to AgentRuntime. */
    data class ShadowSummary(
        val verdict: String,
        val durationMs: Long,
        val androidDispatchCount: Long,
        val offObserveCount: Long,
        val onSeenCount: Long,
        val probeLines: List<String>,
        val limitations: List<String>
    )

    data class Snapshot(
        val header: DeviceHeader,
        val scenarioLines: List<String>,
        val statsLine: String,
        val stress: LabCognitiveStressRunner.Report?,
        val memoryV3: LabCognitiveMemoryV3Runner.Report? = null,
        val shadow: ShadowSummary? = null
    )

    fun build(snapshot: Snapshot): String {
        val sb = StringBuilder(2_048)
        sb.appendLine("=== Jarvis Lab Cognitive Report ===")
        sb.appendLine("device=${snapshot.header.model}")
        sb.appendLine("android=${snapshot.header.androidRelease} sdk=${snapshot.header.sdkInt}")
        sb.appendLine("applicationId=${snapshot.header.applicationId}")
        sb.appendLine("versionName=${snapshot.header.versionName} versionCode=${snapshot.header.versionCode}")
        sb.appendLine("buildRef=${snapshot.header.buildRef}")
        sb.appendLine()
        sb.appendLine("--- Scenarios / stats ---")
        val lines = snapshot.scenarioLines.take(MAX_SCENARIO_LINES)
        if (lines.isEmpty()) {
            sb.appendLine("(no UI scenario list yet)")
            sb.appendLine(
                "NOTE: stats.runs may still count internal SAFETY/diagnostic scenarios " +
                    "even when this list is empty."
            )
        } else {
            for (line in lines) sb.appendLine(line.take(400))
            if (snapshot.scenarioLines.size > MAX_SCENARIO_LINES) {
                sb.appendLine("... truncated scenario lines ...")
            }
        }
        sb.appendLine(snapshot.statsLine.take(400))
        // Include recent diagnostic history when UI list is empty but stats > 0.
        val hist = LabCognitiveDiagnostics.history()
        if (lines.isEmpty() && hist.isNotEmpty()) {
            sb.appendLine("internal_diagnostic_history (bounded):")
            for (r in hist.takeLast(8)) {
                sb.appendLine("  ${r.verdict} ${r.scenario} dispatch=${r.androidDispatchCount}")
            }
        }
        sb.appendLine()

        val shadow = snapshot.shadow
        if (shadow != null) {
            sb.appendLine("--- Э2 Cognitive Shadow ---")
            sb.appendLine("verdict=${shadow.verdict} durationMs=${shadow.durationMs}")
            sb.appendLine(
                "androidDispatchCount=${shadow.androidDispatchCount} " +
                    "offObserveCount=${shadow.offObserveCount} onSeenCount=${shadow.onSeenCount}"
            )
            for (line in shadow.probeLines.take(24)) sb.appendLine("  ${line.take(240)}")
            for (lim in shadow.limitations.take(8)) sb.appendLine("  - ${lim.take(320)}")
            sb.appendLine()
        }

        val v3 = snapshot.memoryV3
        if (v3 != null) {
            appendMemoryV3(sb, v3)
        } else {
            sb.appendLine("--- Stress test (legacy) ---")
            val stress = snapshot.stress
            if (stress == null) {
                sb.appendLine("(stress test not run)")
            } else {
                sb.appendLine("verdict=${stress.verdict} wallMs=${stress.wallMs} cycles=${stress.totalCycles}")
                sb.appendLine("dispatch=${stress.androidDispatchCount} stale=${stress.staleRejections}")
                if (stress.abortReason != null) sb.appendLine("abort=${stress.abortReason}")
                sb.appendLine(stress.noteIdenticalRunsNotLeakTest)
                for (stage in stress.stages) {
                    sb.appendLine(
                        "stage=${stage.kind} verdict=${stage.verdict} " +
                            "cycles=${stage.completedCycles}/${stage.plannedCycles} " +
                            "notes=${stage.notes.take(160)}"
                    )
                }
            }
        }
        sb.appendLine("=== end ===")
        val text = sb.toString()
        return if (text.length <= MAX_REPORT_CHARS) text
        else text.substring(0, MAX_REPORT_CHARS - 32) + "\n... REPORT_TRUNCATED ...\n"
    }

    private fun appendMemoryV3(sb: StringBuilder, r: LabCognitiveMemoryV3Runner.Report) {
        sb.appendLine("--- Memory Validation V3 ---")
        sb.appendLine("verdict=${r.verdict} wallMs=${r.wallMs} cognitiveUs=${r.cognitiveComputeUs}")
        sb.appendLine("dispatch=${r.androidDispatchCount} staleRejections=${r.staleRejections}")
        if (r.abortReason != null) sb.appendLine("abort=${r.abortReason}")
        sb.appendLine(r.replayProtectionNote)
        sb.appendLine(
            "memStart heap=${r.startMemory.heapUsedBytes}/${r.startMemory.heapMaxBytes} " +
                "src=${r.startMemory.heapSource} pss=${r.startMemory.pssBytes} " +
                "pssSrc=${r.startMemory.pssSource} native=${r.startMemory.nativeHeapBytes} " +
                "nativeSrc=${r.startMemory.nativeHeapSource}"
        )
        sb.appendLine(
            "memEnd heap=${r.endMemory.heapUsedBytes}/${r.endMemory.heapMaxBytes} " +
                "src=${r.endMemory.heapSource} pss=${r.endMemory.pssBytes} " +
                "pssSrc=${r.endMemory.pssSource} native=${r.endMemory.nativeHeapBytes} " +
                "nativeSrc=${r.endMemory.nativeHeapSource}"
        )
        for (stage in r.stages) {
            sb.append("stage=").append(stage.kind)
                .append(" verdict=").append(stage.verdict)
                .append(" done=").append(stage.completed).append('/').append(stage.planned)
                .append(" wallMs=").append(stage.wallMs)
                .append(" computeUs=").append(stage.cognitiveComputeUs)
                .append(" dispatch=").append(stage.androidDispatchCount)
                .append(" stale=").append(stage.staleRejections)
                .append(" stab=").append(stage.stabilization)
            val t = stage.timing
            if (t != null) {
                sb.append(" n=").append(t.samples)
                    .append(" p50us=").append(t.p50Us)
                    .append(" p95us=").append(t.p95Us)
                    .append(" maxus=").append(t.maxUs)
                    .append(" coldus=").append(t.coldFirstUs)
                    .append(" warmus=").append(t.warmMedianUs)
            }
            if (stage.abortReason != null) sb.append(" abort=").append(stage.abortReason)
            sb.append(" notes=").append(stage.notes.take(200))
            sb.appendLine()
            if (stage.checkpoints.isNotEmpty()) {
                sb.appendLine("checkpoint_table: at heapBeforeGc heapAfterGc pss native scopes stored")
                for (c in stage.checkpoints) {
                    val atLabel =
                        if (c.atTask == LabCognitiveMemoryV3Runner.CHECKPOINT_POST_SAFETY)
                            LabCognitiveMemoryV3Runner.CHECKPOINT_POST_SAFETY_LABEL
                        else c.atTask.toString()
                    sb.appendLine(
                        "  $atLabel ${c.heapBeforeGcBytes} ${c.heapAfterGcBytes} " +
                            "${c.pssBytes} ${c.nativeHeapBytes} ${c.seenScopes} ${c.storedFeedback}"
                    )
                }
            }
        }
        sb.appendLine("limitations:")
        for (lim in r.limitations) sb.appendLine("  - ${lim.take(320)}")
    }
}
