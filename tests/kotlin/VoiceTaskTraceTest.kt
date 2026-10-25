package io.jarvis.mobile.diagnostics

import io.jarvis.mobile.agent.Action

fun main() {
    VoiceTaskTrace.resetForTest()
    val first = VoiceTaskTrace.begin()
    val second = VoiceTaskTrace.begin()
    check(first == 1L && second == 2L)
    VoiceTaskTrace.note(first, VoiceTaskTrace.Event.STT_ERROR, code = 7)
    check(VoiceTaskTrace.diagnostic().contains("STT_ERROR(7)"))
    check(!VoiceTaskTrace.diagnostic().contains("выключи фонарик"))

    check(LocalActionEvidence.classify(Action.SetFlashlight(false), Result.success("Flashlight off confirmed")) == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(LocalActionEvidence.classify(Action.SetFlashlight(true), Result.success("Flashlight on confirmed")) == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(LocalActionEvidence.classify(Action.SetFlashlight(false), Result.success("Flashlight on confirmed")) == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)
    check(LocalActionEvidence.classify(Action.SetFlashlight(false), Result.failure<String>(IllegalStateException("torch"))) == VoiceTaskTrace.Evidence.FAILED)
    check(LocalActionEvidence.classify(Action.Home, Result.success("Home OK")) == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)
    check(LocalActionEvidence.classify(Action.SetVolume(80), Result.success("Media volume 80% confirmed")) == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
    check(LocalActionEvidence.classify(Action.SetVolume(80), Result.success("Media volume 999% confirmed")) == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)

    val extended = VoiceTaskTrace.detailedDiagnostic()
    check(extended.contains("task=1") && extended.contains("STT_ERROR"))
    check(extended.contains("code=7"))
    check(!extended.contains("выключи фонарик"))
    repeat(100) { VoiceTaskTrace.note(first, VoiceTaskTrace.Event.STT_RESULT) }
    check(VoiceTaskTrace.detailedDiagnostic().lineSequence().count() <= 48)
    check(VoiceTaskTrace.recent(1000).size == 48)
    check(VoiceTaskTrace.recent(-10).isEmpty())
    check(VoiceTaskTrace.diagnostic().length < 1024)
    println("VoiceTaskTraceTest PASS: task IDs, bounded RAM, error stages, evidence, privacy")
}
