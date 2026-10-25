package android.speech.tts

data class Voice(val name: String, val locale: java.util.Locale, val isNetworkConnectionRequired: Boolean)
abstract class UtteranceProgressListener {
    abstract fun onStart(utteranceId: String?)
    abstract fun onDone(utteranceId: String?)
    abstract fun onError(utteranceId: String?)
    open fun onError(utteranceId: String?, errorCode: Int) = onError(utteranceId)
    open fun onStop(utteranceId: String?, interrupted: Boolean) = Unit
}
class TextToSpeech(context: android.content.Context, val init: (Int) -> Unit) {
    companion object {
        const val SUCCESS = 0; const val ERROR = -1; const val QUEUE_ADD = 1
        fun getMaxSpeechInputLength() = 4000
        lateinit var latest: TextToSpeech
    }
    init { latest = this }
    lateinit var listener: UtteranceProgressListener
    var speaks = 0; var stops = 0; var shutdowns = 0; var id = ""
    var speakResult = SUCCESS; var languageThrows = false
    var voice: Voice? = Voice("offline-ru", java.util.Locale.forLanguageTag("ru-RU"), false)
        private set
    var voices: Set<Voice> = setOf(checkNotNull(voice))
    fun setVoice(value: Voice): Int { voice = value; return SUCCESS }
    fun setLanguage(locale: java.util.Locale): Int { if (languageThrows) error("language failure"); return SUCCESS }
    fun setOnUtteranceProgressListener(l: UtteranceProgressListener) { listener = l }
    fun setAudioAttributes(a: android.media.AudioAttributes) = Unit
    fun speak(text: String, queue: Int, params: Any?, utteranceId: String): Int { speaks++; id = utteranceId; return speakResult }
    fun stop(): Int { stops++; return SUCCESS }
    fun shutdown() { shutdowns++ }
}
