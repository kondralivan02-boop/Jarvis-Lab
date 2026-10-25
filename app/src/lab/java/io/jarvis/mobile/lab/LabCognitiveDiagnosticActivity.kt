package io.jarvis.mobile.lab

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.runtime.cognitive.LabCognitiveDiagnostics
import io.jarvis.mobile.agent.runtime.cognitive.LabCognitiveMemoryV3Runner
import io.jarvis.mobile.agent.runtime.cognitive.LabCognitiveReportBuilder
import io.jarvis.mobile.agent.runtime.cognitive.LabCognitiveShadowRunner
import io.jarvis.mobile.agent.runtime.cognitive.LabCognitiveStressRunner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Lab cognitive diagnostic screen (src/lab). Typed scenarios + optional stress
 * / memory-V3 runs. No ActionEngine, network, or new permissions. Standalone
 * package must be io.jarvis.mobile.diagnostics.lab.
 *
 * PSS: own-process Debug.getPss / Debug.getMemoryInfo only (kB→bytes).
 * Never overwrite with ActivityManager.getProcessMemoryInfo (can cache stale PSS).
 */
class LabCognitiveDiagnosticActivity : Activity() {
    private lateinit var report: TextView
    private lateinit var statsView: TextView
    private lateinit var stressButton: Button
    private lateinit var memoryV3Button: Button
    private lateinit var shadowE2Button: Button
    private lateinit var stopButton: Button
    private lateinit var copyButton: Button

    private val ui = Handler(Looper.getMainLooper())
    private val lastUiPostMs = AtomicLong(0L)

    /** Plain lines from the last scenario / run-all; used by the copy report. */
    private var scenarioLines: List<String> = emptyList()

