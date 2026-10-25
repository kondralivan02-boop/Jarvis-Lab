package io.jarvis.mobile.lab.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.jarvis.mobile.hearing.AndroidPcmSource
import io.jarvis.mobile.hearing.HearingEngine
import io.jarvis.mobile.hearing.LabHearingBackend
import io.jarvis.mobile.hearing.PcmCapture
import io.jarvis.mobile.voice.LabMicrophonePrivacyGate
import io.jarvis.mobile.voice.VoiceForegroundService

/** Prepared Lab-only opt-in host adapter, deliberately not constructed by Activity/service.
 * The host must own the visible/foreground microphone lifecycle and exclusive legacy
 * voice suspension; mayUseAudio defaults false and must be thread-safe (also checked
 * on the ASR worker). Call stop/close on lifecycle revocation.
 * Responder is advisory text only: no router, Android actions or owner permissions here.
 */
class LabSpeechCycleAdapter(
    context: Context,
    private val responder: SpeechResponder,
    private val enabled: Boolean = false,
    private val mayUseAudio: () -> Boolean = { false },
) : AutoCloseable {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val dispatch = SpeechDispatch { job -> check(handler.post { job() }) { "Main looper unavailable" } }
    @Volatile private var closed = false
    @Volatile private var coordinator: SpeechCoordinator? = null

    private fun permitted(): Boolean = enabled && !closed && app.packageName == "io.jarvis.mobile.lab" &&
        runCatching(mayUseAudio).getOrDefault(false) && !VoiceForegroundService.serviceRunning &&
        LabMicrophonePrivacyGate.mayCapture(true, app.getSharedPreferences(
            LabMicrophonePrivacyGate.PREFERENCES, Context.MODE_PRIVATE
        ).getBoolean(LabMicrophonePrivacyGate.MUTED_KEY, false))

    /** Completion reports admission, not recognition or Android-action success. */
    fun start(admitted: (Boolean) -> Unit = {}) { dispatch.post {
        if (!permitted() || PcmCapture.anyBusy()) { admitted(false); return@post }
        val cycle = coordinator ?: SpeechCoordinator(
            HearingSpeechAsr(dispatch) {
                HearingEngine(
                    // HearingEngine owns the PCM lease before invoking sourceFactory.
                    { check(permitted()); AndroidPcmSource(app) },
                    { check(permitted()); LabHearingBackend(app) },
                )
            }, responder,
            AcknowledgedSpeechTts(dispatch, AndroidSpeechPlayback(app, handler) { permitted() && !PcmCapture.anyBusy() }),
            enabled = true,
        ).also { coordinator = it }
        admitted(cycle.start())
    } }

    fun snapshot(): SpeechCoordinator.Snapshot? = coordinator?.snapshot()
    fun stop() { dispatch.post { coordinator?.stop() } }
    override fun close() {
        closed = true
        dispatch.post { coordinator?.close() }
    }
}
