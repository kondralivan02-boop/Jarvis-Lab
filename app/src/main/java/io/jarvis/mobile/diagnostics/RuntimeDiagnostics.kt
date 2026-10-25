package io.jarvis.mobile.diagnostics

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.speech.SpeechRecognizer
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.accessibility.JarvisAccessibilityService
import io.jarvis.mobile.accessibility.JarvisAccessibilityStatus
import io.jarvis.mobile.accessibility.AccessibilityConnectionPolicy
import io.jarvis.mobile.agent.AgentExecutionGate
import io.jarvis.mobile.agent.intent.IntentClassifier
import io.jarvis.mobile.agent.intent.IntentKind
import io.jarvis.mobile.notifications.JarvisNotificationListenerService
import io.jarvis.mobile.openai.OpenAiAuthManager
import io.jarvis.mobile.security.OwnerGate
import io.jarvis.mobile.voice.VoiceForegroundService
import io.jarvis.mobile.voice.LabMicrophonePrivacyGate
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.vision.ScreenCaptureService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Passive self-test. It never grants permissions or executes Android actions. */
class RuntimeDiagnostics(private val context: Context) {
    enum class Status { PASS, FAIL, BLOCKED, NOT_CONFIGURED }
    data class Result(val status: Status, val name: String, val detail: String)
    enum class AgentFailureStage { VOICE, TEXT }
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun run(): String = runInternal(includeEventJournal = false)

    /** On-demand expanded Self-Test; no new Android actions or permissions. */
    fun runDetailed(): String = runInternal(includeEventJournal = true)