    companion object {
        /** One worker for the process — survives rotation without a second stress run. */
        private val worker = Executors.newSingleThreadExecutor()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.COGNITIVE_DIAGNOSTICS_STANDALONE) {
            check(BuildConfig.APPLICATION_ID == "io.jarvis.mobile.diagnostics.lab") {
                "STANDALONE_DIAGNOSTICS_WRONG_APPLICATION_ID=${BuildConfig.APPLICATION_ID}"
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(18, 22, 26))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "Jarvis Lab — когнитивная диагностика"
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        })
        root.addView(TextView(this).apply {
            text = "Изолированный цикл. Без Android dispatch, сети и фоновых моделей."
            setTextColor(Color.rgb(180, 190, 200))
            textSize = 13f
            setPadding(0, 0, 0, dp(12))
        })

        // Prominent clipboard action — always available.
        copyButton = actionButton("Скопировать полный отчёт") { copyFullReport() }.also {
            it.setBackgroundColor(Color.rgb(40, 90, 70))
            it.setTextColor(Color.WHITE)
            root.addView(it)
        }

        val stressRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stressButton = actionButton("СТРЕСС-ТЕСТ") { startStress() }.also {
            it.setBackgroundColor(Color.rgb(90, 55, 30))
            it.setTextColor(Color.WHITE)
            stressRow.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        memoryV3Button = actionButton("ПАМЯТЬ V3") { startMemoryV3() }.also {
            it.setBackgroundColor(Color.rgb(40, 70, 100))
            it.setTextColor(Color.WHITE)
            stressRow.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        stopButton = actionButton("ОСТАНОВИТЬ") {
            LabCognitiveMemoryV3Runner.requestStop()
            LabCognitiveStressRunner.requestStop()
            toast("Остановка запрошена…")
        }.also {
            it.isEnabled = false
            stressRow.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(stressRow)

        shadowE2Button = actionButton("Э2.1 SHADOW (авто)") { startShadowE2() }.also {
            it.setBackgroundColor(Color.rgb(55, 75, 45))
            it.setTextColor(Color.WHITE)
            root.addView(it)
        }

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buttons.addView(actionButton("Запустить все сценарии") { runAll() })
        buttons.addView(actionButton("Полный цикл") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.FULL_CYCLE))
        })
        buttons.addView(actionButton("Attention IGNORE") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.ATTENTION_IGNORE))
        })
        buttons.addView(actionButton("Meaning / clarification") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.MEANING_CLARIFICATION))
        })
        buttons.addView(actionButton("Reasoning plan") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.REASONING_PLAN))
        })
        buttons.addView(actionButton("Ownership bind") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.OWNERSHIP_BIND))
        })
        buttons.addView(actionButton("Ownership rebind") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.OWNERSHIP_REBIND))
        })
        buttons.addView(actionButton("Feedback review") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.FEEDBACK_REVIEW))
        })
        buttons.addView(actionButton("STOP") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.STOP))
        })
        buttons.addView(actionButton("Cancel during reasoning") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.CANCEL_DURING_REASONING))
        })
        buttons.addView(actionButton("Duplicate / replay") {
            show(LabCognitiveDiagnostics.run(LabCognitiveDiagnostics.Scenario.DUPLICATE_EVENT))
        })
        buttons.addView(actionButton("Очистить состояние") {
            LabCognitiveDiagnostics.clear()
            LabCognitiveStressRunner.clearLastReport()
            LabCognitiveMemoryV3Runner.clearLastReport()
            LabCognitiveShadowRunner.clearLastReport()
            scenarioLines = emptyList()
            report.text = "Диагностическое состояние очищено."
            refreshStats()
            refreshRunButtons()
        })
        root.addView(buttons)

        statsView = TextView(this).apply {
            setTextColor(Color.rgb(160, 200, 170))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(12), 0, dp(8))
        }
        root.addView(statsView)

        report = TextView(this).apply {
            setTextColor(Color.rgb(220, 220, 220))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(report)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(scroll)
        setContentView(root)
        refreshStats()
        refreshRunButtons()
        val previousShadow = LabCognitiveShadowRunner.lastReport()
        val previousV3 = LabCognitiveMemoryV3Runner.lastReport()
        val previousStress = LabCognitiveStressRunner.lastReport()
        report.text = when {
            previousShadow != null -> LabCognitiveShadowRunner.format(previousShadow)
            previousV3 != null -> formatMemoryV3(previousV3)
            previousStress != null -> formatStress(previousStress)
            else ->
                "A52: нажмите «Э2.1 SHADOW (авто)» — один прогон. " +
                    "Затем «Скопировать полный отчёт»."
        }
    }

    private fun anyRunnerBusy(): Boolean =
        LabCognitiveMemoryV3Runner.isRunning() || LabCognitiveStressRunner.isRunning()

    private fun startStress() {
        if (anyRunnerBusy()) {
            toast("Уже выполняется другой прогон")
            return
        }
        refreshRunButtons()
        stressButton.isEnabled = false
        memoryV3Button.isEnabled = false
        stopButton.isEnabled = true
        report.text = "Стресс-тест запущен…"
        worker.execute {
            val result = LabCognitiveStressRunner.tryStart(
                memory = androidStressMemorySampler(),
                listener = LabCognitiveStressRunner.ProgressListener { progress ->
                    postThrottled {
                        report.text = "СТРЕСС ${progress.stage}: ${progress.completedInStage}/" +
                            "${progress.plannedInStage}\n${progress.message}"
                    }
                }
            )
            ui.post {
                if (result == null) {
                    report.text = "Стресс-тест не запущен: уже выполняется другой прогон."
                } else {
                    report.text = formatStress(result)
                }
                refreshStats()
                refreshRunButtons()
            }
        }
        ui.postDelayed({ refreshRunButtons() }, 200)
    }

    private fun startMemoryV3() {
        if (anyRunnerBusy()) {
            toast("Уже выполняется другой прогон")
            return
        }
        refreshRunButtons()
        stressButton.isEnabled = false
        memoryV3Button.isEnabled = false
        stopButton.isEnabled = true
        report.text = "Memory Validation V3 запущен…"
        worker.execute {
            val result = LabCognitiveMemoryV3Runner.tryStart(
                memory = androidMemoryV3Sampler(),
                gc = LabCognitiveMemoryV3Runner.GcRequester {
                    // Worker thread only — never on UI.
                    Runtime.getRuntime().gc()
                },
                listener = LabCognitiveMemoryV3Runner.ProgressListener { progress ->
                    postThrottled {
                        report.text = "ПАМЯТЬ V3 ${progress.stage}: ${progress.completed}/" +
                            "${progress.planned}\n${progress.message}"
                    }
                }
            )
            ui.post {
                if (result == null) {
                    report.text = "Memory V3 не запущен: уже выполняется другой прогон."
                } else {
                    report.text = formatMemoryV3(result)
                }
                refreshStats()
                refreshRunButtons()
            }
        }
        ui.postDelayed({ refreshRunButtons() }, 200)
    }

    /**
     * Own-process PSS via Debug.getPss (primary) / Debug.getMemoryInfo (fallback).
     * Units: Debug reports kB → multiply by 1024 for bytes.
     * Do NOT call ActivityManager.getProcessMemoryInfo — it may return a cached
     * identical PSS across a long run (observed on SM-A525F stress8).
     */
    private fun androidMemoryV3Sampler() = object : LabCognitiveMemoryV3Runner.MemorySampler {
        private fun heapOnly(): LabCognitiveMemoryV3Runner.MemorySample {
            val rt = Runtime.getRuntime()
            val heapUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
            val heapMax = rt.maxMemory().coerceAtLeast(1L)
            return LabCognitiveMemoryV3Runner.MemorySample(
                heapUsedBytes = heapUsed,
                heapMaxBytes = heapMax,
                pssBytes = 0L,
                nativeHeapBytes = 0L,
                heapSource = "Runtime.total-free",
                pssSource = "not_sampled_heap_only",
                nativeHeapSource = "not_sampled_heap_only"
            )
        }
        private fun full(): LabCognitiveMemoryV3Runner.MemorySample {
            val base = heapOnly()
            val pssKb = Debug.getPss()
            val pssSource: String
            val pssBytes: Long
            if (pssKb > 0L) {
                pssBytes = pssKb * 1024L
                pssSource = "Debug.getPss(kB)*1024"
            } else {
                val mi = Debug.MemoryInfo()
                Debug.getMemoryInfo(mi)
                pssBytes = mi.totalPss.toLong().coerceAtLeast(0L) * 1024L
                pssSource = "Debug.getMemoryInfo.totalPss(kB)*1024"
            }
            val native = Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L)
            return base.copy(
                pssBytes = pssBytes,
                nativeHeapBytes = native,
                pssSource = pssSource,
                nativeHeapSource = "Debug.getNativeHeapAllocatedSize"
            )
        }
        override fun sample(): LabCognitiveMemoryV3Runner.MemorySample = full()
        override fun sampleHeapOnly(): LabCognitiveMemoryV3Runner.MemorySample = heapOnly()
    }

    /** Legacy stress sampler: same PSS source policy (no ActivityManager overwrite). */
    private fun androidStressMemorySampler() = LabCognitiveStressRunner.MemorySampler {
        val rt = Runtime.getRuntime()
        val heapUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val heapMax = rt.maxMemory().coerceAtLeast(1L)
        val pssKb = Debug.getPss()
        val pss = if (pssKb > 0L) {
            pssKb * 1024L
        } else {
            val mi = Debug.MemoryInfo()
            Debug.getMemoryInfo(mi)
            mi.totalPss.toLong().coerceAtLeast(0L) * 1024L
        }
        LabCognitiveStressRunner.MemorySample(heapUsed, heapMax, pss)
    }

    private fun postThrottled(block: () -> Unit) {
        val now = System.currentTimeMillis()
        val prev = lastUiPostMs.get()
        if (now - prev < 250L) return
        if (lastUiPostMs.compareAndSet(prev, now)) {
            ui.post(block)
        }
    }

    private fun refreshRunButtons() {
        val running = anyRunnerBusy()
        stressButton.isEnabled = !running
        memoryV3Button.isEnabled = !running
        shadowE2Button.isEnabled = !running
        stopButton.isEnabled = running
    }

    private fun startShadowE2() {
        if (anyRunnerBusy()) {
            toast("Уже выполняется другой прогон")
            return
        }
        refreshRunButtons()
        shadowE2Button.isEnabled = false
        stressButton.isEnabled = false
        memoryV3Button.isEnabled = false
        report.text = "Э2.1 Cognitive Shadow — автоматический прогон…"
        worker.execute {
            val result = LabCognitiveShadowRunner.runAuto()
            ui.post {
                val text = LabCognitiveShadowRunner.format(result)
                scenarioLines = text.lines()
                report.text = text
                refreshStats()
                refreshRunButtons()
            }
        }
    }

    private fun runAll() {
        val results = LabCognitiveDiagnostics.runAll()
        val body = StringBuilder()
        val lines = ArrayList<String>(results.size + 2)
        var pass = 0
        for (r in results) {
            if (r.verdict == LabCognitiveDiagnostics.Verdict.PASS) pass++
            val line = format(r)
            lines += line.lines()
            body.append(line).append('\n')
        }
        val summary = "Итого: $pass/${results.size} PASS"
        val dispatch = "androidDispatchCount=${LabCognitiveDiagnostics.stats().androidDispatchCount}"
        lines += summary
        lines += dispatch
        scenarioLines = lines
        body.append(summary).append('\n').append(dispatch)
        report.text = body.toString()
        refreshStats()
    }

    private fun show(result: LabCognitiveDiagnostics.Result) {
        val text = format(result)
        scenarioLines = text.lines()
        report.text = text
        refreshStats()
    }

    private fun format(r: LabCognitiveDiagnostics.Result): String {
        val sb = StringBuilder()
        sb.append(r.verdict).append(' ').append(r.scenario).append('\n')
        if (r.rejectionReason != null) sb.append("reason=").append(r.rejectionReason).append('\n')
        sb.append("cycleStage=").append(r.cycleStage).append(" attention=").append(r.attention).append('\n')
        sb.append("reasoning=").append(r.reasoningInvoked)
            .append(" ownershipLive=").append(r.ownershipLive).append('\n')
        sb.append("fullUs=").append(r.fullDurationNs / 1_000L)
            .append(" dispatch=").append(r.androidDispatchCount).append('\n')
        for (t in r.stageTimings) {
            sb.append("  ").append(t.stage).append('=').append(t.durationNs / 1_000L).append("us\n")
        }
        sb.append(r.notes)
        return sb.toString()
    }

    private fun formatStress(r: LabCognitiveStressRunner.Report): String {
        val sb = StringBuilder()
        sb.append("STRESS ").append(r.verdict).append(" wallMs=").append(r.wallMs)
            .append(" cycles=").append(r.totalCycles).append('\n')
        sb.append("dispatch=").append(r.androidDispatchCount)
            .append(" stale=").append(r.staleRejections).append('\n')
        if (r.abortReason != null) sb.append("abort=").append(r.abortReason).append('\n')
        sb.append(r.noteIdenticalRunsNotLeakTest).append('\n')
        for (s in r.stages) {
            sb.append(s.kind).append(' ').append(s.verdict)
                .append(' ').append(s.completedCycles).append('/').append(s.plannedCycles)
            val t = s.timing
            if (t != null) {
                sb.append(" p50us=").append(t.p50Us).append(" p95us=").append(t.p95Us)
                    .append(" maxus=").append(t.maxUs)
                    .append(" coldus=").append(t.coldFirstUs)
            }
            sb.append(" heapΔ=").append(s.heapDeltaBytes)
                .append(" pssΔ=").append(s.pssDeltaBytes)
                .append('\n').append("  ").append(s.notes).append('\n')
        }
        return sb.toString()
    }

    private fun formatMemoryV3(r: LabCognitiveMemoryV3Runner.Report): String {
        val sb = StringBuilder()
        sb.append("MEMORY_V3 ").append(r.verdict)
            .append(" wallMs=").append(r.wallMs)
            .append(" cognitiveUs=").append(r.cognitiveComputeUs).append('\n')
        sb.append("dispatch=").append(r.androidDispatchCount)
            .append(" stale=").append(r.staleRejections).append('\n')
        if (r.abortReason != null) sb.append("abort=").append(r.abortReason).append('\n')
        sb.append("heap ").append(r.startMemory.heapUsedBytes).append("→")
            .append(r.endMemory.heapUsedBytes)
            .append(" src=").append(r.endMemory.heapSource).append('\n')
        sb.append("pss ").append(r.startMemory.pssBytes).append("→")
            .append(r.endMemory.pssBytes)
            .append(" src=").append(r.endMemory.pssSource).append('\n')
        sb.append("native ").append(r.startMemory.nativeHeapBytes).append("→")
            .append(r.endMemory.nativeHeapBytes)
            .append(" src=").append(r.endMemory.nativeHeapSource).append('\n')
        for (s in r.stages) {
            sb.append(s.kind).append(' ').append(s.verdict)
                .append(' ').append(s.completed).append('/').append(s.planned)
                .append(" stab=").append(s.stabilization)
            val t = s.timing
            if (t != null) {
                sb.append(" n=").append(t.samples)
                    .append(" p50us=").append(t.p50Us)
                    .append(" p95us=").append(t.p95Us)
                    .append(" maxus=").append(t.maxUs)
            }
            sb.append('\n').append("  ").append(s.notes).append('\n')
            if (s.checkpoints.isNotEmpty()) {
                sb.append("  checkpoint at heapBefore heapAfter pss native scopes\n")
                for (c in s.checkpoints) {
                    val atLabel =
                        if (c.atTask == LabCognitiveMemoryV3Runner.CHECKPOINT_POST_SAFETY)
                            LabCognitiveMemoryV3Runner.CHECKPOINT_POST_SAFETY_LABEL
                        else c.atTask.toString()
                    sb.append("  ").append(atLabel).append(' ')
                        .append(c.heapBeforeGcBytes).append(' ')
                        .append(c.heapAfterGcBytes).append(' ')
                        .append(c.pssBytes).append(' ')
                        .append(c.nativeHeapBytes).append(' ')
                        .append(c.seenScopes).append('\n')
                }
            }
        }
        sb.append(r.replayProtectionNote).append('\n')
        return sb.toString()
    }

    private fun copyFullReport() {
        val s = LabCognitiveDiagnostics.stats()
        val statsLine =
            "stats runs=${s.runCount} errors=${s.errorCount} procMs=${s.processingTimeMs} " +
                "mem=${s.memoryUsedBytes} dispatch=${s.androidDispatchCount} " +
                "hist=${s.historySize}/${LabCognitiveDiagnostics.MAX_HISTORY}"
        val text = LabCognitiveReportBuilder.build(
            LabCognitiveReportBuilder.Snapshot(
                header = LabCognitiveReportBuilder.DeviceHeader(
                    model = Build.MODEL ?: "unknown",
                    androidRelease = Build.VERSION.RELEASE ?: "unknown",
                    sdkInt = Build.VERSION.SDK_INT,
                    applicationId = BuildConfig.APPLICATION_ID,
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE,
                    buildRef = BuildConfig.BUILD_REF
                ),
                scenarioLines = scenarioLines,
                statsLine = statsLine,
                stress = LabCognitiveStressRunner.lastReport(),
                memoryV3 = LabCognitiveMemoryV3Runner.lastReport(),
                shadow = LabCognitiveShadowRunner.lastReport()?.let(LabCognitiveShadowRunner::toSummary)
            )
        )
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("jarvis-cognitive-report", text))
        toast("Отчёт скопирован")
    }

    private fun refreshStats() {
        val s = LabCognitiveDiagnostics.stats()
        val running = when {
            LabCognitiveMemoryV3Runner.isRunning() -> " | MEMORY_V3_RUNNING"
            LabCognitiveStressRunner.isRunning() -> " | STRESS_RUNNING"
            else -> ""
        }
        statsView.text = "stats runs=${s.runCount} errors=${s.errorCount} " +
            "procMs=${s.processingTimeMs} mem=${s.memoryUsedBytes} " +
            "dispatch=${s.androidDispatchCount} hist=${s.historySize}/${LabCognitiveDiagnostics.MAX_HISTORY}" +
            running
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setOnClickListener { onClick() }
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()
}
