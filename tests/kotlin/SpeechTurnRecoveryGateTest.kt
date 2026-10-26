package io.jarvis.mobile.voice

fun main() {
    var passed = 0
    fun checkCase(ok: Boolean, message: String) {
        check(ok) { message }
        passed++
    }
    fun matches(running: Boolean = true, shutdown: Boolean = false,
                current: String? = "reply-2", callback: String? = "reply-2") =
        SpeechTurnRecoveryGate.matchesActiveReply(running, shutdown, current, callback)
    checkCase(matches(), "Active TTS terminal event can rearm")
    checkCase(!matches(running = false), "STOP must not rearm")
    checkCase(!matches(shutdown = true), "Destroy must not rearm")
    checkCase(!matches(current = null), "No active utterance")
    checkCase(!matches(callback = null), "Missing callback ID")
    checkCase(!matches(callback = "reply-1"), "Late callback from previous reply")
    checkCase(!matches(current = "reply-3"), "Stale callback during newer reply")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(0, false) == 1, "First idle probe waits")
    checkCase(!SpeechTurnRecoveryGate.idleTerminalDetected(1), "One idle probe cannot rearm")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(1, false) == 2, "Second idle probe reaches threshold")
    checkCase(SpeechTurnRecoveryGate.idleTerminalDetected(2), "Two idle probes recover")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(2, false) == 2, "Saturated counter")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(Int.MAX_VALUE, false) == 2, "Counter overflow saturates")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(1, true) == 0, "Currently speaking resets idle counter")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(2, true) == 0, "Active speaking never forces recovery")
    checkCase(SpeechTurnRecoveryGate.nextIdleChecks(-3, false) == 1, "Negative counter fails safely")
    checkCase(!matches(running = false, callback = "reply-2"), "Late onStop after STOP ignored")
    println("SPEECH TURN RECOVERY JVM: PASS; assertions=$passed")
}