    private fun runInternal(includeEventJournal: Boolean): String {
        val ownerGate = OwnerGate(context)
        val session = OpenAiAuthManager(context).existingSession()
        val results = mutableListOf<Result>()
        val hearing=context.getSharedPreferences("hearing",Context.MODE_PRIVATE)
        results += Result(Status.PASS,"Hearing configuration",
            "local_enabled="+hearing.getBoolean("local_enabled",false)+
            " system_fallback="+hearing.getBoolean("system_fallback",true)+
            " turns="+hearing.getInt("turns",0)+" errors="+hearing.getInt("errors",0)+
            " samples="+hearing.getInt("last_samples",0)+
            " load_ms="+hearing.getLong("last_load_ms",0)+" decode_ms="+hearing.getLong("last_decode_ms",0)+
            " java_heap_bytes="+hearing.getLong("java_heap_bytes",0)+" native_heap_bytes="+hearing.getLong("native_heap_bytes",0)+
            "; Lab backend=Silero v5.1 / Vosk Zipformer small INT8 ru; PCM memory-only; training_export=DISABLED; false-wake rate requires labelled device trials")
        val speechAvailable = SpeechRecognizer.isRecognitionAvailable(context)

        // Passive Android-runtime smoke test: JVM regex compatibility alone cannot
        // prove that the Android ICU regex engine can initialize IntentClassifier.
        val classifierCheck = runCatching { IntentClassifier.classify("привет") }
        val classifierKind = classifierCheck.getOrNull()?.kind
        val classifierHealthy = classifierKind == IntentKind.GENERIC_AGENT_TASK
        val classifierDetail = if (classifierHealthy) {
            "generic intent available"
        } else {
            classifierCheck.exceptionOrNull()?.let { error ->
                "failed: " + generateSequence(error) { it.cause }
                    .take(3).joinToString(" <- ") { it.javaClass.simpleName }
            } ?: "unexpected kind: " + (classifierKind?.name ?: "unknown")
        }
        results += Result(
            if (classifierHealthy) Status.PASS else Status.FAIL,
            "IntentClassifier",
            classifierDetail
        )

        results += permissionResult("RECORD_AUDIO", Manifest.permission.RECORD_AUDIO)
        results += Result(if (speechAvailable) Status.PASS else Status.FAIL, "SpeechRecognizer", if (speechAvailable) "available" else "unavailable")
        val accessibility = JarvisAccessibilityStatus.snapshot(context)
        results += Result(
            if (accessibility == AccessibilityConnectionPolicy.State.CONNECTED) Status.PASS else Status.NOT_CONFIGURED,
            "JarvisAccessibilityService",
            when (accessibility) {
                AccessibilityConnectionPolicy.State.CONNECTED -> "connected"
                AccessibilityConnectionPolicy.State.ENABLED_NOT_CONNECTED -> "enabled in Android; not connected to this process"
                AccessibilityConnectionPolicy.State.DISABLED -> "disabled in Android settings; manual consent required"
                AccessibilityConnectionPolicy.State.UNKNOWN -> "connection unavailable; Android enabled state unknown"
            }
        )
        results += Result(if (JarvisNotificationListenerService.instance != null) Status.PASS else Status.NOT_CONFIGURED, "JarvisNotificationListenerService", if (JarvisNotificationListenerService.instance != null) "connected" else "not connected/enabled")
        results += Result(if (ScreenCaptureService.instance != null) Status.PASS else Status.BLOCKED, "ScreenCaptureService", if (ScreenCaptureService.instance != null) "active" else "requires current MediaProjection user consent")
        val sessionExpired = session != null && session.expiresAtEpochSeconds <= System.currentTimeMillis() / 1000L
        results += Result(when {
            session == null -> Status.NOT_CONFIGURED
            sessionExpired -> Status.BLOCKED
            else -> Status.PASS
        }, "OpenAI", when {
            session == null -> "not connected"
            sessionExpired && !session.refreshToken.isNullOrBlank() -> "EXPIRED_REFRESH_AVAILABLE: no refresh attempted"
            sessionExpired -> "REAUTH_REQUIRED: manual ChatGPT sign-in required"
            else -> "saved session present"
        })
        val ownerStatus = runCatching { ownerGate.authorizationStatus(session) }
            .getOrDefault("CHECK_FAILED")
        results += Result(when (ownerStatus) {
            "AUTHORIZED" -> Status.PASS
            "CHECK_FAILED" -> Status.FAIL
            else -> Status.BLOCKED
        }, "OwnerGate", if (ownerGate.mode == OwnerGate.Mode.ENROLLMENT_ONLY) "ENROLLMENT_ONLY: Android actions intentionally blocked" else ownerStatus)

        val (noMatch, successes, totalErrors) = synchronized(VOICE_LOCK) {
            Triple(prefs.getLong(KEY_NO_MATCH, 0L), prefs.getLong(KEY_SUCCESS, 0L), prefs.getLong(KEY_ERRORS, 0L))
        }
        results += Result(if (successes + totalErrors > 0) Status.PASS else Status.NOT_CONFIGURED, "Voice telemetry", "success=$successes errors=$totalErrors ERROR_NO_MATCH(7)=$noMatch")
        if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            val muted = context.getSharedPreferences(LabMicrophonePrivacyGate.PREFERENCES, Context.MODE_PRIVATE)
                .getBoolean(LabMicrophonePrivacyGate.MUTED_KEY, false)
            results += Result(
                Status.PASS,
                "Microphone privacy",
                "manual_mute=$muted; policy_only=true; physical capture state not independently measured"
            )
        }
        results += Result(
            Status.PASS,
            "Voice mode",
            "running=" + VoiceForegroundService.serviceRunning
        )

        // Startup timings are fixed monotonic stages only; never capture audio or transcript.
        val startupReady = io.jarvis.mobile.voice.VoiceStartupTrace.isListeningReady()
        results += Result(
            if (startupReady) Status.PASS else Status.NOT_CONFIGURED,
            "Voice startup timing",
            io.jarvis.mobile.voice.VoiceStartupTrace.diagnostic()
        )

        val lastAgentFailure = prefs.getString(KEY_LAST_AGENT_FAILURE, null)
        results += Result(
            if (lastAgentFailure == null) Status.NOT_CONFIGURED else Status.PASS,
            "Agent failure trace",
            lastAgentFailure ?: "no recorded worker failures"
        )

        val recentVoiceTrace = VoiceTaskTrace.recent()
        results += Result(
            if (recentVoiceTrace.isEmpty()) Status.NOT_CONFIGURED else Status.PASS,
            "Voice task trace",
            VoiceTaskTrace.diagnostic()
        )

