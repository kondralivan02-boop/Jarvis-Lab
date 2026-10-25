package io.jarvis.mobile.lab.speech

import android.content.Context
import android.os.Handler
import io.jarvis.mobile.hearing.PcmCapture
import io.jarvis.mobile.voice.VoiceForegroundService

fun main() {
    var passed = 0
    val responder = object : SpeechResponder {
        override fun create(transcript: String): SpeechTask<String> = error("No response expected")
        override fun close() = Unit
    }
    fun reject(name: String, context: Context = Context(), enabled: Boolean = true, grant: () -> Boolean = { true }) {
        val adapter = LabSpeechCycleAdapter(context, responder, enabled, grant)
        var admitted: Boolean? = null; adapter.start { admitted = it }; Handler.latest.drain()
        check(admitted == false && adapter.snapshot() == null)
        adapter.close(); Handler.latest.drain(); passed++; println("PASS $name")
    }
    val off = LabSpeechCycleAdapter(Context(), responder)
    var accepted: Boolean? = null; off.start { accepted = it }; Handler.latest.drain()
    check(accepted == false && off.snapshot() == null); off.close(); Handler.latest.drain()
    passed++; println("PASS default OFF creates no engine, microphone, TTS, responder or coordinator")
    reject("host audio grant is required", grant = { false })
    reject("non-Lab package cannot run adapter", Context().also { it.packageName = "io.jarvis.mobile" })
    reject("microphone privacy mute prevents admission", Context().also { it.muted = true })
    VoiceForegroundService.serviceRunning = true
    try { reject("running legacy voice service prevents admission") } finally { VoiceForegroundService.serviceRunning = false }
    check(PcmCapture.acquireMicrophone())
    try { reject("existing PCM owner prevents admission") } finally { PcmCapture.releaseMicrophone() }
    val closing = LabSpeechCycleAdapter(Context(), responder, enabled = true, mayUseAudio = { true })
    var started: Boolean? = null; closing.start { started = it }; closing.close(); Handler.latest.drain()
    check(started == false && closing.snapshot() == null); passed++
    println("PASS close before pending start suppresses construction")
    println("LAB SPEECH ADMISSION HOST: $passed/$passed PASS; DEVICE NOT RUN")
}
