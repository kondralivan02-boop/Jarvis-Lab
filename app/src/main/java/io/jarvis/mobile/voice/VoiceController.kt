package io.jarvis.mobile.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import io.jarvis.mobile.diagnostics.RuntimeDiagnostics
import io.jarvis.mobile.diagnostics.VoiceDiagnosticSession
import java.util.Locale

class VoiceController(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onStatus: (String) -> Unit
) : RecognitionListener, TextToSpeech.OnInitListener {

    private val recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
        setRecognitionListener(this@VoiceController)
    }
    private val tts = TextToSpeech(context, this)
    private val diagnostics = RuntimeDiagnostics(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val retryListening = Runnable { startRecognition() }
    private var recognitionActive = false
    private var consecutiveNoMatch = 0
    @Volatile private var destroyed = false
    private var ttsReady = false
    private var utteranceGeneration = 0L
    private var activeUtterance: String? = null
    private var pendingSpeech: String? = null
    init {
        tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { mainHandler.post {
                if (!destroyed && utteranceId != null && utteranceId == activeUtterance) io.jarvis.mobile.ui.RuntimePresentation.tts(true)
            } }
            override fun onDone(utteranceId: String?) { finish(utteranceId) }
            override fun onError(utteranceId: String?) { finish(utteranceId) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finish(utteranceId) }
            private fun finish(id: String?) { mainHandler.post {
                if (!destroyed && id != null && id == activeUtterance) { activeUtterance = null; io.jarvis.mobile.ui.RuntimePresentation.tts(false) }
            } }
        })
    }

    private fun microphoneMuted(): Boolean =
        context.packageName.endsWith(".lab") &&
            !LabMicrophonePrivacyGate.mayCapture(
                isLab = true,
                muted = context.getSharedPreferences(LabMicrophonePrivacyGate.PREFERENCES, Context.MODE_PRIVATE)
                    .getBoolean(LabMicrophonePrivacyGate.MUTED_KEY, false)
            )

    fun listen() {
        if (microphoneMuted()) { onStatus("Микрофон отключён вручную"); return }
        if (recognitionActive || destroyed) return
        mainHandler.removeCallbacks(retryListening)
        consecutiveNoMatch = 0
        onStatus("Слушаю…")
        io.jarvis.mobile.ui.RuntimePresentation.listening()
        startRecognition()
    }

    private fun startRecognition() {
        if (microphoneMuted() || recognitionActive || destroyed) return
        if (io.jarvis.mobile.hearing.PcmCapture.anyBusy()) {
            onStatus("Микрофон ещё освобождается; повторите запуск")
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        recognitionActive = true
        runCatching { recognizer.startListening(intent) }.onFailure {
            recognitionActive = false
            diagnostics.recordVoiceError(SpeechRecognizer.ERROR_CLIENT)
            onStatus("Ошибка распознавания: ${SpeechRecognizer.ERROR_CLIENT}")
        }
    }

    /** Stop one-shot capture without stopping TTS or agent work. */
    fun stopMicrophoneCapture() {
        if (destroyed) return
        mainHandler.removeCallbacks(retryListening)
        recognitionActive = false
        consecutiveNoMatch = 0
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false)
        runCatching { recognizer.cancel() }
    }

    // Called from MainActivity's UI thread before starting the foreground recognizer.
    fun cancelListening() {
        if (destroyed) return
        mainHandler.removeCallbacks(retryListening)
        recognitionActive = false
        activeUtterance = null
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false)
        io.jarvis.mobile.ui.RuntimePresentation.tts(false)
        consecutiveNoMatch = 0
        runCatching { recognizer.cancel() }
        pendingSpeech = null
        runCatching { tts.stop() }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { speak(clean) }
            return
        }
        if (destroyed) return
        if (VoiceForegroundService.serviceRunning) {
            // Keep one TTS/capture coordinator while voice mode owns the microphone.
            runCatching {
                context.startService(Intent(context, VoiceForegroundService::class.java)
                    .setAction(VoiceForegroundService.ACTION_SPEAK)
                    .putExtra("speech", clean.take(8000))
                    .putExtra("cancellation_epoch", io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()))
            }.onFailure { onStatus("Не удалось передать озвучивание голосовому режиму") }
            return
        }
        if (io.jarvis.mobile.hearing.PcmCapture.anyBusy()) {
            onStatus("Ответ показан в чате; озвучивание пропущено, микрофон освобождается")
            // The reply remains visible in chat; never play it into an active capture.
            return
        }
        if (!ttsReady) {
            pendingSpeech = clean
            return
        }
        activeUtterance = "jarvis_reply_${++utteranceGeneration}"
        if (tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, activeUtterance) == TextToSpeech.ERROR) {
            activeUtterance = null
            io.jarvis.mobile.ui.RuntimePresentation.tts(false)
        }
    }

    fun destroy() {
        destroyed = true
        recognitionActive = false
        pendingSpeech = null
        mainHandler.removeCallbacks(retryListening)
        recognizer.destroy()
        activeUtterance = null
        if (!VoiceForegroundService.serviceRunning) { io.jarvis.mobile.ui.RuntimePresentation.tts(false); io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false) }
        tts.shutdown()
    }

    override fun onInit(status: Int) {
        // Initialization can finish after Activity teardown. Never touch a shut-down TTS.
        if (destroyed) return
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts.language = Locale("ru", "RU")
            pendingSpeech?.also {
                pendingSpeech = null
                speak(it)
            }
        }
    }

    override fun onReadyForSpeech(params: Bundle?) { if (recognitionActive && !destroyed) io.jarvis.mobile.ui.RuntimePresentation.listening() }
    override fun onBeginningOfSpeech() { if (recognitionActive && !destroyed) io.jarvis.mobile.ui.RuntimePresentation.userSpeech(true) }
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() {
        if (recognitionActive && !destroyed) { io.jarvis.mobile.ui.RuntimePresentation.recognizing(); onStatus("Обрабатываю…") }
    }
    override fun onError(error: Int) {
        // Android may deliver an error callback after cancel/destroy.
        if (!recognitionActive || destroyed) return
        recognitionActive = false
        io.jarvis.mobile.ui.RuntimePresentation.userSpeech(false)
        diagnostics.recordVoiceError(error)
        if (error == SpeechRecognizer.ERROR_NO_MATCH) {
            // One-shot dictation must not retry forever when no speech is detected.
            // Three bounded retries are allowed; the fourth NO_MATCH ends the attempt.
            consecutiveNoMatch = (consecutiveNoMatch + 1).coerceAtMost(4)
            mainHandler.removeCallbacks(retryListening)
            if (consecutiveNoMatch >= 4) {
                onStatus("Не расслышала. Нажмите микрофон ещё раз.")
                return
            }
            val delay = when (consecutiveNoMatch) {
                1 -> 750L
                2 -> 1_500L
                else -> 2_500L
            }
            mainHandler.postDelayed(retryListening, delay)
            return
        }
        onStatus("Ошибка распознавания: $error")
    }
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onPartialResults(partialResults: Bundle?) = Unit

    override fun onResults(results: Bundle?) {
        if (!recognitionActive || destroyed || microphoneMuted()) return
        recognitionActive = false
        mainHandler.removeCallbacks(retryListening)
        val hypotheses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        VoiceDiagnosticSession.recordSpeech(
            source = VoiceDiagnosticSession.Source.ONE_SHOT,
            hypotheses = hypotheses?.toList().orEmpty(),
            scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES),
            onDevice = null
        )
        val text = hypotheses?.firstOrNull()?.trim().orEmpty()
        if (text.isBlank()) return
        consecutiveNoMatch = 0
        diagnostics.recordVoiceSuccess()
        io.jarvis.mobile.ui.RuntimePresentation.recognized(text)
        onText(text)
    }
}