        results += Result(
            if (TaskEvidenceLedger.recent().isEmpty()) Status.NOT_CONFIGURED else Status.PASS,
            "Task evidence",
            TaskEvidenceLedger.diagnostic()
        )
        val hasLatencySamples = TaskEvidenceLedger.recent(32).any {
            !it.hadConfirmation &&
                it.durationMs != null &&
                (it.status == TaskEvidenceLedger.Status.STATE_CONFIRMED ||
                    it.status == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED)
        }
        results += Result(
            if (hasLatencySamples) Status.PASS else Status.NOT_CONFIGURED,
            "Voice task latency",
            TaskEvidenceLedger.latencyDiagnostic()
        )

        val stepEntries = AgentStepTelemetry.recent()
        results += Result(
            if (stepEntries.isEmpty()) Status.NOT_CONFIGURED else Status.PASS,
            "Cloud step timing",
            "events=" + stepEntries.size + " scope=process-local; see extended journal"
        )

        val openAiMetrics =
            OpenAiCommandMetrics.snapshot()
        results += Result(
            if (openAiMetrics.commands > 0L) {
                Status.PASS
            } else {
                Status.NOT_CONFIGURED
            },
            "OpenAI telemetry",
            "commands=" + openAiMetrics.commands +
                " last_requests=" +
                openAiMetrics.lastRequests +
                " max_requests=" +
                openAiMetrics.maxRequests +
                " rate_limits_429=" +
                openAiMetrics.rateLimits429
        )

        val activityManager =
            context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo().also {
            activityManager.getMemoryInfo(it)
        }
        val runtime = Runtime.getRuntime()
        val heapUsedBytes =
            (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        val processPssKb = Debug.getPss().toLong().coerceAtLeast(0L)
        // Android's totalMem and availMem are OS-level snapshots, not a RAM Plus
        // setting readout. RAM Plus capacity cannot be reliably inferred here.
        val systemAvailablePercent = if (memoryInfo.totalMem > 0L) {
            ((memoryInfo.availMem.toDouble() / memoryInfo.totalMem) * 100.0)
                .toInt().coerceIn(0, 100)
        } else {
            -1
        }

        results += Result(
            Status.PASS,
            "Runtime load",
            "process_pss_mb=" + mbFromKb(processPssKb) +
                " heap_used_mb=" + mbFromBytes(heapUsedBytes) +
                " system_avail_mb=" + mbFromBytes(memoryInfo.availMem) +
                " system_total_mb=" + mbFromBytes(memoryInfo.totalMem) +
                " system_avail_pct=" + systemAvailablePercent +
                " low_memory_threshold_mb=" + mbFromBytes(memoryInfo.threshold) +
                " low_memory=" + memoryInfo.lowMemory +
                " agent_busy=" + AgentExecutionGate.isBusy()
        )

        val eventJournal = if (includeEventJournal) buildEventJournal() else ""
        val reportBody = buildReport(ownerGate, results) + eventJournal
        val storage = writeReport(reportBody)
        return buildReport(ownerGate, results + storage) + eventJournal
    }

    private fun buildReport(ownerGate: OwnerGate, results: List<Result>) = buildString {
        appendLine("JARVIS RUNTIME SELF-TEST")
        appendLine("timestamp=${timestamp()}")
        appendLine("app=${BuildConfig.VERSION_NAME}")
        appendLine("build=${BuildConfig.BUILD_REF}")
        appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
        appendLine("security=${ownerGate.mode}")
        appendLine("NOTE: diagnostic is passive; it does not grant permissions or execute actions")
        appendLine()
        results.forEach { appendLine("${it.status} | ${it.name} | ${it.detail}") }
    }

