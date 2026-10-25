package io.jarvis.mobile.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.jarvis.mobile.MainActivity
import io.jarvis.mobile.voice.LabMicrophonePrivacyGate
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.ActionEngine
import io.jarvis.mobile.agent.AgentOrchestrator
import io.jarvis.mobile.agent.runtime.AgentRuntime
import io.jarvis.mobile.agent.runtime.CompletionVerifier
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.agent.AgentExecutionGate
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.ConfirmationTicketGate
import io.jarvis.mobile.diagnostics.RuntimeDiagnostics
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.diagnostics.VoiceDiagnosticSession
import io.jarvis.mobile.diagnostics.LocalActionEvidence
import io.jarvis.mobile.openai.OpenAiAuthManager
import io.jarvis.mobile.openai.OpenAiClient
import io.jarvis.mobile.openai.OpenAiSession
import io.jarvis.mobile.openai.ModelPreference
import io.jarvis.mobile.security.OwnerGate
import io.jarvis.mobile.storage.ConversationStore
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class VoiceForegroundService : Service(), RecognitionListener, TextToSpeech.OnInitListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val processing = AtomicBoolean(false)
    private val commandGeneration =
        java.util.concurrent.atomic.AtomicLong(0L)
    private val speechGeneration =
        java.util.concurrent.atomic.AtomicLong(0L)
    private val diagnostics by lazy { RuntimeDiagnostics(this) }
    private val listenRunnable = Runnable {
        if (running && !microphoneMuted()) listenNow()
    }
    @Volatile
    private var recognitionActive = false
    private var consecutiveNoMatch = 0
    // The platform can rate-limit recognition. Never shorten its cooldown
    // when command completion or another callback requests a quicker retry.
    private var recognitionCooldownUntilMs = 0L

    private lateinit var recognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var auth: OpenAiAuthManager
    private lateinit var ownerGate: OwnerGate
    private lateinit var orchestrator: AgentOrchestrator
    private lateinit var openAiClient: OpenAiClient
    @Volatile private var commandWorker: Thread? = null
    private lateinit var modelPreference: ModelPreference
    private lateinit var conversationStore: ConversationStore

    private var session: OpenAiSession? = null
    private var selectedModel: String? = null
    @Volatile private var pendingConfirmation: Action? = null
    @Volatile private var pendingConfirmationTicket: ConfirmationTicketGate.Ticket? = null
    @Volatile private var pendingTaskId: Long? = null
    @Volatile private var activeTaskId: Long? = null
    @Volatile
    private var running = false
    @Volatile private var shuttingDown = false
    private var ttsReady = false
    private var ttsInitializationFailed = false
    private var pendingSpeech: String? = null
    @Volatile
    private var activeUtteranceId: String? = null
    private var speechIdleChecks = 0

    /**
     * Only monitors a TTS reply inside an ALREADY running foreground service.
     * Two non-speaking probes, beginning 5 seconds after an accepted reply,
     * prevent a lost TTS callback from leaving the wake loop permanently blocked.
     * Never starts a service, replays a task, or overrides an explicit STOP.
     */
    private val speechWatchdog = object : Runnable {
        override fun run() {
            val id = activeUtteranceId
            if (!SpeechTurnRecoveryGate.matchesActiveReply(running, shuttingDown, id, id)) return
            val stillSpeaking = runCatching { tts.isSpeaking }.getOrDefault(true)
            speechIdleChecks = SpeechTurnRecoveryGate.nextIdleChecks(speechIdleChecks, stillSpeaking)
            if (SpeechTurnRecoveryGate.idleTerminalDetected(speechIdleChecks)) {
                finishActiveReply(id, 600L, VoiceTaskTrace.Event.TTS_WATCHDOG_REARMED)
                // A delayed TTS callback is now stale and must not rearm twice.
                runCatching { tts.stop() }
            } else {
                mainHandler.postDelayed(this, 2_000L)
            }
        }
    }

    private fun finishActiveReply(
        utteranceId: String?,
        rearmDelayMs: Long,
        traceEvent: VoiceTaskTrace.Event? = null
    ) {
        if (!SpeechTurnRecoveryGate.matchesActiveReply(
                running, shuttingDown, activeUtteranceId, utteranceId
            )) return
        activeUtteranceId = null
        speechIdleChecks = 0
        mainHandler.removeCallbacks(speechWatchdog)
        io.jarvis.mobile.ui.RuntimePresentation.tts(false)
        if (awaitingCommand) {
            commandDeadlineMs = SystemClock.elapsedRealtime() + COMMAND_WINDOW_MS
        }
        if (traceEvent != null) VoiceTaskTrace.note(0L, traceEvent)
        scheduleListen(rearmDelayMs)
    }

    private var usingOnDeviceRecognizer = false
    @Volatile private var activeHearingUiEpoch = 0L
    private val hearingCapture = io.jarvis.mobile.hearing.HearingEngine(
        { io.jarvis.mobile.hearing.AndroidPcmSource(this) },
        {
            io.jarvis.mobile.hearing.HearingBackendWarmup.takeOrCreate(
                factory = { io.jarvis.mobile.hearing.LabHearingBackendFactory.create(applicationContext) },
                onWarmupUsed = { ready ->
                    VoiceStartupTrace.mark(
                        if (ready) VoiceStartupTrace.Stage.PREWARM_REUSED
                        else VoiceStartupTrace.Stage.PREWARM_WAITED
                    )
                }
            )
        },
        onSpeechActivity = { active ->
            val epoch = activeHearingUiEpoch
            mainHandler.post {
                if (running && !shuttingDown && hearingEpoch == epoch)
                    io.jarvis.mobile.ui.RuntimePresentation.userSpeech(active)
            }
        }, onRecognizing = {
            val epoch = activeHearingUiEpoch
            mainHandler.post {
                if (running && !shuttingDown && hearingEpoch == epoch)
                    io.jarvis.mobile.ui.RuntimePresentation.recognizing()
            }
        }, onBackendReady = {
            if (running && !shuttingDown)
                VoiceStartupTrace.mark(VoiceStartupTrace.Stage.MODEL_READY)
        }, onCaptureStarted = {
            val epoch = activeHearingUiEpoch
            if (running && !shuttingDown && hearingEpoch == epoch)
                VoiceStartupTrace.mark(VoiceStartupTrace.Stage.MICROPHONE_STARTED)
        }, onFirstPcmFrame = {
            val epoch = activeHearingUiEpoch
            if (running && !shuttingDown && hearingEpoch == epoch) {
                VoiceStartupTrace.mark(VoiceStartupTrace.Stage.FIRST_PCM)
                mainHandler.post {
                    if (running && !shuttingDown && hearingEpoch == epoch)
                        io.jarvis.mobile.ui.RuntimePresentation.listening()
                }
            }
        })
    private var hearingFailed = false
    private var deliveringLocalHearing = false
    private var hearingDeferredSpeech: String? = null
    private var hearingDeferredEpoch = 0L
    private var hearingEpoch = 0L
    private fun microphoneMuted(): Boolean =
        io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") &&
            !LabMicrophonePrivacyGate.mayCapture(
                isLab = true,
                muted = getSharedPreferences(LabMicrophonePrivacyGate.PREFERENCES, MODE_PRIVATE)
                    .getBoolean(LabMicrophonePrivacyGate.MUTED_KEY, false)
            )

    private fun selectedWakeName(): String? = VoiceWakeNameStore.selectedName(this)
    private fun wakeLabel(): String = VoiceWakeNameStore.displayName(this)

    private var awaitingCommand = false
    private var commandDeadlineMs = 0L

    override fun onCreate() {
        super.onCreate()
        VoiceStartupTrace.mark(VoiceStartupTrace.Stage.SERVICE_CREATED)

        auth = OpenAiAuthManager(this)
        ownerGate = OwnerGate(this)
        modelPreference = ModelPreference(this)
        conversationStore = ConversationStore(this)
        openAiClient = OpenAiClient(auth)
        orchestrator = AgentOrchestrator(ActionEngine(this), openAiClient)
        session = auth.existingSession()
        selectedModel = null

        // The local hearing path does not need an Android SpeechRecognizer.
        // Create the platform recognizer only if fallback is actually used.
        tts = TextToSpeech(this, this).apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { mainHandler.post {
                    if (running && !shuttingDown && utteranceId != null && utteranceId == activeUtteranceId) {
                        speechIdleChecks = 0
                        io.jarvis.mobile.ui.RuntimePresentation.tts(true)
                    }
                } }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { mainHandler.post {
                    // Interruption can occur when Android backgrounds the UI.
                    // Previously this only cleared presentation and left
                    // activeUtteranceId blocking recognition indefinitely.
                    finishActiveReply(utteranceId, 500L, VoiceTaskTrace.Event.TTS_STOPPED_REARMED)
                } }
                override fun onError(utteranceId: String?) { mainHandler.post {
                    finishActiveReply(utteranceId, 700L)
                } }
                override fun onDone(utteranceId: String?) { mainHandler.post {
                    finishActiveReply(utteranceId, 500L)
                } }
            })
        }

        createNotificationChannel()
        // Never preload the OpenAI model catalog in opt-in Lab local-only voice mode.
        if (!isVoiceLocalOnly()) loadModelIfPossible()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null/redelivered Intent must never turn on the microphone.
        // Only a foreground user-initiated ACTION_START can do that.
        val requestedAction = intent?.action ?: run {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        when (requestedAction) {
            ACTION_MICROPHONE_PRIVACY_CHANGED -> {
                // This action changes capture only. The agent, service and TTS stay alive.
                if (!io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") || !running) {
                    if (!running) stopSelf()
                    return START_NOT_STICKY
                }
                when (LabMicrophonePrivacyGate.transition(microphoneMuted(), running)) {
                    LabMicrophonePrivacyGate.CaptureTransition.PAUSE -> {
                        awaitingCommand = false
                        commandDeadlineMs = 0L
                        stopListening()
                        updateNotification("Микрофон выключен · Jarvis работает")
                    }
                    LabMicrophonePrivacyGate.CaptureTransition.RESUME -> {
                        updateNotification("Микрофон включён · Jarvis работает")
                        scheduleListen(0L)
                    }
                    LabMicrophonePrivacyGate.CaptureTransition.NONE -> Unit
                }
                return START_NOT_STICKY
            }
            ACTION_SPEAK -> {
                val epoch=intent?.getLongExtra("cancellation_epoch", -1L) ?: -1L
                if (running && !shuttingDown && AgentCommandCancellation.isActive(epoch)) {
                    speak(intent?.getStringExtra("speech").orEmpty())
                } else if (!running) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_COMMAND -> {
                cancelCurrentCommand()
                return START_NOT_STICKY
            }

            ACTION_STOP -> {
                // Both the notification and UI STOP are explicit opt-out.
                // A later Activity resume must not silently reopen the mic.
                if (io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) {
                    getSharedPreferences(LabHandsFreeStartPolicy.PREFERENCES, MODE_PRIVATE)
                        .edit().putBoolean(LabHandsFreeStartPolicy.ENABLED_KEY, false).apply()
                }
                io.jarvis.mobile.ui.RuntimePresentation.stop()
                io.jarvis.mobile.accessibility.JarvisAccessibilityService.instance?.clearGestureIndicator()
                hearingEpoch += 1
                hearingDeferredSpeech = null
                shuttingDown = true
                mainHandler.removeCallbacks(speechWatchdog)
                speechIdleChecks = 0
                cancelTrackedTasks()
                AgentCommandCancellation.cancel()
                commandGeneration.incrementAndGet()
                running = false
                interruptActiveCommand()
                serviceRunning = false
                ConfirmationTicketGate.discard(pendingConfirmationTicket)
                pendingConfirmationTicket = null
                pendingConfirmation = null
                awaitingCommand = false
                commandDeadlineMs = 0L
                stopListening()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                if (microphoneMuted()) {
                    if (running) {
                        stopListening()
                        updateNotification("Микрофон выключен · Jarvis работает")
                    } else stopSelf()
                    return START_NOT_STICKY
                }
                if (shuttingDown) return START_NOT_STICKY
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (running) return START_NOT_STICKY
                hearingFailed = false
                running = true
                serviceRunning = true
                try {
                    startAsForeground("Подготавливаю слух «" + wakeLabel() + "»")
                } catch (_: RuntimeException) {
                    // Android may reject microphone foreground startup after
                    // a lifecycle transition or revoked mic permission.
                    // Report unavailable via existing UI wait, never retry in background.
                    running = false
                    serviceRunning = false
                    shuttingDown = true
                    stopSelf()
                    return START_NOT_STICKY
                }
                VoiceStartupTrace.mark(VoiceStartupTrace.Stage.FOREGROUND_READY)
                // No intentional cold-start delay; native model loading is measured separately.
                scheduleListen(0L)
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false)
        io.jarvis.mobile.ui.RuntimePresentation.tts(false)
        hearingEpoch += 1
        hearingDeferredSpeech = null
        hearingCapture.close()
        VoiceClarificationShadow.reset()
        shuttingDown = true
        cancelTrackedTasks()
        commandGeneration.incrementAndGet()
        running = false
        interruptActiveCommand()
        running = false
        serviceRunning = false
        ConfirmationTicketGate.discard(pendingConfirmationTicket)
        pendingConfirmationTicket = null
        pendingConfirmation = null
        awaitingCommand = false
        commandDeadlineMs = 0L
        pendingSpeech = null
        activeUtteranceId = null
        speechGeneration.incrementAndGet()
        speechIdleChecks = 0
        mainHandler.removeCallbacksAndMessages(null)
        if (::recognizer.isInitialized) {
            runCatching { recognizer.cancel() }
            recognizer.destroy()
        }
        io.jarvis.mobile.ui.RuntimePresentation.tts(false)
        tts.stop()
        tts.shutdown()
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        // TTS initialization may finish after STOP/onDestroy; do not revive it.
        if (shuttingDown) return
        ttsInitializationFailed = status != TextToSpeech.SUCCESS
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts.language = Locale("ru", "RU")
            pendingSpeech?.also {
                pendingSpeech = null
                speak(it)
            }
        } else {
            ttsReady = false
            pendingSpeech = null
            updateNotification("Озвучивание недоступно; продолжаю слушать")
            scheduleListen(500L)
        }
    }

    override fun onReadyForSpeech(params: android.os.Bundle?) {
        if (!running || !recognitionActive || microphoneMuted()) return
        VoiceStartupTrace.mark(VoiceStartupTrace.Stage.SYSTEM_READY)
        io.jarvis.mobile.ui.RuntimePresentation.listening()
        updateNotification(
            if (processing.get()) "Слушаю «Стоп» или «" + wakeLabel() + "»"
            else "Слушаю «" + wakeLabel() + "»"
        )
    }

    override fun onBeginningOfSpeech() {
        if (!running || !recognitionActive || microphoneMuted()) return
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(true)
        updateNotification("Слышу речь…")
    }

    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() {
        if (!running || !recognitionActive || microphoneMuted()) return
        io.jarvis.mobile.ui.RuntimePresentation.recognizing()
        updateNotification("Распознаю…")
    }

    override fun onError(error: Int) {
        // A cancelled recognizer can deliver a late callback: do not count
        // it as a new recognition error or a new task event.
        if (!recognitionActive || !running || microphoneMuted()) {
            return
        }
        recognitionActive = false
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false)
        diagnostics.recordVoiceError(error)
        VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.STT_ERROR, code = error)
        if (error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS) {
            recognitionCooldownUntilMs = SystemClock.elapsedRealtime() + 5_000L
        }

        if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            updateNotification("Ошибка распознавания: $error")
        }

        if (
            usingOnDeviceRecognizer &&
            Build.VERSION.SDK_INT >= 31 &&
            (
                error ==
                    SpeechRecognizer
                        .ERROR_LANGUAGE_NOT_SUPPORTED ||
                error ==
                    SpeechRecognizer
                        .ERROR_LANGUAGE_UNAVAILABLE
                )
        ) {
            switchToSystemRecognizer()
            return
        }

        if (
            error ==
            SpeechRecognizer
                .ERROR_INSUFFICIENT_PERMISSIONS
        ) {
            updateNotification(
                "Нет разрешения на микрофон"
            )
            return
        }

        if (processing.get()) {
            scheduleListen(750L)
            return
        }

        val delay = when (error) {
            SpeechRecognizer
                .ERROR_RECOGNIZER_BUSY ->
                1_200L

            SpeechRecognizer.ERROR_NO_MATCH -> {
                // A miss while the explicit post-wake command window is still
                // open must not silently cancel that window. Keep listening
                // until the original deadline; outside it, retain bounded
                // backoff so the recognizer cannot spin.
                val commandWindowOpen =
                    awaitingCommand &&
                        SystemClock.elapsedRealtime() <= commandDeadlineMs
                if (commandWindowOpen) {
                    consecutiveNoMatch = 0
                    350L
                } else {
                    awaitingCommand = false
                    commandDeadlineMs = 0L
                    consecutiveNoMatch =
                        (consecutiveNoMatch + 1).coerceAtMost(3)
                    when (consecutiveNoMatch) {
                        1 -> 750L
                        2 -> 1_500L
                        else -> 2_500L
                    }
                }
            }

            SpeechRecognizer
                .ERROR_SPEECH_TIMEOUT -> {
                val commandWindowOpen =
                    awaitingCommand &&
                        SystemClock.elapsedRealtime() <= commandDeadlineMs
                if (commandWindowOpen) {
                    350L
                } else {
                    awaitingCommand = false
                    commandDeadlineMs = 0L
                    500L
                }
            }

            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ->
                5_000L

            else ->
                1_000L
        }

        scheduleListen(delay)
    }

    override fun onPartialResults(partialResults: android.os.Bundle?) = Unit
    override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit

    override fun onResults(results: android.os.Bundle?) {
        if (!recognitionActive || !running || microphoneMuted()) return
        recognitionActive = false
        mainHandler.removeCallbacks(listenRunnable)

        val hypotheses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        VoiceDiagnosticSession.recordSpeech(
            source = VoiceDiagnosticSession.Source.FOREGROUND,
            hypotheses = hypotheses?.toList().orEmpty(),
            scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES),
            onDevice = deliveringLocalHearing || usingOnDeviceRecognizer
        )
        val text = hypotheses?.firstOrNull()?.trim().orEmpty()
        // A STOP in the highest-ranked result always wins. Lower-ranked
        // results can only provide a wake-only prompt, never an action.
        val stopRequested = VoiceStopPhrases.matches(text, selectedWakeName())
        val alternateWake = if (!stopRequested && !awaitingCommand &&
            pendingConfirmation == null && !processing.get()) {
            VoiceWakePhrase.wakeOnlyAlternative(hypotheses?.toList().orEmpty(), selectedWakeName())
        } else null
        val recognizedText = alternateWake ?: text

        if (recognizedText.isBlank()) {
            VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.STT_EMPTY)
            scheduleListen(750L)
            return
        }

        consecutiveNoMatch = 0
        diagnostics.recordVoiceSuccess()
        VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.STT_RESULT)
        io.jarvis.mobile.ui.RuntimePresentation.recognized(recognizedText)
        if (stopRequested) {
            VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.STOP_PHRASE)
            cancelCurrentCommand()
        } else if (processing.get()) {
            VoiceDiagnosticSession.recordStage(VoiceDiagnosticSession.Stage.BUSY_DROPPED)
            VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.BUSY, VoiceTaskTrace.Evidence.BLOCKED)
            scheduleListen(350L)
        } else {
            handleRecognizedText(recognizedText)
        }
    }

    private fun handleRecognizedText(raw: String) {
        val normalized =
            raw.lowercase(Locale.ROOT).trim()
        val pending = pendingConfirmation

        if (awaitingCommand) {
            val stillValid =
                SystemClock.elapsedRealtime() <=
                    commandDeadlineMs

            awaitingCommand = false
            commandDeadlineMs = 0L

            if (stillValid && raw.isNotBlank()) {
                VoiceDiagnosticSession.recordStage(VoiceDiagnosticSession.Stage.WAKE_WINDOW)
                VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.WAKE_WINDOW)
                val followUp = VoiceWakePhrase.commandWithinWakeWindow(raw, selectedWakeName())
                if (followUp.isBlank()) {
                    // Repeated "Джарвис" must never become an empty cloud task.
                    VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.WAKE_ONLY)
                    awaitingCommand = true
                    commandDeadlineMs = SystemClock.elapsedRealtime() + COMMAND_WINDOW_MS
                    speak("Слушаю")
                    return
                }
                executeCommand(followUp)
                return
            }
        }

        if (pending != null && normalized in CONFIRM_WORDS) {
            val confirmationTraceId = VoiceTaskTrace.begin()
            val evidenceTaskId = pendingTaskId ?: confirmationTraceId
            TaskEvidenceLedger.begin(evidenceTaskId)
            if (!AgentExecutionGate.tryAcquire()) {
                VoiceTaskTrace.note(confirmationTraceId, VoiceTaskTrace.Event.BUSY, VoiceTaskTrace.Evidence.BLOCKED)
                speak("Предыдущая команда ещё выполняется")
                return
            }

            val confirmationTicket = pendingConfirmationTicket
            if (confirmationTicket == null || !ConfirmationTicketGate.consume(confirmationTicket, pending)) {
                VoiceTaskTrace.note(
                    confirmationTraceId, VoiceTaskTrace.Event.CONFIRMATION_CANCELLED,
                    VoiceTaskTrace.Evidence.CANCELLED
                )
                pendingTaskId?.let(TaskEvidenceLedger::cancelled)
                ConfirmationTicketGate.discard(pendingConfirmationTicket)
                pendingConfirmationTicket = null
                pendingConfirmation = null
                pendingTaskId = null
                AgentExecutionGate.release()
                speak("Подтверждение устарело или отменено. Повтори запрос.")
                return
            }
            VoiceTaskTrace.note(confirmationTraceId, VoiceTaskTrace.Event.CONFIRMATION_ACCEPTED)
            pendingConfirmationTicket = null
            pendingConfirmation = null
            pendingTaskId = null
            activeTaskId = evidenceTaskId
            processing.set(true)
            stopListening()
            updateNotification("Выполняю подтверждённое действие…")
            val generation = commandGeneration.incrementAndGet()
            // Keep the accepted action bound to its issuing command, even if STOP races.
            val cancellationEpoch = confirmationTicket.cancellationEpoch
            val commandIsActive = {
                running &&
                    commandGeneration.get() == generation &&
                    AgentCommandCancellation.isActive(cancellationEpoch)
            }
            scheduleListen(150L)
            val worker = Thread {
                try {
                    // Voice in local-only Lab must not consult an OpenAI session
                    // merely to dispatch an already confirmed local hypothesis.
                    val localLabConfirmation =
                        io.jarvis.mobile.BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab" &&
                            isVoiceLocalOnly()
                    val activeSession = if (localLabConfirmation) null else
                        auth.existingSession()?.also { session = it }
                    if (activeSession == null && !localLabConfirmation) {
                        session = null
                    }
                    // LOCAL_APP authority depends on Android native gates, not
                    // on the existence of an OpenAI session. Stable modes still
                    // require their owner-bound session inside OwnerGate.
                    val allowConfirmedAction = ownerGate.canExecuteAndroidActions(activeSession)
                    if (!commandIsActive()) {
                        return@Thread
                    }
                    val result = AgentRuntime.confirm(
                        orchestrator = orchestrator,
                        action = pending,
                        allowAndroidActions = allowConfirmedAction,
                        confirmationTicket = confirmationTicket
                    )
                    val verdict = CompletionVerifier.local(
                        pending, result, "Действие выполнено и подтверждено."
                    )
                    VoiceTaskTrace.note(
                        confirmationTraceId,
                        VoiceTaskTrace.Event.ACTION_RETURNED,
                        verdict.evidence
                    )
                    TaskEvidenceLedger.localResult(evidenceTaskId, pending, result)
                    if (!commandIsActive()) {
                        return@Thread
                    }
                    speakIfActive(verdict.reply, commandIsActive)
                } catch (error: Throwable) {
                    // Unexpected execution failures must not crash the Android process.
                    // STOP/cancellation is not a command failure and must stay silent.
                    if (commandIsActive()) {
                        runCatching {
                            diagnostics.recordAgentFailure(
                                RuntimeDiagnostics.AgentFailureStage.VOICE, error, confirmationTraceId
                            )
                        }
                        VoiceTaskTrace.note(
                            confirmationTraceId, VoiceTaskTrace.Event.WORKER_FAILED, VoiceTaskTrace.Evidence.FAILED
                        )
                        TaskEvidenceLedger.failed(evidenceTaskId)
                        speakIfActive("Не удалось выполнить подтверждённое действие", commandIsActive)
                    }
                } finally {
                    if (!commandIsActive()) TaskEvidenceLedger.cancelled(evidenceTaskId)
                    if (activeTaskId == evidenceTaskId) activeTaskId = null
                    processing.set(false)
                    AgentExecutionGate.release()
                    if (commandWorker === Thread.currentThread()) commandWorker = null
                    if (running) {
                        mainHandler.post { scheduleListen(250L) }
                    }
                }
            }
            commandWorker = worker
            worker.start()
            return
        }

        if (pending != null && normalized in CANCEL_WORDS) {
            VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.CONFIRMATION_CANCELLED, VoiceTaskTrace.Evidence.CANCELLED)
            pendingTaskId?.let(TaskEvidenceLedger::cancelled)
            pendingTaskId = null
            ConfirmationTicketGate.discard(pendingConfirmationTicket)
            pendingConfirmationTicket = null
            pendingConfirmation = null
            speak("Отменено")
            return
        }

        if (pending != null) {
            val replacementCommand = VoiceWakePhrase.commandAfterWake(raw, selectedWakeName())
            if (replacementCommand == null) {
                VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.WAKE_MISSING)
                scheduleListen(350L)
                return
            }
            pendingTaskId?.let(TaskEvidenceLedger::cancelled)
            pendingTaskId = null
            ConfirmationTicketGate.discard(pendingConfirmationTicket)
            pendingConfirmationTicket = null
            pendingConfirmation = null
            if (replacementCommand.isBlank()) {
                VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.WAKE_ONLY)
                awaitingCommand = true
                commandDeadlineMs =
                    SystemClock.elapsedRealtime() +
                        COMMAND_WINDOW_MS
                speak("Слушаю")
                return
            }
            executeCommand(replacementCommand)
            return
        }

        val command = VoiceWakePhrase.commandAfterWake(raw, selectedWakeName()) ?: run {
            VoiceDiagnosticSession.recordStage(VoiceDiagnosticSession.Stage.WAKE_MISSING)
            VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.WAKE_MISSING)
            scheduleListen(350L)
            return
        }

        if (command.isBlank()) {
            VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.WAKE_ONLY)
            awaitingCommand = true
            commandDeadlineMs =
                SystemClock.elapsedRealtime() +
                    COMMAND_WINDOW_MS
            speak("Слушаю")
            return
        }

        VoiceDiagnosticSession.recordStage(VoiceDiagnosticSession.Stage.WAKE_FOUND)
        executeCommand(command)
    }


    private fun interruptActiveCommand() {
        commandWorker?.let { worker ->
            openAiClient.cancelRequestsFor(worker)
            auth.cancelRequestsFor(worker)
        }
    }

    private fun cancelTrackedTasks() {
        activeTaskId?.let(TaskEvidenceLedger::cancelled)
        pendingTaskId?.let(TaskEvidenceLedger::cancelled)
        activeTaskId = null
        pendingTaskId = null
    }

    private fun cancelCurrentCommand() {
        io.jarvis.mobile.ui.RuntimePresentation.stop()
        io.jarvis.mobile.accessibility.JarvisAccessibilityService.instance?.clearGestureIndicator()
        hearingEpoch += 1
        hearingDeferredSpeech = null
        hearingCapture.cancel()
        cancelTrackedTasks()
        VoiceTaskTrace.note(0L, VoiceTaskTrace.Event.CANCELLED, VoiceTaskTrace.Evidence.CANCELLED)
        AgentCommandCancellation.cancel()
        VoiceClarificationShadow.reset()
        commandGeneration.incrementAndGet()
        interruptActiveCommand()
        ConfirmationTicketGate.discard(pendingConfirmationTicket)
        pendingConfirmationTicket = null
        pendingConfirmation = null
        awaitingCommand = false
        commandDeadlineMs = 0L
        pendingSpeech = null
        activeUtteranceId = null
        speechIdleChecks = 0
        mainHandler.removeCallbacks(speechWatchdog)
        mainHandler.post {
            if (!running) return@post
            io.jarvis.mobile.ui.RuntimePresentation.tts(false)
            runCatching { tts.stop() }
            updateNotification("Команда отменена")
            // Cancellation invalidates the current work immediately, but
            // its worker still owns the execution gate until it exits.
            // Resume recognition even while that worker is finishing so
            // the listener does not stay silent after a cancel phrase.
            scheduleListen(250L)
        }
    }

    /** Lab-only guard: unmatched voice commands must not spend OpenAI quota. */
    private fun isVoiceLocalOnly(): Boolean =
        io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") &&
            getSharedPreferences("hearing", MODE_PRIVATE).getBoolean("local_only", false)

    private fun executeCommand(command: String) {
        // Starting another request invalidates any ticket left in the text UI.
        ConfirmationTicketGate.invalidateAll()
        val traceId = VoiceTaskTrace.begin()
        TaskEvidenceLedger.begin(traceId)
        // Resolve the local fast-path before touching the saved OpenAI session.
        // Local phone commands must remain responsive even when the session is
        // expired or the device is completely offline.
        // The shadow cannot select or bypass the existing command route.
        val shadowMeaning = runCatching {
            VoiceClarificationShadow.observeAccepted(command, "voice:$traceId", SystemClock.elapsedRealtime())
        }.getOrNull()
        val localMatch = AgentRuntime.matchLocal(command, observeShadow = shadowMeaning == null)
        // Resolve expensive neural inference only on the existing voice worker.
        // An unmatched local-only utterance may request an explicit-confirmation
        // candidate; it must never become direct model-authorized dispatch.
        val voiceReviewStamp = if (localMatch == null && isVoiceLocalOnly())
            io.jarvis.mobile.localbrain.LocalBrainFeature.voiceReviewStamp() else null
        val deferredLocalReview = voiceReviewStamp != null
        if (!deferredLocalReview) {
            VoiceDiagnosticSession.recordRoute(traceId, command, localMatch != null)
            VoiceTaskTrace.note(
                traceId,
                if (localMatch == null) VoiceTaskTrace.Event.ROUTE_CLOUD else VoiceTaskTrace.Event.ROUTE_LOCAL
            )
            TaskEvidenceLedger.route(traceId,
                if (localMatch == null) TaskEvidenceLedger.Route.CLOUD else TaskEvidenceLedger.Route.LOCAL)
        }

        // Reject unknown phrases before account/model refresh or cloud planning.
        // Never guess an action from noisy offline ASR hypotheses.
        if (localMatch == null && isVoiceLocalOnly()) {
            if (!deferredLocalReview) {
                VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.CLOUD_DISABLED, VoiceTaskTrace.Evidence.BLOCKED)
                TaskEvidenceLedger.blocked(traceId)
                io.jarvis.mobile.ui.RuntimePresentation.error("Облачные команды отключены")
                speak("Это не локальная команда. Облачный запрос отключён.")
                return
            }
        }

        // Lab review/confirmed actions are independent of cloud authentication.
        val localLab = (localMatch != null || deferredLocalReview) &&
            io.jarvis.mobile.BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab"
        val current = if (localLab) null else
            auth.existingSession()
                ?.also { session = it }
                ?: run {
                    session = null
                    VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.AUTH_MISSING, VoiceTaskTrace.Evidence.BLOCKED)
                    TaskEvidenceLedger.blocked(traceId)
                    speak("Сначала войди в ChatGPT в приложении")
                    return
                }

        runCatching { ownerGate.requireAssistantAccess(current) }
            .onFailure {
                VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.OWNER_DENIED, VoiceTaskTrace.Evidence.BLOCKED)
                TaskEvidenceLedger.blocked(traceId)
                speak("Голосовой агент пока не активирован для этого устройства")
                return
            }

        if (!AgentExecutionGate.tryAcquire()) {
            VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.BUSY, VoiceTaskTrace.Evidence.BLOCKED)
            TaskEvidenceLedger.blocked(traceId)
            speak("Предыдущая команда ещё выполняется")
            return
        }

        activeTaskId = traceId
        processing.set(true)
        stopListening()
        updateNotification("Выполняю: " + command.take(60))
        val generation = commandGeneration.incrementAndGet()
        val cancellationEpoch = AgentCommandCancellation.snapshot()
        val commandIsActive = {
            running &&
                commandGeneration.get() == generation &&
                AgentCommandCancellation.isActive(cancellationEpoch)
        }
        scheduleListen(350L)

        val worker = Thread {
            try {
                val fresh = current

                if (localMatch != null) {
                    if (!commandIsActive()) {
                        return@Thread
                    }
                    TaskEvidenceLedger.meaningOrigin(traceId, TaskEvidenceLedger.MeaningOrigin.LOCAL_RULE)
                    val localDiagnosticType = when (val action = localMatch.action) {
                        is Action.SetFlashlight -> "SetFlashlight(enabled=${action.enabled})"
                        else -> action.javaClass.simpleName
                    }
                    VoiceDiagnosticSession.recordStage(
                        VoiceDiagnosticSession.Stage.ACTION_DISPATCH,
                        "task=$traceId action=$localDiagnosticType route=LOCAL"
                    )
                    val localOutcome = AgentRuntime.executeLocal(
                        orchestrator = orchestrator,
                        diagnosticVoiceTaskId = traceId,
                        store = conversationStore,
                        command = command,
                        match = localMatch,
                        allowAndroidActions = ownerGate.canExecuteAndroidActions(fresh),
                        shouldContinue = commandIsActive
                    )
                    VoiceDiagnosticSession.recordStage(
                        VoiceDiagnosticSession.Stage.ACTION_RESULT,
                        "task=$traceId action=$localDiagnosticType evidence=${localOutcome.evidence.name}"
                    )
                    VoiceTaskTrace.note(
                        traceId,
                        VoiceTaskTrace.Event.ACTION_RETURNED,
                        localOutcome.evidence
                    )
                    TaskEvidenceLedger.localResult(traceId, localMatch.action, localOutcome.result)
                    val reply = localOutcome.reply
                    if (!commandIsActive()) return@Thread
                    speakIfActive(reply, commandIsActive)
                    return@Thread
                }

                if (deferredLocalReview) {
                    // Only the current task may accept a neural proposal. The
                    // cognitive review reads real torch state; neither that
                    // review nor a learned class is Android execution authority.
                    val review = io.jarvis.mobile.localbrain.LocalBrainFeature.reviewVoiceTorchCandidate(
                        this@VoiceForegroundService, command, traceId, cancellationEpoch, commandIsActive
                    )
                    if (!commandIsActive()) return@Thread
                    // The neural review is LOCAL, including its refusals; it
                    // must not be falsely labelled a cloud request in evidence.
                    VoiceDiagnosticSession.recordRoute(traceId, command, true)
                    VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.ROUTE_LOCAL)
                    TaskEvidenceLedger.route(traceId, TaskEvidenceLedger.Route.LOCAL)
                    if (review == null || voiceReviewStamp == null ||
                        !io.jarvis.mobile.localbrain.LocalBrainFeature.voiceReviewCurrent(voiceReviewStamp)) {
                        VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.PREFLIGHT_BLOCKED,
                            VoiceTaskTrace.Evidence.BLOCKED)
                        TaskEvidenceLedger.blocked(traceId)
                        speakIfActive("Локальная модель не смогла безопасно проверить запрос. Действие не выполнено.",
                            commandIsActive)
                        return@Thread
                    }
                    TaskEvidenceLedger.meaningOrigin(traceId, TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)
                    if (review is io.jarvis.mobile.localbrain.LocalBrainFeature.VoiceTorchReview.GoalAlreadyObserved) {
                        // Two independent Android torch samples matched the goal.
                        // No action, approval ticket or action receipt exists.
                        if (!commandIsActive()) return@Thread
                        TaskEvidenceLedger.goalObserved(traceId)
                        VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.GOAL_OBSERVED,
                            VoiceTaskTrace.Evidence.STATE_CONFIRMED)
                        speakIfActive(if (review.enabled) "Фонарик уже включён." else "Фонарик уже выключен.",
                            commandIsActive)
                        return@Thread
                    }
                    val proposed = (review as io.jarvis.mobile.localbrain.LocalBrainFeature.VoiceTorchReview.RequiresConfirmation).action
                    val binding = runCatching {
                        io.jarvis.mobile.agent.AndroidOperationAuthority.snapshot(this@VoiceForegroundService, proposed)
                    }.getOrNull()
                    if (!commandIsActive()) return@Thread
                    if (binding == null ||
                        !io.jarvis.mobile.localbrain.LocalBrainFeature.voiceReviewCurrent(voiceReviewStamp)) {
                        VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.PREFLIGHT_BLOCKED, VoiceTaskTrace.Evidence.BLOCKED)
                        TaskEvidenceLedger.blocked(traceId)
                        speakIfActive("Проверка безопасности не позволила подготовить действие.", commandIsActive)
                        return@Thread
                    }
                    val prompt = if (proposed.enabled) "Подтвердить включение фонарика"
                        else "Подтвердить выключение фонарика"
                    val ticket = ConfirmationTicketGate.issue(proposed, cancellationEpoch, prompt, binding)
                    if (ticket == null || !commandIsActive() ||
                        !io.jarvis.mobile.localbrain.LocalBrainFeature.voiceReviewCurrent(voiceReviewStamp)) {
                        ConfirmationTicketGate.discard(ticket)
                        if (commandIsActive()) {
                            TaskEvidenceLedger.blocked(traceId)
                            speakIfActive("Контекст изменился до подтверждения. Повтори запрос.", commandIsActive)
                        }
                        return@Thread
                    }
                    pendingConfirmationTicket = ticket
                    pendingConfirmation = proposed
                    pendingTaskId = traceId
                    TaskEvidenceLedger.pendingConfirmation(traceId)
                    VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.CONFIRMATION_REQUIRED)
                    speakIfActive("Локальная модель предлагает " +
                        (if (proposed.enabled) "включить" else "выключить") +
                        " фонарик. Подтвердить?", commandIsActive)
                    return@Thread
                }

                val cloudSession = fresh ?: return@Thread
                val model = selectedModel ?: loadModelBlocking(cloudSession)
                if (model == null) {
                    VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.MODEL_UNAVAILABLE, VoiceTaskTrace.Evidence.BLOCKED)
                    TaskEvidenceLedger.blocked(traceId)
                    speakIfActive("Не удалось выбрать модель", commandIsActive)
                    return@Thread
                }

                val outcome = AgentRuntime.plan(
                    orchestrator = orchestrator,
                    store = conversationStore,
                    session = cloudSession,
                    model = model,
                    command = command,
                    allowAndroidActions = ownerGate.canExecuteAndroidActions(fresh),
                    shouldContinue = commandIsActive,
                    diagnosticVoiceTaskId = traceId
                )

                if (!commandIsActive()) {
                    return@Thread
                }

                val preflightDenied = outcome.operationPreflightDenied
                VoiceTaskTrace.note(
                    traceId,
                    if (preflightDenied != null) VoiceTaskTrace.Event.PREFLIGHT_BLOCKED
                    else VoiceTaskTrace.Event.MODEL_RETURNED,
                    if (preflightDenied != null) VoiceTaskTrace.Evidence.BLOCKED
                    else VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED,
                    code = preflightDenied?.traceCode ?: 0
                )
                ConfirmationTicketGate.discard(pendingConfirmationTicket)
                pendingConfirmationTicket = outcome.pendingConfirmation
                    ?.let { ConfirmationTicketGate.issue(it, cancellationEpoch, outcome.confirmationText, outcome.operationBinding) }
                if (outcome.pendingConfirmation != null && pendingConfirmationTicket == null) {
                    TaskEvidenceLedger.cancelled(traceId)
                    speakIfActive("Контекст изменился до подтверждения. Повтори запрос.",commandIsActive)
                    return@Thread
                }
                pendingConfirmation = outcome.pendingConfirmation
                if (outcome.pendingConfirmation != null) {
                    TaskEvidenceLedger.pendingConfirmation(traceId)
                    pendingTaskId = traceId
                    VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.CONFIRMATION_REQUIRED)
                } else if (preflightDenied != null) {
                    TaskEvidenceLedger.blocked(traceId)
                } else {
                    TaskEvidenceLedger.modelReturned(traceId)
                }

                val confirmation = outcome.confirmationText
                val reply = when {
                    outcome.pendingConfirmation != null && !confirmation.isNullOrBlank() -> {
                        val prefix = outcome.reply.takeIf { it.isNotBlank() }?.plus(". ").orEmpty()
                        prefix + confirmation + ". Подтвердить?"
                    }
                    outcome.reply.isNotBlank() -> outcome.reply
                    else -> "Ответ пустой. Выполнение команды не подтверждено."
                }
                speakIfActive(reply, commandIsActive)
            } catch (error: Throwable) {
                runCatching {
                    diagnostics.recordAgentFailure(RuntimeDiagnostics.AgentFailureStage.VOICE, error, traceId)
                }
                VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.WORKER_FAILED, VoiceTaskTrace.Evidence.FAILED)
                TaskEvidenceLedger.failed(traceId)
                if (!commandIsActive()) {
                    return@Thread
                }
                val message = when (error) {
                    is io.jarvis.mobile.openai.ReauthRequiredException ->
                        "Требуется ручной вход в ChatGPT"
                    is io.jarvis.mobile.openai.NetworkUnavailableException ->
                        "Нет подключения к интернету"
                    else -> "Не удалось выполнить команду"
                }
                io.jarvis.mobile.ui.RuntimePresentation.error(message)
                speakIfActive(message, commandIsActive)
            } finally {
                if (!commandIsActive()) {
                    VoiceTaskTrace.note(traceId, VoiceTaskTrace.Event.STALE_DISCARDED, VoiceTaskTrace.Evidence.CANCELLED)
                    TaskEvidenceLedger.cancelled(traceId)
                }
                if (activeTaskId == traceId) activeTaskId = null
                processing.set(false)
                AgentExecutionGate.release()
                if (commandWorker === Thread.currentThread()) commandWorker = null
                if (running) {
                    // Do not restart recognition over a queued or active TTS reply.
                    // Its completion callback owns the post-speech restart.
                    mainHandler.post {
                        if (activeUtteranceId == null && pendingSpeech == null) {
                            scheduleListen(250L)
                        }
                    }
                }
            }
        }
        commandWorker = worker
        worker.start()
    }

    private fun loadModelIfPossible() {
        val current = session ?: return
        Thread {
            selectedModel = runCatching {
                chooseAvailableModel(current)
            }.getOrNull()
        }.start()
    }

    private fun loadModelBlocking(current: OpenAiSession): String? {
        val existing = selectedModel
        if (!existing.isNullOrBlank()) return existing

        val loaded = chooseAvailableModel(current)

        selectedModel = loaded
        return loaded
    }

    private fun chooseAvailableModel(current: OpenAiSession): String? {
        val models = openAiClient.listModels(current)
        if (models.isEmpty()) {
            modelPreference.set(null)
            return null
        }

        val saved = modelPreference.get()
        val picked = models.firstOrNull { it.first == saved } ?: models.first()
        modelPreference.set(picked.first)
        return picked.first
    }

    private fun ensureRecognizer() {
        if (!::recognizer.isInitialized) {
            recognizer = createRecognizer().apply {
                setRecognitionListener(this@VoiceForegroundService)
            }
        }
    }

    private fun createRecognizer(): SpeechRecognizer {
        val useOnDevice =
            Build.VERSION.SDK_INT >= 31 &&
                SpeechRecognizer
                    .isOnDeviceRecognitionAvailable(
                        this
                    )

        usingOnDeviceRecognizer =
            useOnDevice

        return if (useOnDevice) {
            SpeechRecognizer
                .createOnDeviceSpeechRecognizer(
                    this
                )
        } else {
            SpeechRecognizer
                .createSpeechRecognizer(this)
        }
    }

    private fun switchToSystemRecognizer() {
        if (::recognizer.isInitialized) {
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }

        usingOnDeviceRecognizer = false

        recognizer =
            SpeechRecognizer
                .createSpeechRecognizer(this)
                .apply {
                    setRecognitionListener(
                        this@VoiceForegroundService
                    )
                }

        updateNotification(
            "Локальный русский STT недоступен; " +
                "использую системный"
        )
        scheduleListen(600L)
    }

    private fun listenNow() {
        if (microphoneMuted()) { stopListening(); return }
        // Do not let Jarvis feed its own TTS reply back into SpeechRecognizer.
        // Processing may still keep the recognizer active so an explicit stop
        // command can interrupt a long-running agent task.
        if (
            !running ||
            recognitionActive ||
            activeUtteranceId != null
        ) {
            return
        }
        if (io.jarvis.mobile.hearing.PcmCapture.anyBusy() || hearingCapture.isBusy()) {
            scheduleListen(100L); return
        }
        hearingDeferredSpeech?.let {
            hearingDeferredSpeech = null
            if (AgentCommandCancellation.isActive(hearingDeferredEpoch)) speak(it) else scheduleListen(100L)
            return
        }
        val hearingPrefs = getSharedPreferences("hearing", MODE_PRIVATE)
        val localEnabled = io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") &&
            hearingPrefs.getBoolean("local_enabled", false)
        if (localEnabled && !hearingFailed) {
            val epoch = hearingEpoch
            val commandEpoch = AgentCommandCancellation.snapshot()
            updateNotification("Подготавливаю локальный слух: русский")
            activeHearingUiEpoch = epoch
            VoiceStartupTrace.mark(VoiceStartupTrace.Stage.LISTEN_REQUESTED)
            val started = hearingCapture.start { result ->
                mainHandler.post {
                    if (!running || shuttingDown || microphoneMuted() || hearingEpoch != epoch) return@post
                    if (!AgentCommandCancellation.isActive(commandEpoch)) {
                        hearingDeferredSpeech = null
                        scheduleListen(100L)
                        return@post
                    }
                    hearingPrefs.edit()
                        .putInt("last_samples", result.samples)
                        .putLong("last_load_ms", result.loadMs)
                        .putLong("last_decode_ms", result.decodeMs)
                        .putBoolean("last_error", result.error)
                        .putInt("turns", hearingPrefs.getInt("turns", 0) + 1)
                        .putInt("errors", hearingPrefs.getInt("errors", 0) + if(result.error) 1 else 0)
                        .putLong("java_heap_bytes", Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())
                        .putLong("native_heap_bytes", android.os.Debug.getNativeHeapAllocatedSize()).apply()
                    if (result.error) hearingFailed = true
                    val deferred = hearingDeferredSpeech
                    hearingDeferredSpeech = null
                    when {
                        deferred != null && AgentCommandCancellation.isActive(hearingDeferredEpoch) -> speak(deferred)
                        !result.cancelled && !result.error && result.text.isNotBlank() -> {
                            // Same final-result route: STOP, wake, confirmations, OwnerGate and router.
                            recognitionActive = true
                            deliveringLocalHearing = true
                            try {
                                onResults(android.os.Bundle().apply {
                                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(result.text))
                                })
                            } finally { deliveringLocalHearing = false }
                        }
                        else -> scheduleListen(if(result.error) 750L else 100L)
                    }
                }
            }
            if (started) return
            scheduleListen(100L)
            return
        }
        if (localEnabled && hearingFailed && !hearingPrefs.getBoolean("system_fallback", true)) {
            updateNotification("Локальный слух недоступен; резервный STT отключён. Перезапустите голосовой режим")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Распознавание речи недоступно")
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(
                RecognizerIntent.EXTRA_PARTIAL_RESULTS,
                false
            )
            putExtra(
                RecognizerIntent.EXTRA_MAX_RESULTS,
                3
            )
            putExtra(
                RecognizerIntent.EXTRA_PREFER_OFFLINE,
                true
            )
        }

        runCatching {
            ensureRecognizer()
            VoiceStartupTrace.mark(VoiceStartupTrace.Stage.LISTEN_REQUESTED)
            recognitionActive = true
            recognizer.startListening(intent)
        }.onFailure {
            recognitionActive = false
            diagnostics.recordVoiceError(SpeechRecognizer.ERROR_CLIENT)
            updateNotification("Ошибка распознавания: ${SpeechRecognizer.ERROR_CLIENT}")
            scheduleListen(1_000L)
        }
    }

    private fun stopListening() {
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false)
        hearingEpoch += 1
        hearingCapture.cancel()
        recognitionActive = false
        mainHandler.removeCallbacks(listenRunnable)
        if (::recognizer.isInitialized) runCatching { recognizer.cancel() }
    }

    private fun scheduleListen(delayMs: Long) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { scheduleListen(delayMs) }
            return
        }
        if (!running || microphoneMuted()) return
        // TTS and recognition must not overlap. The matching TTS callback
        // schedules the next recognition attempt after speech has finished.
        if (activeUtteranceId != null || pendingSpeech != null) return
        val cooldownRemaining =
            (recognitionCooldownUntilMs - SystemClock.elapsedRealtime())
                .coerceAtLeast(0L)
        mainHandler.removeCallbacks(listenRunnable)
        mainHandler.postDelayed(listenRunnable, maxOf(delayMs, cooldownRemaining))
    }

    private fun speakIfActive(
        text: String,
        isActive: () -> Boolean
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                if (isActive()) speak(text)
            }
            return
        }
        if (isActive()) speak(text)
    }

    private fun speak(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) {
            scheduleListen(300L)
            return
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { speak(clean) }
            return
        }

        if (io.jarvis.mobile.hearing.PcmCapture.anyBusy()) {
            hearingDeferredSpeech = clean
            hearingDeferredEpoch = AgentCommandCancellation.snapshot()
            hearingCapture.cancel()
            scheduleListen(100L)
            return
        }
        stopListening()
        updateNotification(clean.take(80))

        if (!ttsReady) {
            if (ttsInitializationFailed) {
                // Initialization already ended: no callback can drain a queued reply.
                scheduleListen(500L)
            } else {
                pendingSpeech = clean
            }
            return
        }

        val utteranceId =
            "jarvis_voice_service_reply_" +
                speechGeneration.incrementAndGet()
        io.jarvis.mobile.ui.RuntimePresentation.tts(false)
        activeUtteranceId = utteranceId
        speechIdleChecks = 0
        mainHandler.removeCallbacks(speechWatchdog)
        val result = tts.speak(
            clean,
            TextToSpeech.QUEUE_FLUSH,
            null,
            utteranceId
        )
        if (result == TextToSpeech.ERROR) {
            finishActiveReply(utteranceId, 700L)
        } else {
            // An accepted speak call is not proof that Android will deliver
            // its completion callback. The watchdog checks actual TTS state.
            mainHandler.postDelayed(speechWatchdog, 5_000L)
        }
    }

    private fun startAsForeground(status: String) {
        val notification = buildNotification(status)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(status: String) {
        // Android may deliver callbacks after STOP; never repost a stopped service notification.
        if (!running) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(status))
    }

    private fun buildNotification(status: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, VoiceForegroundService::class.java).setAction(ACTION_CANCEL_COMMAND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VoiceForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis Mobile · Voice mode")
            .setContentText(status)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Отменить команду",
                    cancelIntent
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Остановить",
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Jarvis voice mode",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Foreground microphone session for Jarvis Mobile"
                setShowBadge(false)
            }
        )
    }

    companion object {
        @Volatile
        var serviceRunning = false
            private set

        const val ACTION_SPEAK = "io.jarvis.mobile.voice.SPEAK"
        const val ACTION_START = "io.jarvis.mobile.voice.START"
        const val ACTION_MICROPHONE_PRIVACY_CHANGED = "io.jarvis.mobile.voice.MICROPHONE_PRIVACY_CHANGED"
        const val ACTION_STOP = "io.jarvis.mobile.voice.STOP"
        const val ACTION_CANCEL_COMMAND = "io.jarvis.mobile.voice.CANCEL_COMMAND"

        private const val CHANNEL_ID = "jarvis_voice_mode"
        private const val NOTIFICATION_ID = 1001
        private const val COMMAND_WINDOW_MS = 10_000L

        private val CONFIRM_WORDS = setOf(
            "подтверждаю",
            "да подтверждаю",
            "да, подтверждаю",
            "подтвердить",
            "confirm"
        )

        private val CANCEL_WORDS = setOf(
            "отмена",
            "отменить",
            "не надо",
            "cancel"
        )
    }
}
