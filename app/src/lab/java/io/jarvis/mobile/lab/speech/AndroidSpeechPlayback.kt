package io.jarvis.mobile.lab.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Dedicated experimental system-TTS client, not the production voice service's listener.
 * Only a matching onDone/onStop (or a proven unsubmitted request) acknowledges release.
 * Some engines omit onStop after onError/stop; that remains STOPPING, never a timed fake ack.
 */
internal class AndroidSpeechPlayback(
    context: Context,
    private val handler: Handler,
    private val mayPlay: () -> Boolean,
) : SpeechPlayback {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private var listener: (String, PlaybackEnd) -> Unit = { _, _ -> }
    private var tts: TextToSpeech? = null
    private var ready = false
    private var closed = false
    private var pending: Pair<String, String>? = null
    private var submitted: String? = null
    private var focus: AudioFocusRequest? = null
    private val initTimeout = Runnable { pending?.let { reject(it.first) } }

    override fun listen(listener: (String, PlaybackEnd) -> Unit) { this.listener = listener }

    override fun play(utteranceId: String, text: String) {
        check(Looper.myLooper() == handler.looper)
        if (closed || !mayPlay() || text.length > TextToSpeech.getMaxSpeechInputLength()) {
            listener(utteranceId, PlaybackEnd.REJECTED); return
        }
        check(pending == null && submitted == null)
        pending = utteranceId to text
        if (ready) { submit(); return }
        if (tts != null) { reject(utteranceId); return }
        handler.postDelayed(initTimeout, 10_000)
        tts = TextToSpeech(app) { status -> handler.post {
            if (closed) return@post
            handler.removeCallbacks(initTimeout)
            ready = status == TextToSpeech.SUCCESS && runCatching {
                val native = checkNotNull(tts)
                check(native.setLanguage(Locale.forLanguageTag("ru-RU")) >= 0)
                val voice = native.voice?.takeIf { it.locale.language == "ru" && !it.isNetworkConnectionRequired }
                    ?: native.voices?.filter { it.locale.language == "ru" && !it.isNetworkConnectionRequired }
                        ?.minByOrNull { it.name }
                voice != null && native.setVoice(voice) >= 0
            }.getOrDefault(false)
            if (!ready) pending?.let { reject(it.first) } else submit()
        } }.also { native -> native.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = terminal(utteranceId, PlaybackEnd.DONE)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = terminal(utteranceId, PlaybackEnd.STOPPED)
            override fun onError(utteranceId: String?) = terminal(utteranceId, PlaybackEnd.ERROR)
            override fun onError(utteranceId: String?, errorCode: Int) = terminal(utteranceId, PlaybackEnd.ERROR)
        }) }
    }

    private fun submit() {
        val request = pending ?: return
        if (!ready || closed || !mayPlay()) { reject(request.first); return }
        try { submitReady(request) }
        catch (_: Exception) {
            if (submitted == request.first) {
                listener(request.first, PlaybackEnd.ERROR)
                runCatching { tts?.stop() }
            } else reject(request.first)
        }
    }

    private fun submitReady(request: Pair<String, String>) {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val focusUtteranceId = request.first // do not retain the speech text in a focus listener
        val audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener({ change ->
                if (change < 0 && submitted == focusUtteranceId) stop(focusUtteranceId)
            }, handler).build()
        if (audio == null || audio.requestAudioFocus(audioFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            reject(request.first); return
        }
        focus = audioFocus
        pending = null; submitted = request.first
        tts?.setAudioAttributes(attributes)
        if (tts?.speak(request.second, TextToSpeech.QUEUE_ADD, null, request.first) == TextToSpeech.ERROR) {
            submitted = null; releaseFocus()
            listener(request.first, PlaybackEnd.REJECTED)
        }
    }

    private fun reject(id: String) {
        if (pending?.first == id) pending = null
        handler.removeCallbacks(initTimeout)
        listener(id, PlaybackEnd.REJECTED)
    }

    private fun terminal(id: String?, event: PlaybackEnd) { handler.post {
        if (id == null || id != submitted) return@post
        if (event != PlaybackEnd.ERROR) { submitted = null; releaseFocus() }
        listener(id, event)
        if (event == PlaybackEnd.ERROR) runCatching { tts?.stop() } // never substitute return for onStop
    } }

    override fun stop(utteranceId: String) {
        check(Looper.myLooper() == handler.looper)
        if (pending?.first == utteranceId) {
            pending = null; handler.removeCallbacks(initTimeout)
            listener(utteranceId, PlaybackEnd.STOPPED) // proven never submitted
        } else if (submitted == utteranceId) tts?.stop()
    }

    private fun releaseFocus() { focus?.let { audio?.abandonAudioFocusRequest(it) }; focus = null }

    override fun close() {
        check(Looper.myLooper() == handler.looper)
        check(pending == null && submitted == null) { "Playback release is not witnessed" }
        closed = true; handler.removeCallbacks(initTimeout); releaseFocus()
        tts?.shutdown(); tts = null; ready = false
    }
}