    /**
     * First diagnostic-core stage: export all already available bounded event
     * evidence without changing STT, routing, execution or retention policy.
     */
    private fun buildEventJournal(): String = buildString {
        appendLine()
        appendLine("=== JARVIS DIAGNOSTIC CORE / EXTENDED PASSIVE JOURNAL ===")
        appendLine("scope=process-local, events_max=48, tasks_max=32")
        appendLine("privacy=no transcripts, audio, command text, model replies or secrets")
        appendLine("note=STT_RESULT means nonempty recognition, not correct transcription")
        appendLine("note=MODEL_RETURNED is unverified; only typed action evidence can confirm device state")
        appendLine("note=BUSY/BLOCKED may indicate discarded user speech")
        appendLine()
        appendLine("[VOICE EVENT TIMELINE]")
        appendLine(VoiceTaskTrace.detailedDiagnostic())
        appendLine()
        appendLine("[TASK EVIDENCE TIMELINE]")
        appendLine(TaskEvidenceLedger.detailedDiagnostic())
        appendLine()
        appendLine("[CLOUD STEP TIMING]")
        appendLine(AgentStepTelemetry.detailedDiagnostic())
        appendLine("NOTE: CLOUD_REQUEST includes network, model latency and optional vision fallback.")
        appendLine("NOTE: TARGET_OBSERVED verifies a foreground package only, not the whole task.")
        appendLine()
        appendLine("[NOT MEASURED]")
        appendLine("actual speech transcript; STT alternatives/confidence; cloud plan details;")
        appendLine("per-step Android action receipts; exact completed repeat count")
        appendLine("This passive report must not be treated as proof of those outcomes.")
    }

    private fun writeReport(report: String): Result = runCatching {
        val dir = File(context.filesDir, "diagnostics")
        check(dir.exists() || dir.mkdirs()) { "cannot create diagnostics directory" }
        val file = File(dir, "jarvis_diagnostic_${fileTimestamp()}.txt")
        file.writeText(report)
        check(file.isFile && file.length() > 0L) { "report file is empty" }
        Result(Status.PASS, "Diagnostic storage", "report saved to internal diagnostics directory")
    }.getOrElse {
        Result(Status.FAIL, "Diagnostic storage", "cannot write internal diagnostic report")
    }

    private fun permissionResult(label: String, permission: String): Result {
        val granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return Result(if (granted) Status.PASS else Status.BLOCKED, label, if (granted) "granted" else "permission not granted")
    }

    /** Store only exception types and an app-code call site; never retain
     * messages, stack traces, tokens, commands, prompts, or screen contents.
     * For stream errors, store only a fixed non-sensitive failure category.
     */
    fun recordAgentFailure(stage: AgentFailureStage, error: Throwable, taskId: Long? = null) {
        val types = generateSequence(error) { it.cause }
            .take(3)
            .joinToString(" <- ") { it.javaClass.simpleName.ifBlank { "Throwable" } }
        val frame = error.stackTrace.firstOrNull {
            it.className.startsWith("io.jarvis.mobile.")
        }
        val site = frame?.let {
            it.className.substringAfterLast('.') + "#" + it.methodName
        } ?: "external"
        val taskMarker = taskId?.takeIf { it > 0L }?.let { "#$it" }.orEmpty()
        val detail = ("${stage.name}$taskMarker: $types @ $site" +
            OperationFailureDiagnostic.safeMarker(error, frame) +
            io.jarvis.mobile.openai.OpenAiStreamFailureDiagnostic.safeMarker(error)).take(256)
        prefs.edit().putString(KEY_LAST_AGENT_FAILURE, detail).apply()
    }

    fun recordVoiceError(error: Int) = synchronized(VOICE_LOCK) {
        val editor = prefs.edit().putLong(KEY_ERRORS, prefs.getLong(KEY_ERRORS, 0L) + 1L)
        if (error == SpeechRecognizer.ERROR_NO_MATCH) editor.putLong(KEY_NO_MATCH, prefs.getLong(KEY_NO_MATCH, 0L) + 1L)
        editor.apply()
    }

    fun recordVoiceSuccess() = synchronized(VOICE_LOCK) {
        prefs.edit().putLong(KEY_SUCCESS, prefs.getLong(KEY_SUCCESS, 0L) + 1L).apply()
    }

    private fun mbFromBytes(bytes: Long): Long =
        bytes / (1024L * 1024L)

    private fun mbFromKb(kb: Long): Long =
        kb / 1024L

    private fun timestamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    private fun fileTimestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    companion object {
        private val VOICE_LOCK = Any()
        private const val PREFS = "jarvis_runtime_diagnostics"
        private const val KEY_ERRORS = "voice_errors"
        private const val KEY_NO_MATCH = "voice_no_match"
        private const val KEY_SUCCESS = "voice_success"
        private const val KEY_LAST_AGENT_FAILURE = "last_agent_failure"
    }
}
