package io.jarvis.mobile.lab.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech

/** Runs the actual Android adapter against explicit API fakes; not Android runtime. */
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); println("PASS $name"); passed++ }
    test("native stop return is not a driver release event; matching onStop is") {
        val h = Handler(Looper.getMainLooper()); val c = Context(); val p = AndroidSpeechPlayback(c, h) { true }
        val events = ArrayList<Pair<String, PlaybackEnd>>(); p.listen { id, e -> events.add(id to e) }
        p.play("first", "тест"); val native = TextToSpeech.latest; native.init(0); h.drain()
        check(native.speaks == 1); p.stop("first"); h.drain(); check(events.isEmpty())
        native.listener.onStop("wrong", true); h.drain(); check(events.isEmpty())
        native.listener.onStop("first", true); h.drain(); check(events == listOf("first" to PlaybackEnd.STOPPED))
        check(c.audio.abandonCalls == 1); p.close()
    }
    test("cancel during initialization proves no submission and cannot resurrect speech") {
        val h = Handler(Looper.getMainLooper()); val p = AndroidSpeechPlayback(Context(), h) { true }; val e = ArrayList<PlaybackEnd>()
        p.listen { _, end -> e.add(end) }; p.play("id", "тест"); val native = TextToSpeech.latest
        p.stop("id"); check(e == listOf(PlaybackEnd.STOPPED)); native.init(0); h.drain(); check(native.speaks == 0); p.close()
    }
    test("init timeout rejects unsubmitted speech without pretending playback stopped") {
        val h = Handler(Looper.getMainLooper()); val p = AndroidSpeechPlayback(Context(), h) { true }; var e: PlaybackEnd? = null
        p.listen { _, end -> e = end }; p.play("id", "тест"); val native = TextToSpeech.latest
        h.fireTimeouts(); check(e == PlaybackEnd.REJECTED && native.speaks == 0); native.init(0); h.drain(); check(native.speaks == 0); p.close()
    }
    test("onError leaves focus and release pending until matching terminal event") {
        val h = Handler(Looper.getMainLooper()); val c = Context(); val p = AndroidSpeechPlayback(c, h) { true }; val e = ArrayList<PlaybackEnd>()
        p.listen { _, end -> e.add(end) }; p.play("id", "тест"); val n = TextToSpeech.latest; n.init(0); h.drain()
        n.listener.onError("id"); h.drain(); check(e == listOf(PlaybackEnd.ERROR) && c.audio.abandonCalls == 0)
        check(runCatching { p.close() }.isFailure)
        n.listener.onStop("id", true); h.drain(); check(e.last() == PlaybackEnd.STOPPED); p.close()
    }
    test("initialization exceptions reject instead of crashing Handler") {
        val h = Handler(Looper.getMainLooper()); val p = AndroidSpeechPlayback(Context(), h) { true }; var e: PlaybackEnd? = null
        p.listen { _, end -> e = end }; p.play("id", "тест"); val n = TextToSpeech.latest; n.languageThrows = true
        n.init(0); h.drain(); check(e == PlaybackEnd.REJECTED && n.speaks == 0); p.close()
    }
    test("denied audio focus does not submit TTS") {
        val h = Handler(Looper.getMainLooper()); val c = Context(); c.audio.granted = false
        val p = AndroidSpeechPlayback(c, h) { true }; var e: PlaybackEnd? = null
        p.listen { _, end -> e = end }; p.play("id", "тест"); val n = TextToSpeech.latest; n.init(0); h.drain()
        check(e == PlaybackEnd.REJECTED && n.speaks == 0); p.close()
    }
    test("closed driver rejects future play and suppresses late initialization") {
        val h = Handler(Looper.getMainLooper()); val p = AndroidSpeechPlayback(Context(), h) { true }; val e = ArrayList<PlaybackEnd>()
        p.listen { _, end -> e.add(end) }; p.play("id", "тест"); val n = TextToSpeech.latest; p.stop("id"); p.close()
        n.init(0); h.drain(); p.play("next", "тест"); check(n.speaks == 0 && n.shutdowns == 1 && e.last() == PlaybackEnd.REJECTED)
    }
    test("network-only Russian voice is rejected without submission") {
        val h = Handler(Looper.getMainLooper()); val p = AndroidSpeechPlayback(Context(), h) { true }; var e: PlaybackEnd? = null
        p.listen { _, end -> e = end }; p.play("id", "тест"); val n = TextToSpeech.latest
        val network = android.speech.tts.Voice("network-ru", java.util.Locale.forLanguageTag("ru-RU"), true)
        n.setVoice(network); n.voices = setOf(network); n.init(0); h.drain()
        check(e == PlaybackEnd.REJECTED && n.speaks == 0); p.close()
    }
    test("old audio-focus callback cannot stop a new utterance") {
        val h = Handler(Looper.getMainLooper()); val c = Context(); val p = AndroidSpeechPlayback(c, h) { true }
        p.play("first", "тест"); val n = TextToSpeech.latest; n.init(0); h.drain()
        n.listener.onDone("first"); h.drain(); p.play("second", "тест")
        c.audio.requests[0].listener(-1); h.drain(); check(n.stops == 0) { "Stale focus event stopped the second utterance" }
        c.audio.requests[1].listener(-1); h.drain(); check(n.stops == 1)
        n.listener.onStop("second", true); h.drain(); p.close()
    }
    println("ANDROID PLAYBACK HOST: $passed/$passed PASS; DEVICE NOT RUN")
}
