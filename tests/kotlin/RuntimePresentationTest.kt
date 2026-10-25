package io.jarvis.mobile.ui

import io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence

fun main() {
    var assertions = 0
    fun expect(condition: Boolean) { check(condition); assertions++ }
    val state = RuntimePresentation
    state.reset()
    state.listening()
    expect(!state.snapshot().userSpeaking && !state.snapshot().ttsSpeaking)
    state.userSpeech(true)
    expect(state.snapshot().userSpeaking)
    state.recognizing()
    expect(!state.snapshot().userSpeaking)
    state.command("включи фонарик")
    expect(state.snapshot().phase == RuntimePresentation.Phase.THINKING)
    state.executing("SetFlashlight")
    expect(state.snapshot().phase == RuntimePresentation.Phase.EXECUTING)
    state.result(Evidence.RETURNED_UNVERIFIED, "Событие отправлено")
    expect(!state.snapshot().confirmed)
    expect(state.snapshot().result.contains("не подтверждён"))
    state.tts(true)
    expect(state.snapshot().ttsSpeaking && !state.snapshot().userSpeaking)
    state.tts(false)
    expect(!state.snapshot().confirmed) // TTS completion cannot confirm an action.
    state.result(Evidence.STATE_CONFIRMED, "Фонарик включён")
    expect(state.snapshot().confirmed)
    state.stop()
    expect(!state.snapshot().userSpeaking && !state.snapshot().ttsSpeaking)
    expect(state.snapshot().phase == RuntimePresentation.Phase.IDLE)
    val stopped = state.snapshot()
    state.executing("late Tap")
    state.result(Evidence.STATE_CONFIRMED, "late success")
    expect(state.snapshot() == stopped)
    state.command("заблокированная команда")
    state.result(Evidence.BLOCKED, "OwnerGate")
    expect(state.snapshot().phase == RuntimePresentation.Phase.ERROR)
    state.reset()
    expect(state.snapshot().command.isEmpty() && state.snapshot().result.isEmpty())
    state.command("два действия")
    state.actionReturned(Evidence.FAILED)
    state.actionReturned(Evidence.STATE_CONFIRMED)
    state.cloudResult("Готово")
    expect(state.snapshot().phase == RuntimePresentation.Phase.ERROR && !state.snapshot().confirmed)
    expect(!state.snapshot().result.contains("Готово"))
    state.stop()
    state.command("late worker", 7L) { false }
    expect(state.snapshot().phase == RuntimePresentation.Phase.IDLE)
    state.command("new command", 8L) { true }
    val fresh = state.snapshot()
    state.executing("old action", 7L)
    state.result(Evidence.STATE_CONFIRMED, "old receipt", 7L)
    expect(state.snapshot() == fresh)
    state.cloudResult("лимит", listOf("OPENAI_RATE_LIMIT: retry"), 8L)
    expect(state.snapshot().phase == RuntimePresentation.Phase.ERROR)
    for (code in listOf("ERROR: malformed planner action", "ERROR: unknown planner action", "ACTIONS_DISABLED: enrollment build",
            "SEMANTIC_MISMATCH: target", "PREFLIGHT_ERROR: target", "STOPPED: budget")) {
        state.command("test", 9L) { true }
        state.cloudResult("ответ", listOf(code), 9L)
        expect(state.snapshot().phase == RuntimePresentation.Phase.ERROR)
    }
    println("Runtime presentation: $assertions assertions PASS")
}
