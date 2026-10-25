package io.jarvis.mobile.diagnostics

import java.util.ArrayDeque
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Explicit, short-lived voice investigation. No audio recording and no disk
 * persistence. User must activate this from the existing Diagnostics menu.
 * Never auto-enable on service start or after a process restart.
 */
object VoiceDiagnosticSession {
    enum class Source { FOREGROUND, ONE_SHOT }
    enum class Stage {
        WAKE_WINDOW, WAKE_FOUND, WAKE_MISSING, BUSY_DROPPED,
        ROUTE_LOCAL, ROUTE_CLOUD, PLANNER_ROUND, PLANNER_FINISHED,
        ACTION_DISPATCH, ACTION_RESULT
    }

    private const val MAX_LINES = 48
    private const val MAX_TEXT_CHARS = 140
    private const val TIMEOUT_MS = 120_000L
    private const val REVIEW_WINDOW_MS = 180_000L
    private val lines = ArrayDeque<String>(MAX_LINES)
    private var active = false
    private var deadlineMs = 0L
    private var discardAfterMs = 0L
    private var sequence = 0
    private var startedMs = 0L
    private var reviewWindowMs = REVIEW_WINDOW_MS
    private var generation = 0L
    private var timer: ScheduledFuture<*>? = null
    private val scheduler = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "voice-diagnostic-expiry").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    // Independent of STT/UI traffic; no disk, clipboard or assistant actions.
    private fun scheduleExpiry() {
        timer?.cancel(false)
        if (discardAfterMs == 0L) return
        val expectedGeneration = generation
        val target = if (active) deadlineMs else discardAfterMs
        timer = scheduler.schedule({
            synchronized(this) {
                if (generation == expectedGeneration) {
                    expire()
                    scheduleExpiry()
                }
            }
        }, (target - now()).coerceAtLeast(1L), TimeUnit.MILLISECONDS)
    }

    @Synchronized
    internal fun beginForTest(captureMs: Long, retentionMs: Long) {
        begin()
        reviewWindowMs = retentionMs
        deadlineMs = now() + captureMs
        discardAfterMs = deadlineMs + retentionMs
        scheduleExpiry()
    }

    @Synchronized
    fun begin() {
        generation += 1
        reviewWindowMs = REVIEW_WINDOW_MS
        lines.clear()
        active = true
        sequence = 0
        startedMs = now()
        deadlineMs = startedMs + TIMEOUT_MS
        discardAfterMs = deadlineMs + REVIEW_WINDOW_MS
        append("START ttl_ms=$TIMEOUT_MS privacy=explicit_opt_in")
        scheduleExpiry()
    }

    @Synchronized
    fun isActive(): Boolean {
        expire()
        return active
    }

    /** True after recording stops, until collected/cancelled or short retention expires. */
    @Synchronized
    fun hasReport(): Boolean {
        expire()
        return lines.isNotEmpty()
    }

    @Synchronized
    fun cancel() {
        generation += 1
        timer?.cancel(false)
        timer = null
        active = false
        deadlineMs = 0L
        discardAfterMs = 0L
        lines.clear()
    }

    @Synchronized
    fun recordSpeech(source: Source, hypotheses: List<String>, scores: FloatArray?, onDevice: Boolean?) {
        if (!isActive()) return
        val engine = when (onDevice) { true -> "on_device"; false -> "system"; null -> "not_reported" }
        append("STT source=${source.name} engine=$engine candidates=${hypotheses.size}")
        hypotheses.take(3).forEachIndexed { index, text ->
            val score = scores?.getOrNull(index)
            val confidence = if (score != null && score.isFinite() && score >= 0f) score.toString() else "unavailable"
            append("STT_CANDIDATE rank=${index + 1} confidence=$confidence text=${clean(text)}")
        }
    }

    @Synchronized
    fun recordStage(stage: Stage, detail: String = "") {
        if (!isActive()) return
        // Only call with fixed, non-sensitive diagnostic metadata; never model/Android output.
        append("STAGE ${stage.name} ${clean(detail)}")
    }

    @Synchronized
    fun recordRoute(taskId: Long, command: String, local: Boolean) {
        if (!isActive()) return
        append("COMMAND task=$taskId route=${if (local) "LOCAL" else "CLOUD"} text=${clean(command)}")
    }

    /**
     * Freeze the capture before exporting. Keep data in memory if the normal
     * report generator or Android clipboard rejects the export attempt.
     */
    @Synchronized
    fun stopForExport() {
        expire()
        if (!active) return
        active = false
        append("CAPTURE_STOPPED reason=manual_export")
        discardAfterMs = now() + reviewWindowMs
        scheduleExpiry()
    }

    /** Idempotent non-consuming snapshot. Never writes speech to persistent storage. */
    @Synchronized
    fun snapshotForExport(): String {
        expire()
        val snapshot = lines.toList()
        return buildString {
            appendLine()
            appendLine("=== ВРЕМЕННАЯ ДИАГНОСТИКА РЕЧИ (ПО ЗАПРОСУ) ===")
            appendLine("Источник: только память процесса; аудио не сохранялось.")
            appendLine("ВНИМАНИЕ: далее могут быть личные произнесённые слова; не публикуйте отчёт без проверки.")
            if (snapshot.isEmpty()) appendLine("Записей нет; срок хранения завершился или запись отменена.")
            else snapshot.forEach { appendLine(it) }
        }
    }

    @Synchronized
    fun captureGeneration(): Long = generation

    @Synchronized
    fun snapshotForExportIfCurrent(expectedGeneration: Long): String =
        if (generation == expectedGeneration) snapshotForExport() else ""

    @Synchronized
    fun cancelIfCurrent(expectedGeneration: Long) {
        if (generation == expectedGeneration) cancel()
    }

    /** Legacy one-shot consume for the deterministic JVM contract tests. */
    @Synchronized
    fun finishAndConsume(): String {
        val report = snapshotForExport()
        cancel()
        return report
    }

    private fun append(message: String) {
        if (lines.size == MAX_LINES) lines.removeFirst()
        sequence += 1
        val offset = (now() - startedMs).coerceAtLeast(0L)
        lines.addLast("n=$sequence t+${offset}ms $message")
    }

    private fun expire() {
        val instant = now()
        if (discardAfterMs > 0L && instant >= discardAfterMs) {
            cancel()
        } else if (active && instant >= deadlineMs) {
            active = false
            append("CAPTURE_STOPPED reason=two_minute_limit; report_available_for_ms=$REVIEW_WINDOW_MS")
        }
    }

    /** Test-only deterministic clock transition; no production caller. */
    @Synchronized
    internal fun expireCaptureForTest() {
        if (active) deadlineMs = now() - 1L
    }

    /** Test-only end of report retention. */
    @Synchronized
    internal fun expireReportForTest() {
        if (discardAfterMs > 0L) discardAfterMs = now() - 1L
    }

    private fun clean(value: String): String =
        value.replace(Regex("[\\r\\n\\t\\p{Cntrl}]+"), " ")
            .trim().take(MAX_TEXT_CHARS)

    private fun now(): Long = System.nanoTime() / 1_000_000L
}
